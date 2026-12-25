package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickBlockReconcileMathTest {

    private val chromePkg = "com.android.chrome"
    private val notebookPkg = "com.google.android.apps.labs.language.tailwind"
    private val youtubePkg = "com.google.android.youtube"
    private val redditPkg = "com.reddit.frontpage"

    @Test
    fun filterAllowedPackagesBlocksHardDenylistAndAllowsNormalApps() {
        val requested = setOf(
            "com.focuslock.app",
            "com.android.systemui",
            "com.android.settings",
            "com.android.phone",
            "com.android.server.telecom",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.android.vending",
            "com.google.android.gms",
            "com.google.android.googlequicksearchbox",
            "com.sec.android.app.launcher",
            "com.focus.launcher",
            "com.samsung.android.honeyboard",
            "com.samsung.android.lool",
            chromePkg,
            notebookPkg,
            youtubePkg
        )

        val (allowed, rejected) = QuickBlockReconcileMath.filterAllowedPackages(
            requestedPackages = requested,
            browserLockArmed = false
        )

        assertEquals(setOf(chromePkg, notebookPkg, youtubePkg), allowed)
        assertTrue(rejected.contains("com.focuslock.app"))
        assertTrue(rejected.contains("com.android.systemui"))
        assertTrue(rejected.contains("com.android.settings"))
        assertTrue(rejected.contains("com.android.vending"))
        assertTrue(rejected.contains("com.google.android.googlequicksearchbox"))
        assertTrue(rejected.contains("com.samsung.android.dialer"))
        assertTrue(rejected.contains("com.sec.android.app.launcher"))
        assertTrue(rejected.contains("com.focus.launcher"))
        assertEquals(requested.size - 3, rejected.size)
    }

    @Test
    fun filterAllowedPackagesProtectsChromeWhenBrowserLockArmedAndRespectsExtraProtected() {
        val (allowed, rejected) = QuickBlockReconcileMath.filterAllowedPackages(
            requestedPackages = setOf(chromePkg, notebookPkg, "com.example.custom.ime"),
            extraProtectedPackages = setOf("com.example.custom.ime"),
            browserLockArmed = true
        )

        assertEquals(setOf(notebookPkg), allowed)
        assertEquals(setOf(chromePkg, "com.example.custom.ime"), rejected)
    }

    @Test
    fun pruneForBootAndExpiryDropsPreRebootSessionsOnElapsedClockRegression() {
        val preRebootSession = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 500_000L,
            endsAtElapsedMs = 2_300_000L,
            source = QuickBlockSource.MANUAL
        )

        val (active, rebootReset) = QuickBlockReconcileMath.pruneForBootAndExpiry(
            sessions = listOf(preRebootSession),
            nowElapsedMs = 15_000L,
            savedBootCount = QuickBlockReconcileMath.BOOT_COUNT_UNSET,
            currentBootCount = QuickBlockReconcileMath.BOOT_COUNT_UNSET
        )

        assertTrue(active.isEmpty())
        assertTrue(rebootReset)
    }

    @Test
    fun pruneForBootAndExpiryDropsPreRebootSessionsWhenBootCountChangesEvenIfUptimeExceedsStart() {
        val preRebootSession = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 100_000L,
            endsAtElapsedMs = 3_700_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )

        val (active, rebootReset) = QuickBlockReconcileMath.pruneForBootAndExpiry(
            sessions = listOf(preRebootSession),
            nowElapsedMs = 500_000L,
            savedBootCount = 12,
            currentBootCount = 13
        )

        assertTrue(active.isEmpty())
        assertTrue(rebootReset)
    }

    @Test
    fun pruneForBootAndExpiryKeepsActiveSessionOnSameBoot() {
        val session = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 100_000L,
            endsAtElapsedMs = 1_900_000L,
            source = QuickBlockSource.MANUAL
        )

        val (active, rebootReset) = QuickBlockReconcileMath.pruneForBootAndExpiry(
            sessions = listOf(session),
            nowElapsedMs = 500_000L,
            savedBootCount = 12,
            currentBootCount = 12
        )

        assertEquals(listOf(session), active)
        assertFalse(rebootReset)
    }

    @Test
    fun computeReconcilePlanNeverUnsuspendsExternallyLockedM11AScheduleOrAppVaultPackages() {
        val expiredSession = QuickBlockSession(
            profileId = "night_quick_block",
            packages = setOf(youtubePkg, redditPkg, notebookPkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 70_000L,
            source = QuickBlockSource.MANUAL
        )

        // youtubePkg is locked by M11A overnight schedule; redditPkg is locked by manual App Vault
        val externallyLocked = setOf(youtubePkg, redditPkg)

        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = listOf(expiredSession),
            previouslyAppliedPackages = setOf(youtubePkg, redditPkg, notebookPkg),
            externallyLockedPackages = externallyLocked,
            nowElapsedMs = 80_000L,
            savedBootCount = 5,
            currentBootCount = 5
        )

        assertTrue(plan.activeSessions.isEmpty())
        assertEquals(1, plan.prunedSessionCount)
        assertFalse(plan.rebootEpochReset)
        assertTrue(plan.packagesToSuspend.isEmpty())
        assertEquals(setOf(notebookPkg), plan.packagesToUnsuspend)
        assertEquals(setOf(youtubePkg, redditPkg), plan.preservedExternalPackages)
    }

    @Test
    fun computeReconcilePlanPreservesPackagesCoveredByAnotherActiveQuickBlockSession() {
        val expiredSession = QuickBlockSession(
            profileId = "profile_a",
            packages = setOf(chromePkg, youtubePkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 60_000L,
            source = QuickBlockSource.MANUAL
        )
        val stillActiveSession = QuickBlockSession(
            profileId = "profile_b",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 20_000L,
            endsAtElapsedMs = 200_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )

        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = listOf(expiredSession, stillActiveSession),
            previouslyAppliedPackages = setOf(chromePkg, youtubePkg, notebookPkg),
            externallyLockedPackages = emptySet(),
            nowElapsedMs = 100_000L
        )

        assertEquals(listOf(stillActiveSession), plan.activeSessions)
        assertEquals(1, plan.prunedSessionCount)
        assertEquals(setOf(chromePkg, notebookPkg), plan.packagesToSuspend)
        assertEquals(setOf(youtubePkg), plan.packagesToUnsuspend)
    }

    @Test
    fun computeReconcilePlanUnsuspendsPreRebootQuickBlockPackagesUnlessExternallyLocked() {
        val preRebootSession = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 900_000L,
            endsAtElapsedMs = 2_700_000L,
            source = QuickBlockSource.MANUAL
        )

        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = listOf(preRebootSession),
            previouslyAppliedPackages = setOf(chromePkg, notebookPkg),
            externallyLockedPackages = setOf(chromePkg),
            nowElapsedMs = 5_000L,
            savedBootCount = 7,
            currentBootCount = 8
        )

        assertTrue(plan.activeSessions.isEmpty())
        assertTrue(plan.rebootEpochReset)
        assertEquals(setOf(notebookPkg), plan.packagesToUnsuspend)
        assertEquals(setOf(chromePkg), plan.preservedExternalPackages)
    }

    @Test
    fun computeReconcilePlanEmergencyClearRespectsExternalLocksAndHardDenylist() {
        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = emptyList(),
            previouslyAppliedPackages = setOf(
                notebookPkg,
                youtubePkg,
                redditPkg,
                "com.focuslock.app",
                "com.android.settings"
            ),
            externallyLockedPackages = setOf(youtubePkg),
            nowElapsedMs = 100_000L
        )

        assertTrue(plan.activeSessions.isEmpty())
        assertEquals(setOf(notebookPkg, redditPkg), plan.packagesToUnsuspend)
        assertEquals(setOf(youtubePkg), plan.preservedExternalPackages)
    }

    @Test
    fun computeNextAppliedPackagesRetainsFailedUnsuspendsAndDropsExternalHandoffs() {
        val next = QuickBlockReconcileMath.computeNextAppliedPackages(
            previouslyAppliedPackages = setOf(chromePkg, youtubePkg, redditPkg, notebookPkg),
            activePackages = setOf(chromePkg),
            successfullySuspended = setOf(chromePkg),
            toUnsuspend = setOf(youtubePkg, notebookPkg),
            successfullyUnsuspended = setOf(notebookPkg)
        )

        // chromePkg stays (active), youtubePkg stays (unsuspend failed -> retry next reconcile),
        // notebookPkg dropped (unsuspended), redditPkg dropped (handed off to external lock)
        assertEquals(setOf(chromePkg, youtubePkg), next)
    }

    @Test
    fun upsertSessionReplacesMatchingProfileAndPreservesOthers() {
        val first = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 100_000L,
            source = QuickBlockSource.MANUAL
        )
        val second = QuickBlockSession(
            profileId = "social",
            packages = setOf(redditPkg),
            startedAtElapsedMs = 20_000L,
            endsAtElapsedMs = 200_000L,
            source = QuickBlockSource.RESET_TIMER
        )
        val extendedFirst = QuickBlockEngine.startOrExtend(
            existing = first,
            profileId = "chrome_notebook",
            packages = setOf(youtubePkg),
            nowElapsedMs = 50_000L,
            requestedDurationMs = 30_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )

        val updated = QuickBlockReconcileMath.upsertSession(listOf(first, second), extendedFirst)
        assertEquals(2, updated.size)
        assertEquals("chrome_notebook", updated[0].profileId)
        assertEquals(100_000L, updated[0].endsAtElapsedMs) // extend-only: never shortened
        assertEquals(setOf(chromePkg, notebookPkg, youtubePkg), updated[0].packages)
        assertEquals(second, updated[1])
    }

    @Test
    fun computePackagesToSuspendFiltersProtectedPackages() {
        val toSuspend = QuickBlockReconcileMath.computePackagesToSuspend(
            activePackages = setOf(
                notebookPkg,
                chromePkg,
                "com.google.android.googlequicksearchbox",
                "com.android.vending"
            ),
            browserLockArmed = true
        )

        assertEquals(setOf(notebookPkg), toSuspend)
    }

    @Test
    fun bootCountZeroExactStartAndUnsuspendSafetyGuardRegressions() {
        val session = QuickBlockSession(
            profileId = "p1",
            packages = setOf(youtubePkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 70_000L,
            source = QuickBlockSource.MANUAL
        )

        // Boot count 0 -> 1 is a valid reboot transition and must prune sessions
        val (afterZeroReboot, zeroReset) = QuickBlockReconcileMath.pruneForBootAndExpiry(
            sessions = listOf(session),
            nowElapsedMs = 20_000L,
            savedBootCount = 0,
            currentBootCount = 1
        )
        assertTrue(zeroReset)
        assertTrue(afterZeroReboot.isEmpty())

        // Exact start timestamp (now == startedAtElapsedMs) is NOT clock regression
        val (atExactStart, regressedAtStart) = QuickBlockReconcileMath.pruneForBootAndExpiry(
            sessions = listOf(session),
            nowElapsedMs = 10_000L,
            savedBootCount = 1,
            currentBootCount = 1
        )
        assertFalse(regressedAtStart)
        assertEquals(1, atExactStart.size)

        // computePackagesToUnsuspend must exclude BOTH externally locked AND hard-denylisted packages
        val toUnsuspend = QuickBlockReconcileMath.computePackagesToUnsuspend(
            previouslyAppliedPackages = setOf(youtubePkg, redditPkg, "com.android.vending"),
            expiredOrClearedSessionPackages = emptySet(),
            activePackages = emptySet(),
            externallyLockedPackages = setOf(redditPkg),
            extraProtectedPackages = emptySet(),
            browserLockArmed = false
        )
        assertEquals(setOf(youtubePkg), toUnsuspend)
    }
}
