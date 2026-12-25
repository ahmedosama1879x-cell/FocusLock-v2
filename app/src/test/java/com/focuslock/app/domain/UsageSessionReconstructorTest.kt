package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageSessionReconstructorTest {

    private val minute = 60L * 1_000L
    private val hour = 60L * minute

    private val chromePkg = "com.android.chrome"
    private val notebookPkg = "com.google.android.apps.labs.language.tailwind"
    private val readerPkg = "com.example.reader"

    private fun event(
        tMs: Long,
        type: Int,
        pkg: String = "",
        cls: String? = null
    ) = RawUsageEvent(
        timestampMs = tMs,
        eventType = type,
        packageName = pkg,
        className = cls
    )

    @Test
    fun overnightScreenOffClosesOpenAppAtScreenNonInteractiveWithoutPhantomTime() {
        val t0 = 1_000_000L
        val events = listOf(
            event(t0, UsageSessionReconstructor.SCREEN_INTERACTIVE),
            event(t0 + 1 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            event(t0 + 3 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            event(t0 + 5 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            // User locks phone at +6 min and sleeps 8 hours; ACTIVITY_PAUSED never arrived.
            event(t0 + 6 * minute, UsageSessionReconstructor.SCREEN_NON_INTERACTIVE)
        )

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 8 * hour
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(chromePkg, s.packageName)
        assertEquals(t0 + 1 * minute, s.startedAtMs)
        assertEquals(t0 + 6 * minute, s.endedAtMs)
        assertEquals(5 * minute, s.activeEngagedMs)
        assertEquals(0L, s.passiveIdleMs)
        assertEquals(s.endedAtMs - s.startedAtMs, s.activeEngagedMs + s.passiveIdleMs)
        assertTrue(s.isClosedByScreenOrLock)
    }

    @Test
    fun keyguardShownClosesOpenAppEvenWhileScreenStaysLit() {
        val t0 = 500_000L
        val events = listOf(
            event(t0, UsageSessionReconstructor.SCREEN_INTERACTIVE),
            event(t0 + 1 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            event(t0 + 2 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            // Keyguard appears while screen stays lit until +30 min.
            event(t0 + 4 * minute, UsageSessionReconstructor.KEYGUARD_SHOWN),
            // Stray resume while keyguard is shown must be ignored.
            event(t0 + 10 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main")
        )

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 30 * minute
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(t0 + 1 * minute, s.startedAtMs)
        assertEquals(t0 + 4 * minute, s.endedAtMs)
        assertEquals(3 * minute, s.activeEngagedMs)
        assertEquals(0L, s.passiveIdleMs)
        assertTrue(s.isClosedByScreenOrLock)
    }

    @Test
    fun deviceShutdownToStartupDiscardsUnclosedRebootGapCleanly() {
        val t0 = 100_000L
        val events = listOf(
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            event(t0 + 2 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            event(t0 + 4 * minute, UsageSessionReconstructor.DEVICE_SHUTDOWN),
            // 2-hour powered-off reboot gap must never be counted.
            event(t0 + 2 * hour + 4 * minute, UsageSessionReconstructor.DEVICE_STARTUP),
            event(t0 + 2 * hour + 10 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, readerPkg, "Reader"),
            event(t0 + 2 * hour + 12 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, readerPkg, "Reader")
        )

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 3 * hour
        )

        assertEquals(2, sessions.size)
        val preReboot = sessions[0]
        assertEquals(chromePkg, preReboot.packageName)
        assertEquals(4 * minute, preReboot.endedAtMs - preReboot.startedAtMs)
        assertEquals(4 * minute, preReboot.activeEngagedMs)
        assertEquals(0L, preReboot.passiveIdleMs)
        assertTrue(preReboot.isClosedByScreenOrLock)

        val postReboot = sessions[1]
        assertEquals(readerPkg, postReboot.packageName)
        assertEquals(2 * minute, postReboot.endedAtMs - postReboot.startedAtMs)
        assertEquals(2 * minute, postReboot.activeEngagedMs)
        assertEquals(0L, postReboot.passiveIdleMs)
        assertFalse(postReboot.isClosedByScreenOrLock)
    }

    @Test
    fun sixtyMinuteSessionWithLastInteractionAt18MinSplitsActiveAndPassive() {
        val t0 = 1_000L
        val events = mutableListOf(
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, notebookPkg, "DocActivity")
        )
        // Regular user touches every 2 minutes through minute 18.
        for (m in 2..18 step 2) {
            events.add(event(t0 + m * minute, UsageSessionReconstructor.USER_INTERACTION, notebookPkg))
        }
        events.add(event(t0 + 60 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, notebookPkg, "DocActivity"))

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 90 * minute,
            config = ReconstructConfig(idleSplitThresholdMs = 3 * minute)
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        // Active: 0..18m + 3m grace window = 21m; Passive: 21..60m = 39m.
        assertEquals(21 * minute, s.activeEngagedMs)
        assertEquals(39 * minute, s.passiveIdleMs)
        assertEquals(60 * minute, s.endedAtMs - s.startedAtMs)
        assertEquals(s.endedAtMs - s.startedAtMs, s.activeEngagedMs + s.passiveIdleMs)
        assertFalse(s.isClosedByScreenOrLock)
    }

    @Test
    fun fiveHourContinuousReadingSessionIsNotSilentlyDropped() {
        val t0 = 10_000L
        val events = mutableListOf(
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, readerPkg, "PdfActivity")
        )
        // Page turns every 2 minutes across 5 full hours (no 4-hour hard cap drop).
        for (m in 2..298 step 2) {
            events.add(event(t0 + m * minute, UsageSessionReconstructor.USER_INTERACTION, readerPkg))
        }
        events.add(event(t0 + 5 * hour, UsageSessionReconstructor.ACTIVITY_PAUSED, readerPkg, "PdfActivity"))

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 6 * hour
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(5 * hour, s.endedAtMs - s.startedAtMs)
        assertEquals(5 * hour, s.activeEngagedMs)
        assertEquals(0L, s.passiveIdleMs)
        assertEquals(s.endedAtMs - s.startedAtMs, s.activeEngagedMs + s.passiveIdleMs)
    }

    @Test
    fun activityStoppedClosesSessionWhenActivityPausedWasMissed() {
        val t0 = 20_000L
        val events = listOf(
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "TabbedActivity"),
            event(t0 + 2 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            event(t0 + 5 * minute, UsageSessionReconstructor.ACTIVITY_STOPPED, chromePkg, "TabbedActivity")
        )

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 20 * minute
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(5 * minute, s.endedAtMs - s.startedAtMs)
        assertEquals(5 * minute, s.activeEngagedMs)
        assertEquals(0L, s.passiveIdleMs)
        assertFalse(s.isClosedByScreenOrLock)
    }

    @Test
    fun duplicateOutOfOrderEventsAndEmptyInputAreHandledSafely() {
        assertTrue(UsageSessionReconstructor.reconstruct(emptyList(), windowEndMs = 10_000L).isEmpty())
        assertTrue(UsageSessionReconstructor.summarizeByPackage(emptyList()).isEmpty())

        val t0 = 50_000L
        // Intentionally out-of-order + duplicate resume/pause/interaction events.
        val events = listOf(
            event(t0 + 4 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg, "Main"),
            event(t0 + 4 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg, "Main"),
            event(t0 + 2 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            event(t0 + 2 * minute, UsageSessionReconstructor.USER_INTERACTION, chromePkg),
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            // Duplicate resume while already open must not reset or double-count.
            event(t0 + 1 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "Main"),
            // Stray pause for an app that was never resumed.
            event(t0 + 3 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, readerPkg, "Other")
        )

        val sessions = UsageSessionReconstructor.reconstruct(
            events = events,
            windowEndMs = t0 + 10 * minute
        )

        assertEquals(1, sessions.size)
        val s = sessions.single()
        assertEquals(chromePkg, s.packageName)
        assertEquals(t0, s.startedAtMs)
        assertEquals(t0 + 4 * minute, s.endedAtMs)
        assertEquals(4 * minute, s.activeEngagedMs)
        assertEquals(0L, s.passiveIdleMs)
    }

    @Test
    fun trailingOpenSessionCountsUpToWindowEndOnlyWhileScreenIsOn() {
        val t0 = 1_000L
        val screenOnEvents = listOf(
            event(t0, UsageSessionReconstructor.SCREEN_INTERACTIVE),
            event(t0 + 1 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, readerPkg, "Reader")
        )
        val onSessions = UsageSessionReconstructor.reconstruct(
            events = screenOnEvents,
            windowEndMs = t0 + 11 * minute
        )
        assertEquals(1, onSessions.size)
        assertEquals(10 * minute, onSessions.single().endedAtMs - onSessions.single().startedAtMs)
        assertEquals(3 * minute, onSessions.single().activeEngagedMs)
        assertEquals(7 * minute, onSessions.single().passiveIdleMs)
        assertFalse(onSessions.single().isClosedByScreenOrLock)

        val screenOffEvents = listOf(
            event(t0, UsageSessionReconstructor.SCREEN_NON_INTERACTIVE),
            event(t0 + 1 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, readerPkg, "Reader")
        )
        val offSessions = UsageSessionReconstructor.reconstruct(
            events = screenOffEvents,
            windowEndMs = t0 + 11 * minute
        )
        assertTrue(offSessions.isEmpty())
    }

    @Test
    fun summarizeByPackageAggregatesMultipleSessionsAndTracksLongestActive() {
        val t0 = 1_000L
        val events = listOf(
            event(t0, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "A"),
            event(t0 + 2 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg, "A"),
            event(t0 + 10 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg, "B"),
            event(t0 + 20 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg, "B"),
            event(t0 + 25 * minute, UsageSessionReconstructor.ACTIVITY_RESUMED, readerPkg, "Main"),
            event(t0 + 26 * minute, UsageSessionReconstructor.ACTIVITY_PAUSED, readerPkg, "Main")
        )

        val sessions = UsageSessionReconstructor.reconstruct(events, windowEndMs = t0 + 30 * minute)
        val summaries = UsageSessionReconstructor.summarizeByPackage(sessions)

        assertEquals(2, summaries.size)
        val chromeSummary = summaries[0]
        assertEquals(chromePkg, chromeSummary.packageName)
        assertEquals(2, chromeSummary.sessionCount)
        // Session A: 2m active, 0m passive; Session B: 3m active, 7m passive.
        assertEquals(5 * minute, chromeSummary.activeEngagedMs)
        assertEquals(7 * minute, chromeSummary.passiveIdleMs)
        assertEquals(3 * minute, chromeSummary.longestActiveMs)

        val readerSummary = summaries[1]
        assertEquals(readerPkg, readerSummary.packageName)
        assertEquals(1, readerSummary.sessionCount)
        assertEquals(1 * minute, readerSummary.activeEngagedMs)
        assertEquals(0L, readerSummary.passiveIdleMs)
        assertEquals(1 * minute, readerSummary.longestActiveMs)
    }

    @Test
    fun usageQuotaMathEvaluatesStrictlyAgainstActiveEngagedMsAndHandlesBoundaries() {
        val quota = DailyAppQuota(
            packageName = notebookPkg,
            limitActiveMs = 60 * minute,
            warnAtPercent = 80
        )

        // Null summary -> 0% OK.
        val emptyEval = UsageQuotaMath.evaluate(quota, summary = null)
        assertEquals(QuotaStatus.OK, emptyEval.status)
        assertEquals(0, emptyEval.percentUsed)
        assertEquals(60 * minute, emptyEval.remainingActiveMs)

        // High passiveIdleMs (4 hours) with low activeEngagedMs (20 min) must stay OK.
        val passiveHeavy = AppUsageSummary(
            packageName = notebookPkg,
            activeEngagedMs = 20 * minute,
            passiveIdleMs = 4 * hour,
            sessionCount = 2,
            longestActiveMs = 15 * minute
        )
        val okEval = UsageQuotaMath.evaluate(quota, passiveHeavy)
        assertEquals(QuotaStatus.OK, okEval.status)
        assertEquals(20 * minute, okEval.usedActiveMs)
        assertEquals(4 * hour, okEval.passiveIdleMs)
        assertEquals(40 * minute, okEval.remainingActiveMs)
        assertEquals(33, okEval.percentUsed)

        // 80% active (48 min / 60 min) hits WARNING.
        val warnSummary = AppUsageSummary(
            packageName = notebookPkg,
            activeEngagedMs = 48 * minute,
            passiveIdleMs = 2 * hour,
            sessionCount = 3,
            longestActiveMs = 25 * minute
        )
        val warnEval = UsageQuotaMath.evaluate(quota, warnSummary)
        assertEquals(QuotaStatus.WARNING, warnEval.status)
        assertEquals(80, warnEval.percentUsed)
        assertEquals(12 * minute, warnEval.remainingActiveMs)

        // 100% active (60 min / 60 min) hits EXCEEDED.
        val exceededSummary = AppUsageSummary(
            packageName = notebookPkg,
            activeEngagedMs = 60 * minute,
            passiveIdleMs = 10 * minute,
            sessionCount = 4,
            longestActiveMs = 30 * minute
        )
        val exceededEval = UsageQuotaMath.evaluate(quota, exceededSummary)
        assertEquals(QuotaStatus.EXCEEDED, exceededEval.status)
        assertEquals(100, exceededEval.percentUsed)
        assertEquals(0L, exceededEval.remainingActiveMs)

        // Zero or negative limitActiveMs returns EXCEEDED safely without division by zero.
        val zeroQuota = DailyAppQuota(packageName = notebookPkg, limitActiveMs = 0L)
        val zeroEval = UsageQuotaMath.evaluate(zeroQuota, summary = null)
        assertEquals(QuotaStatus.EXCEEDED, zeroEval.status)
        assertEquals(0L, zeroEval.limitActiveMs)
        assertEquals(0L, zeroEval.remainingActiveMs)
        assertEquals(100, zeroEval.percentUsed)
    }

    @Test
    fun zeroDurationWindowEndKeyguardAndWarnClampRegressions() {
        // 1. Zero-length session (endedAtMs == startedAtMs) must be dropped
        val zeroLen = UsageSessionReconstructor.reconstruct(
            events = listOf(
                RawUsageEvent(1_000L, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg),
                RawUsageEvent(1_000L, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg)
            ),
            windowEndMs = 5_000L
        )
        assertTrue(zeroLen.isEmpty())

        // 2. Event at exact windowEndMs must be included (marks closedByScreenOrLock = true)
        val atBoundary = UsageSessionReconstructor.reconstruct(
            events = listOf(
                RawUsageEvent(1_000L, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg),
                RawUsageEvent(5_000L, UsageSessionReconstructor.SCREEN_NON_INTERACTIVE, "android")
            ),
            windowEndMs = 5_000L
        )
        assertEquals(1, atBoundary.size)
        assertTrue(atBoundary[0].isClosedByScreenOrLock)

        // 3. ACTIVITY_RESUMED while screen is interactive BUT keyguard is shown must be ignored
        val behindKeyguard = UsageSessionReconstructor.reconstruct(
            events = listOf(
                RawUsageEvent(1_000L, UsageSessionReconstructor.SCREEN_INTERACTIVE, "android"),
                RawUsageEvent(1_500L, UsageSessionReconstructor.KEYGUARD_SHOWN, "android"),
                RawUsageEvent(2_000L, UsageSessionReconstructor.ACTIVITY_RESUMED, chromePkg),
                RawUsageEvent(4_000L, UsageSessionReconstructor.ACTIVITY_PAUSED, chromePkg)
            ),
            windowEndMs = 5_000L
        )
        assertTrue(behindKeyguard.isEmpty())

        // 4. warnAtPercent > 100 must clamp to 100 at Long.MAX_VALUE overflow-safe boundary
        val largeQuota = DailyAppQuota(packageName = notebookPkg, limitActiveMs = Long.MAX_VALUE, warnAtPercent = 150)
        val largeSummary = AppUsageSummary(
            packageName = notebookPkg,
            activeEngagedMs = Long.MAX_VALUE - 1L,
            passiveIdleMs = 0L,
            sessionCount = 1,
            longestActiveMs = Long.MAX_VALUE - 1L
        )
        val clampedEval = UsageQuotaMath.evaluate(largeQuota, largeSummary)
        assertEquals(QuotaStatus.WARNING, clampedEval.status)
    }
}
