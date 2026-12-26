package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QuickBlockMathTest {

    private val chromePkg = "com.android.chrome"
    private val notebookPkg = "com.google.android.apps.labs.language.tailwind"
    private val youtubePkg = "com.google.android.youtube"

    @Test
    fun defaultLoopholeProfileTargetsChromeAndNotebookFor30Minutes() {
        val profile = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE
        assertEquals(profile, QuickBlockEngine.DEFAULT_LOOPHOLE_PROFILE)
        assertEquals("chrome_notebook", profile.id)
        assertEquals("Browser + Notebook", profile.label)
        assertEquals(setOf(chromePkg, notebookPkg), profile.packages)
        assertEquals(30L * 60L * 1_000L, profile.defaultDurationMs)
        assertEquals("Dim room / urge cue", profile.cueLabel)
    }

    @Test
    fun startOrExtendStartsCleanlyAndClampsDurationBounds() {
        val now = 100_000L

        val normal = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            nowElapsedMs = now,
            requestedDurationMs = 15L * 60L * 1_000L,
            source = QuickBlockSource.MANUAL
        )
        assertEquals("chrome_notebook", normal.profileId)
        assertEquals(setOf(chromePkg), normal.packages)
        assertEquals(now, normal.startedAtElapsedMs)
        assertEquals(now + 15L * 60L * 1_000L, normal.endsAtElapsedMs)
        assertEquals(QuickBlockSource.MANUAL, normal.source)

        val clampedLow = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "short",
            packages = setOf(chromePkg),
            nowElapsedMs = now,
            requestedDurationMs = 5_000L,
            source = QuickBlockSource.RESET_TIMER
        )
        assertEquals(now + QuickBlockEngine.MIN_DURATION_MS, clampedLow.endsAtElapsedMs)

        val clampedHigh = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "forever_attempt",
            packages = setOf(chromePkg),
            nowElapsedMs = now,
            requestedDurationMs = 7L * 24L * 60L * 60L * 1_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(now + QuickBlockEngine.MAX_DURATION_MS, clampedHigh.endsAtElapsedMs)
    }

    @Test
    fun extendOnlyRatchetKeepsLongerRemainingAndExtendsOnLongerRequest() {
        val start = 10_000L
        val minute = 60L * 1_000L
        val initial = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            nowElapsedMs = start,
            requestedDurationMs = 60L * minute,
            source = QuickBlockSource.MANUAL
        )

        // 15 minutes later -> 45 minutes remain. Requesting 15 minutes must keep 45 minutes.
        val nowAfter15m = start + 15L * minute
        val shorterRequest = QuickBlockEngine.startOrExtend(
            existing = initial,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            nowElapsedMs = nowAfter15m,
            requestedDurationMs = 15L * minute,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(initial.endsAtElapsedMs, shorterRequest.endsAtElapsedMs)
        assertEquals(45L * minute, QuickBlockEngine.remainingMs(shorterRequest, nowAfter15m))

        // Requesting 60 minutes at the same timestamp must extend to now + 60 minutes.
        val longerRequest = QuickBlockEngine.startOrExtend(
            existing = shorterRequest,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            nowElapsedMs = nowAfter15m,
            requestedDurationMs = 60L * minute,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(nowAfter15m + 60L * minute, longerRequest.endsAtElapsedMs)
        assertEquals(60L * minute, QuickBlockEngine.remainingMs(longerRequest, nowAfter15m))
    }

    @Test
    fun extendingActiveSessionUnionsPackagesWithoutDroppingExisting() {
        val now = 50_000L
        val activeChrome = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "chrome_only",
            packages = setOf(chromePkg),
            nowElapsedMs = now,
            requestedDurationMs = 30L * 60L * 1_000L,
            source = QuickBlockSource.MANUAL
        )

        val extended = QuickBlockEngine.startOrExtend(
            existing = activeChrome,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            nowElapsedMs = now + 60_000L,
            requestedDurationMs = 15L * 60L * 1_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(setOf(chromePkg, notebookPkg), extended.packages)
        assertEquals(activeChrome.endsAtElapsedMs, extended.endsAtElapsedMs)

        // Even if a subsequent call only names notebookPkg, chromePkg stays locked.
        val subsetCall = QuickBlockEngine.startOrExtend(
            existing = extended,
            profileId = "notebook_only",
            packages = setOf(notebookPkg),
            nowElapsedMs = now + 120_000L,
            requestedDurationMs = 45L * 60L * 1_000L,
            source = QuickBlockSource.RESET_TIMER
        )
        assertEquals(setOf(chromePkg, notebookPkg), subsetCall.packages)
    }

    @Test
    fun isActiveAndRemainingMsRespectBoundaries() {
        val session = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 40_000L,
            source = QuickBlockSource.MANUAL
        )

        assertFalse(QuickBlockEngine.isActive(null, 10_000L))
        assertEquals(0L, QuickBlockEngine.remainingMs(null, 10_000L))

        assertTrue(QuickBlockEngine.isActive(session, 10_000L))
        assertEquals(30_000L, QuickBlockEngine.remainingMs(session, 10_000L))

        assertTrue(QuickBlockEngine.isActive(session, 39_999L))
        assertEquals(1L, QuickBlockEngine.remainingMs(session, 39_999L))

        assertFalse(QuickBlockEngine.isActive(session, 40_000L))
        assertEquals(0L, QuickBlockEngine.remainingMs(session, 40_000L))

        assertFalse(QuickBlockEngine.isActive(session, 50_000L))
        assertEquals(0L, QuickBlockEngine.remainingMs(session, 50_000L))
    }

    @Test
    fun activePackagesMergesOverlappingSessionsAndDropsExpiredOnes() {
        val activeOne = QuickBlockSession(
            profileId = "p1",
            packages = setOf(chromePkg),
            startedAtElapsedMs = 1_000L,
            endsAtElapsedMs = 60_000L,
            source = QuickBlockSource.MANUAL
        )
        val activeTwo = QuickBlockSession(
            profileId = "p2",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 10_000L,
            endsAtElapsedMs = 90_000L,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        val expired = QuickBlockSession(
            profileId = "p3",
            packages = setOf(youtubePkg),
            startedAtElapsedMs = 1_000L,
            endsAtElapsedMs = 30_000L,
            source = QuickBlockSource.RESET_TIMER
        )
        val all = listOf(activeOne, activeTwo, expired)

        assertEquals(setOf(chromePkg, notebookPkg), QuickBlockEngine.activePackages(all, 45_000L))
        assertEquals(listOf(activeOne, activeTwo), QuickBlockEngine.pruneExpired(all, 45_000L))

        assertEquals(setOf(chromePkg, notebookPkg), QuickBlockEngine.activePackages(all, 60_000L))
        assertEquals(listOf(activeTwo), QuickBlockEngine.pruneExpired(all, 60_000L))

        assertTrue(QuickBlockEngine.activePackages(all, 90_000L).isEmpty())
        assertTrue(QuickBlockEngine.pruneExpired(all, 90_000L).isEmpty())
    }

    @Test
    fun regressiveMonotonicTimestampDoesNotShortenOrReopenExpiredSession() {
        val expiredBeforeReboot = QuickBlockSession(
            profileId = "chrome_notebook",
            packages = setOf(chromePkg, notebookPkg),
            startedAtElapsedMs = 500_000L,
            endsAtElapsedMs = 800_000L,
            source = QuickBlockSource.MANUAL
        )

        // Simulate monotonic clock reset (e.g. reboot) where now < startedAt.
        val regressiveNow = 10_000L
        assertFalse(QuickBlockEngine.isActive(expiredBeforeReboot, regressiveNow))
        assertEquals(0L, QuickBlockEngine.remainingMs(expiredBeforeReboot, regressiveNow))
        assertTrue(QuickBlockEngine.activePackages(listOf(expiredBeforeReboot), regressiveNow).isEmpty())

        // startOrExtend with a regressive timestamp must never shorten endsAtElapsedMs
        // and must not drop already-locked packages.
        val extended = QuickBlockEngine.startOrExtend(
            existing = expiredBeforeReboot,
            profileId = "chrome_notebook",
            packages = setOf(chromePkg),
            nowElapsedMs = regressiveNow,
            requestedDurationMs = 60_000L,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(expiredBeforeReboot.endsAtElapsedMs, extended.endsAtElapsedMs)
        assertEquals(expiredBeforeReboot.startedAtElapsedMs, extended.startedAtElapsedMs)
        assertEquals(setOf(chromePkg, notebookPkg), extended.packages)
        assertFalse(QuickBlockEngine.isActive(extended, regressiveNow))
    }

    @Test
    fun startOrExtendRejectsEmptyPackagesAndNegativeTimestamp() {
        try {
            QuickBlockEngine.startOrExtend(
                existing = null,
                profileId = "empty",
                packages = emptySet(),
                nowElapsedMs = 1_000L,
                requestedDurationMs = 60_000L,
                source = QuickBlockSource.MANUAL
            )
            fail("Expected IllegalArgumentException for empty packages")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            QuickBlockEngine.startOrExtend(
                existing = null,
                profileId = "blank_pkgs",
                packages = setOf("   ", ""),
                nowElapsedMs = 1_000L,
                requestedDurationMs = 60_000L,
                source = QuickBlockSource.MANUAL
            )
            fail("Expected IllegalArgumentException for blank-only packages")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            QuickBlockEngine.startOrExtend(
                existing = null,
                profileId = "neg_now",
                packages = setOf(chromePkg),
                nowElapsedMs = -1L,
                requestedDurationMs = 60_000L,
                source = QuickBlockSource.MANUAL
            )
            fail("Expected IllegalArgumentException for negative nowElapsedMs")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun codecRoundTripPreservesAllFieldsAndEscapesDelimiters() {
        val sessions = listOf(
            QuickBlockSession(
                profileId = "chrome_notebook",
                packages = setOf(chromePkg, notebookPkg),
                startedAtElapsedMs = 12_345L,
                endsAtElapsedMs = 1_812_345L,
                source = QuickBlockSource.MANUAL
            ),
            QuickBlockSession(
                profileId = "cue|with%delims,and\nlines\r",
                packages = setOf(youtubePkg),
                startedAtElapsedMs = 50_000L,
                endsAtElapsedMs = 950_000L,
                source = QuickBlockSource.DARK_ROOM_GUARD
            ),
            QuickBlockSession(
                profileId = "reset_guard",
                packages = setOf(chromePkg),
                startedAtElapsedMs = 100_000L,
                endsAtElapsedMs = 700_000L,
                source = QuickBlockSource.RESET_TIMER
            )
        )

        val encoded = QuickBlockEngine.encodeSessions(sessions)
        assertEquals(3, encoded.lines().size)
        assertEquals(sessions, QuickBlockEngine.decodeSessions(encoded))
    }

    @Test
    fun codecSkipsMalformedLinesAndEnforcesMaxDurationSanityGuard() {
        assertTrue(QuickBlockEngine.decodeSessions(null).isEmpty())
        assertTrue(QuickBlockEngine.decodeSessions("").isEmpty())
        assertTrue(QuickBlockEngine.decodeSessions("   \n\r\n  ").isEmpty())

        val start = 10_000L
        val corruptForeverEndsAt = start + 365L * 24L * 60L * 60L * 1_000L

        val raw = listOf(
            "valid|$chromePkg,$notebookPkg|1000|61000|MANUAL",
            "too|few|fields",
            "too|many|fields|1|2|3",
            "|com.android.chrome|1000|61000|MANUAL",
            "no_pkgs||1000|61000|MANUAL",
            "bad_start|$chromePkg|abc|61000|MANUAL",
            "bad_end|$chromePkg|1000|xyz|MANUAL",
            "neg_start|$chromePkg|-5|61000|MANUAL",
            "inverted|$chromePkg|61000|1000|MANUAL",
            "equal_bounds|$chromePkg|1000|1000|MANUAL",
            "bad_source|$chromePkg|1000|61000|UNKNOWN_SRC",
            "corrupt_forever|$chromePkg|$start|$corruptForeverEndsAt|DARK_ROOM_GUARD"
        ).joinToString("\n")

        val decoded = QuickBlockEngine.decodeSessions(raw)
        assertEquals(2, decoded.size)

        assertEquals(
            QuickBlockSession(
                profileId = "valid",
                packages = setOf(chromePkg, notebookPkg),
                startedAtElapsedMs = 1_000L,
                endsAtElapsedMs = 61_000L,
                source = QuickBlockSource.MANUAL
            ),
            decoded[0]
        )

        // Corrupt 365-day record must be clamped to MAX_DURATION_MS so it can never brick forever.
        assertEquals(
            QuickBlockSession(
                profileId = "corrupt_forever",
                packages = setOf(chromePkg),
                startedAtElapsedMs = start,
                endsAtElapsedMs = start + QuickBlockEngine.MAX_DURATION_MS,
                source = QuickBlockSource.DARK_ROOM_GUARD
            ),
            decoded[1]
        )
    }

    @Test
    fun exactDurationBoundsAndExactExpiryStartsFreshSession() {
        // Concrete constant guards (30s min, 24h max)
        val minSession = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "min_bound",
            packages = setOf(chromePkg),
            nowElapsedMs = 10_000L,
            requestedDurationMs = 1_000L,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(40_000L, minSession.endsAtElapsedMs)

        val maxSession = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = "max_bound",
            packages = setOf(chromePkg),
            nowElapsedMs = 10_000L,
            requestedDurationMs = 48L * 60L * 60L * 1_000L,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(10_000L + 86_400_000L, maxSession.endsAtElapsedMs)

        // At exact expiry (now == existing.endsAtElapsedMs), start a fresh session without merging old packages
        val freshAfterExpiry = QuickBlockEngine.startOrExtend(
            existing = minSession,
            profileId = "min_bound",
            packages = setOf(youtubePkg),
            nowElapsedMs = minSession.endsAtElapsedMs,
            requestedDurationMs = 60_000L,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(setOf(youtubePkg), freshAfterExpiry.packages)
        assertEquals(minSession.endsAtElapsedMs, freshAfterExpiry.startedAtElapsedMs)
    }

    @Test
    fun mergeExternalActivationUnionsPackagesAndSetsUpwardOnlyExpiry() {
        val minute = 60L * 1_000L
        val now = 1_000_000L

        // No active session -> starts fresh 15m QuickBlock session
        val fresh = QuickBlockEngine.mergeExternalActivation(
            existingSessions = emptyList(),
            profileId = "dark_room_quick_block",
            packages = setOf(youtubePkg),
            nowElapsedMs = now,
            requestedDurationMs = 15L * minute,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(1, fresh.size)
        assertEquals(setOf(youtubePkg), fresh[0].packages)
        assertEquals(now + 15L * minute, fresh[0].endsAtElapsedMs)

        // Shorter existing session (5m left) -> merges packages and ratchets expiry up to now + 15m
        val shorter = QuickBlockSession("manual_quick_block", setOf(chromePkg), now - 10L * minute, now + 5L * minute, QuickBlockSource.MANUAL)
        val ratchetedUp = QuickBlockEngine.mergeExternalActivation(
            existingSessions = listOf(shorter),
            profileId = "dark_room_quick_block",
            packages = setOf(youtubePkg, notebookPkg),
            nowElapsedMs = now,
            requestedDurationMs = 15L * minute,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(1, ratchetedUp.size)
        assertEquals(setOf(chromePkg, youtubePkg, notebookPkg), ratchetedUp[0].packages)
        assertEquals(now + 15L * minute, ratchetedUp[0].endsAtElapsedMs)

        // Longer existing session (2h left) -> unions packages and NEVER shortens existing 2h expiry
        val longer = QuickBlockSession("manual_quick_block", setOf(chromePkg), now - 2L * minute, now + 118L * minute, QuickBlockSource.MANUAL)
        val preservedLong = QuickBlockEngine.mergeExternalActivation(
            existingSessions = listOf(longer),
            profileId = "dark_room_quick_block",
            packages = setOf(youtubePkg),
            nowElapsedMs = now,
            requestedDurationMs = 15L * minute,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        assertEquals(1, preservedLong.size)
        assertEquals(setOf(chromePkg, youtubePkg), preservedLong[0].packages)
        assertEquals(now + 118L * minute, preservedLong[0].endsAtElapsedMs)
    }

    @Test
    fun extendActiveAdditiveAddsStrictlyOnTopOfRemainingTimeAndCapsAt24Hours() {
        val minute = 60L * 1_000L
        val now = 200_000L
        val active = QuickBlockSession(
            profileId = "manual_quick_block",
            packages = setOf(chromePkg, youtubePkg),
            startedAtElapsedMs = now - 2L * minute,
            endsAtElapsedMs = now + 118L * minute, // 1h 58m remaining
            source = QuickBlockSource.MANUAL
        )

        // 1h 58m remaining + 2h extend -> MUST be 3h 58m (now + 238m), NEVER now + 120m
        val extended = QuickBlockEngine.extendActiveAdditive(
            existing = active,
            profileId = "manual_quick_block",
            additionalPackages = emptySet(),
            nowElapsedMs = now,
            addedDurationMs = 120L * minute,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(now + 238L * minute, extended.endsAtElapsedMs)
        assertEquals(238L * minute, QuickBlockEngine.remainingMs(extended, now))
        assertEquals(setOf(chromePkg, youtubePkg), extended.packages)

        // Extending multiple active sessions consolidates package union and adds strictly on top of max expiry
        val second = QuickBlockSession("dark_room_quick_block", setOf(notebookPkg), now - minute, now + 15L * minute, QuickBlockSource.DARK_ROOM_GUARD)
        val extendedMulti = QuickBlockEngine.extendSessionsAdditive(
            existingSessions = listOf(active, second),
            fallbackProfileId = "manual_quick_block",
            additionalPackages = emptySet(),
            nowElapsedMs = now,
            addedDurationMs = 30L * minute,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(1, extendedMulti.size)
        assertEquals(setOf(chromePkg, youtubePkg, notebookPkg), extendedMulti[0].packages)
        assertEquals(now + 148L * minute, extendedMulti[0].endsAtElapsedMs)

        // Capped safely at 24h (no FOREVER) and survives codec round-trip without truncation
        val nearCap = QuickBlockSession("manual_quick_block", setOf(youtubePkg), 10_000L, now + 23L * 60L * minute, QuickBlockSource.MANUAL)
        val capped = QuickBlockEngine.extendActiveAdditive(
            existing = nearCap,
            profileId = "manual_quick_block",
            additionalPackages = emptySet(),
            nowElapsedMs = now,
            addedDurationMs = 120L * minute,
            source = QuickBlockSource.MANUAL
        )
        assertEquals(now + QuickBlockEngine.MAX_DURATION_MS, capped.endsAtElapsedMs)
        val roundTripped = QuickBlockEngine.decodeSessions(QuickBlockEngine.encodeSessions(listOf(capped)))
        assertEquals(1, roundTripped.size)
        assertEquals(now + QuickBlockEngine.MAX_DURATION_MS, roundTripped[0].endsAtElapsedMs)
    }

    @Test
    fun darkRoomQuickBlockExpiryReturnsAllDistractionAppsToUnsuspendWithZeroManualConfirmation() {
        val minute = 60L * 1_000L
        val startMs = 500_000L
        val instagramPkg = "com.instagram.android"
        val tiktokPkg = "com.zhiliaoapp.musically"
        val distractionApps = setOf(instagramPkg, tiktokPkg, youtubePkg)

        // 1. Dark-Room Guard triggers a 15m QuickBlock (without touching manualSuspendedPackages)
        val sessions = QuickBlockEngine.mergeExternalActivation(
            existingSessions = emptyList(),
            profileId = "dark_room_quick_block",
            packages = distractionApps,
            nowElapsedMs = startMs,
            requestedDurationMs = DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        val expiryMs = startMs + 15L * minute
        assertEquals(1, sessions.size)
        assertEquals(expiryMs, sessions[0].endsAtElapsedMs)

        // 2. 1ms before 00:00 -> still active, nothing unsuspended yet
        val beforeExpiryPlan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = sessions,
            previouslyAppliedPackages = distractionApps,
            externallyLockedPackages = emptySet(),
            nowElapsedMs = expiryMs - 1L,
            savedBootCount = 3,
            currentBootCount = 3
        )
        assertEquals(1, beforeExpiryPlan.activeSessions.size)
        assertEquals(distractionApps, beforeExpiryPlan.activePackages)
        assertTrue(beforeExpiryPlan.packagesToUnsuspend.isEmpty())

        // 3. At exact 00:00 expiry -> ALL distraction apps returned in packagesToUnsuspend automatically
        val atExpiryPlan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = sessions,
            previouslyAppliedPackages = distractionApps,
            externallyLockedPackages = emptySet(),
            nowElapsedMs = expiryMs,
            savedBootCount = 3,
            currentBootCount = 3
        )
        assertTrue(atExpiryPlan.activeSessions.isEmpty())
        assertTrue(atExpiryPlan.activePackages.isEmpty())
        assertEquals(1, atExpiryPlan.prunedSessionCount)
        assertEquals(distractionApps, atExpiryPlan.packagesToUnsuspend)
        assertTrue(atExpiryPlan.preservedExternalPackages.isEmpty())

        val nextApplied = QuickBlockReconcileMath.computeNextAppliedPackages(
            previouslyAppliedPackages = distractionApps,
            activePackages = atExpiryPlan.activePackages,
            successfullySuspended = emptySet(),
            toUnsuspend = atExpiryPlan.packagesToUnsuspend,
            successfullyUnsuspended = atExpiryPlan.packagesToUnsuspend
        )
        assertTrue(nextApplied.isEmpty())
    }

    @Test
    fun expiredQuickBlockUnsuspendsOnlyQuickBlockOwnedAppsAndPreservesGenuineManualSuspensions() {
        val minute = 60L * 1_000L
        val startMs = 900_000L
        val instagramPkg = "com.instagram.android"
        val redditPkg = "com.reddit.frontpage"
        val distractionApps = setOf(instagramPkg, redditPkg, youtubePkg)
        val manualSuspendedPackages = setOf(youtubePkg) // Genuinely manually suspended in Shields

        val sessions = QuickBlockEngine.mergeExternalActivation(
            existingSessions = emptyList(),
            profileId = "dark_room_quick_block",
            packages = distractionApps,
            nowElapsedMs = startMs,
            requestedDurationMs = 15L * minute,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        val expiryMs = startMs + 15L * minute

        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = sessions,
            previouslyAppliedPackages = distractionApps,
            externallyLockedPackages = manualSuspendedPackages,
            nowElapsedMs = expiryMs,
            savedBootCount = 4,
            currentBootCount = 4
        )
        assertTrue(plan.activeSessions.isEmpty())
        assertEquals(setOf(instagramPkg, redditPkg), plan.packagesToUnsuspend)
        assertEquals(setOf(youtubePkg), plan.preservedExternalPackages)

        // After auto-unsuspending QuickBlock-owned apps, applied set clears completely while manual lock stays intact
        val nextApplied = QuickBlockReconcileMath.computeNextAppliedPackages(
            previouslyAppliedPackages = distractionApps,
            activePackages = plan.activePackages,
            successfullySuspended = emptySet(),
            toUnsuspend = plan.packagesToUnsuspend,
            successfullyUnsuspended = plan.packagesToUnsuspend
        )
        assertTrue(nextApplied.isEmpty())
    }

    @Test
    fun staggeredPerAppExpiriesUnblockExpiredAppAndAdvanceNextAlarmToRemainingApp() {
        val minute = 60L * 1_000L
        val startMs = 1_000_000L
        val appA = "com.instagram.android"
        val appB = youtubePkg

        // App A blocked for 15m, App B blocked for 2h independently
        val withA = QuickBlockEngine.startOrMergePackages(emptyMap(), setOf(appA), startMs, 15L * minute)
        val both = QuickBlockEngine.startOrMergePackages(withA, setOf(appB), startMs, 120L * minute)
        assertEquals(startMs + 15L * minute, both[appA])
        assertEquals(startMs + 120L * minute, both[appB])

        // At t = 15m -> App A expires while App B remains active and nextAlarmAtMs advances to App B
        val at15m = startMs + 15L * minute
        val partition = QuickBlockEngine.partitionExpired(both, at15m)
        assertEquals(setOf(appA), partition.expiredPackages)
        assertEquals(mapOf(appB to (startMs + 120L * minute)), partition.remainingEntries)
        assertEquals(startMs + 120L * minute, partition.nextAlarmAtMs)

        // End-to-end session reconciliation unblocks ONLY App A and keeps App B suspended
        val sessionsWithA = QuickBlockPerAppMath.startOrMergePerAppSessions(
            emptyList(), "dark_room_quick_block", setOf(appA), startMs, 15L * minute, QuickBlockSource.DARK_ROOM_GUARD
        )
        val sessionsBoth = QuickBlockPerAppMath.startOrMergePerAppSessions(
            sessionsWithA, "manual_quick_block", setOf(appB), startMs, 120L * minute, QuickBlockSource.MANUAL
        )
        val plan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = sessionsBoth,
            previouslyAppliedPackages = setOf(appA, appB),
            externallyLockedPackages = emptySet(),
            nowElapsedMs = at15m,
            savedBootCount = 5,
            currentBootCount = 5
        )
        assertEquals(setOf(appA), plan.packagesToUnsuspend)
        assertEquals(setOf(appB), plan.activePackages)
        assertEquals(setOf(appB), plan.packagesToSuspend)
        assertEquals(startMs + 120L * minute, plan.activeSessions.minOfOrNull { it.endsAtElapsedMs })
    }

    @Test
    fun perAppAdditiveExtendLeavesOtherBlockedAppsUnchangedAndCapsAt24Hours() {
        val minute = 60L * 1_000L
        val now = 2_000_000L
        val appA = "com.instagram.android"
        val appB = youtubePkg
        val appAEnd = now + 15L * minute
        val appBEnd = now + 118L * minute

        val initial = mapOf(appA to appAEnd, appB to appBEnd)
        val extended = QuickBlockEngine.extendPackage(initial, appB, now, 120L * minute)
        assertEquals(appAEnd, extended[appA])
        assertEquals(now + 238L * minute, extended[appB])

        // Session-level per-app extend preserves App A untouched and extends only App B
        val sA = QuickBlockSession("dark_room_quick_block", setOf(appA), now - minute, appAEnd, QuickBlockSource.DARK_ROOM_GUARD)
        val sB = QuickBlockSession("manual_quick_block", setOf(appB), now - 2L * minute, appBEnd, QuickBlockSource.MANUAL)
        val extendedSessions = QuickBlockPerAppMath.extendPackageInSessions(
            existingSessions = listOf(sA, sB),
            packageName = appB,
            nowElapsedMs = now,
            deltaMs = 120L * minute,
            fallbackProfileId = "manual_quick_block",
            source = QuickBlockSource.MANUAL
        )
        val endMap = QuickBlockPerAppMath.extractPackageEndTimes(extendedSessions, now)
        assertEquals(appAEnd, endMap[appA])
        assertEquals(now + 238L * minute, endMap[appB])

        // Global additive extend adds deltaMs independently to each app (preserving stagger) and caps at 24h
        val extendedAll = QuickBlockEngine.extendAllPackages(initial, now, 30L * minute)
        assertEquals(appAEnd + 30L * minute, extendedAll[appA])
        assertEquals(appBEnd + 30L * minute, extendedAll[appB])

        val capped = QuickBlockEngine.extendPackage(mapOf(appB to (now + 23L * 60L * minute)), appB, now, 120L * minute)
        assertEquals(now + QuickBlockEngine.MAX_DURATION_MS, capped[appB])
    }

    @Test
    fun darkRoomUpwardOnlyMergePreservesLongerAppAndSetsNewAppIndependently() {
        val minute = 60L * 1_000L
        val now = 3_000_000L
        val appA = "com.instagram.android"
        val appB = youtubePkg
        val appC = notebookPkg

        // App B already manually QuickBlocked for 1h, App C for 45m; App A not blocked
        val existing = mapOf(appB to (now + 60L * minute), appC to (now + 45L * minute))
        val merged = QuickBlockEngine.startOrMergePackages(
            existingEndTimes = existing,
            packages = setOf(appA, appB),
            nowElapsedMs = now,
            durationMs = 15L * minute
        )
        assertEquals(now + 15L * minute, merged[appA])
        assertEquals(now + 60L * minute, merged[appB])
        assertEquals(now + 45L * minute, merged[appC])

        // Session-level verification for Dark-Room Guard 15m trigger
        val existingSessions = listOf(
            QuickBlockSession("manual_quick_block", setOf(appB), now - minute, now + 60L * minute, QuickBlockSource.MANUAL),
            QuickBlockSession("manual_quick_block", setOf(appC), now - minute, now + 45L * minute, QuickBlockSource.MANUAL)
        )
        val mergedSessions = QuickBlockPerAppMath.startOrMergePerAppSessions(
            existingSessions = existingSessions,
            profileId = "dark_room_quick_block",
            packages = setOf(appA, appB),
            nowElapsedMs = now,
            durationMs = DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        val endMap = QuickBlockPerAppMath.extractPackageEndTimes(mergedSessions, now)
        assertEquals(now + 15L * minute, endMap[appA])
        assertEquals(now + 60L * minute, endMap[appB])
        assertEquals(now + 45L * minute, endMap[appC])
    }

    @Test
    fun perAppCodecRoundTripsStaggeredTimersAndDecodesLegacySingleExpiryPayload() {
        val minute = 60L * 1_000L
        val appA = "com.instagram.android"
        val appB = youtubePkg
        val staggered = mapOf(appA to (100_000L + 15L * minute), appB to (100_000L + 120L * minute))

        val encoded = QuickBlockEngine.encodePerAppTimers(staggered)
        assertEquals(2, encoded.lines().size)
        assertEquals(staggered, QuickBlockEngine.decodePerAppTimers(encoded))

        // Backward-compatible decoding of legacy v1 single-expiry multi-package session line
        val legacyRaw = "manual_quick_block|$appA,$appB|100000|1900000|MANUAL"
        val decodedLegacy = QuickBlockEngine.decodePerAppTimers(legacyRaw)
        assertEquals(mapOf(appA to 1_900_000L, appB to 1_900_000L), decodedLegacy)

        // Legacy multi-package session expands cleanly into independent per-package sessions
        val legacySessions = QuickBlockEngine.decodeSessions(legacyRaw)
        val expanded = QuickBlockPerAppMath.toPerPackageSessions(legacySessions)
        assertEquals(2, expanded.size)
        assertEquals(setOf(appA, appB), expanded.flatMap { it.packages }.toSet())
        assertTrue(expanded.all { it.packages.size == 1 && it.endsAtElapsedMs == 1_900_000L })
    }
}
