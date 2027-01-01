package com.focuslock.app.domain

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CircadianUsageEventsMathTest {

    private fun ms(isoUtc: String): Long = ZonedDateTime.parse(isoUtc).toInstant().toEpochMilli()

    @Test
    fun crossMidnightBefore0430CountsPreviousEveningAndAfter0430ResetsStrictly() {
        // 01:15 UTC on Dec 27 -> logical day started at 04:30 UTC on Dec 26
        val at0115 = ms("2026-12-27T01:15:00Z")
        val beforeRolloverWindow = UsageQuotaMath.circadianDayWindow(at0115, zoneOffsetMinutes = 0)
        assertEquals(ms("2026-12-26T04:30:00Z"), beforeRolloverWindow.windowStartWallMs)

        val events = listOf(
            // Before 04:30 Dec 26 -> strictly ignored
            RawUsageEvent(ms("2026-12-26T04:00:00Z"), CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube"),
            RawUsageEvent(ms("2026-12-26T04:20:00Z"), CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.youtube"),
            // Evening Dec 26: 30m YouTube
            RawUsageEvent(ms("2026-12-26T23:00:00Z"), CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube"),
            RawUsageEvent(ms("2026-12-26T23:30:00Z"), CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.youtube"),
            // After midnight Dec 27: 15m Instagram (still same circadian day before 04:30)
            RawUsageEvent(ms("2026-12-27T00:45:00Z"), CircadianUsageEventsMath.MOVE_TO_FOREGROUND, "com.instagram.android"),
            RawUsageEvent(ms("2026-12-27T01:00:00Z"), CircadianUsageEventsMath.MOVE_TO_BACKGROUND, "com.instagram.android")
        )

        val reportBefore = CircadianUsageEventsMath.reconstructSinceBoundary(
            events = events,
            logicalDayStartMs = beforeRolloverWindow.windowStartWallMs,
            nowMs = at0115
        )
        assertEquals(45L * 60_000L, reportBefore.totalDistractionMs)
        assertEquals(2, reportBefore.topApps.size)
        assertEquals("com.youtube", reportBefore.topApps[0].packageName)
        assertEquals(30L * 60_000L, reportBefore.topApps[0].foregroundDurationMs)
        assertEquals("com.instagram.android", reportBefore.topApps[1].packageName)
        assertEquals(15L * 60_000L, reportBefore.topApps[1].foregroundDurationMs)

        // 04:35 UTC on Dec 27 -> logical day rolled over at 04:30 UTC Dec 27
        val at0435 = ms("2026-12-27T04:35:00Z")
        val afterRolloverWindow = UsageQuotaMath.circadianDayWindow(at0435, zoneOffsetMinutes = 0)
        assertEquals(ms("2026-12-27T04:30:00Z"), afterRolloverWindow.windowStartWallMs)
        val reportAfter = CircadianUsageEventsMath.reconstructSinceBoundary(
            events = events + listOf(
                RawUsageEvent(ms("2026-12-27T04:31:00Z"), CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.reddit.frontpage"),
                RawUsageEvent(ms("2026-12-27T04:34:00Z"), CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.reddit.frontpage")
            ),
            logicalDayStartMs = afterRolloverWindow.windowStartWallMs,
            nowMs = at0435
        )
        assertEquals(3L * 60_000L, reportAfter.totalDistractionMs)
        assertEquals(1, reportAfter.topApps.size)
        assertEquals("com.reddit.frontpage", reportAfter.topApps[0].packageName)
    }

    @Test
    fun screenNonInteractiveAndDeviceShutdownCloseOpenSessionsCleanly() {
        val start = 1_000_000L
        val events = listOf(
            RawUsageEvent(start + 1_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube"),
            RawUsageEvent(start + 61_000L, CircadianUsageEventsMath.SCREEN_NON_INTERACTIVE, "android"),
            // Ignored resume while screen is non-interactive
            RawUsageEvent(start + 90_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube"),
            RawUsageEvent(start + 120_000L, CircadianUsageEventsMath.SCREEN_INTERACTIVE, "android"),
            RawUsageEvent(start + 125_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.instagram.android"),
            RawUsageEvent(start + 185_000L, CircadianUsageEventsMath.DEVICE_SHUTDOWN, "android")
        )
        val report = CircadianUsageEventsMath.reconstructSinceBoundary(events, start, start + 300_000L)
        assertEquals(120_000L, report.totalDistractionMs)
        assertEquals(2, report.topApps.size)
        assertEquals(60_000L, report.topApps.first { it.packageName == "com.youtube" }.foregroundDurationMs)
        assertEquals(60_000L, report.topApps.first { it.packageName == "com.instagram.android" }.foregroundDurationMs)
        assertNull(report.activeForegroundPackage)
    }

    @Test
    fun openForegroundSessionIsClampedCleanlyToNowMs() {
        val start = 10_000L
        val now = 70_000L
        val events = listOf(
            RawUsageEvent(20_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.tiktok.app"),
            // Future event past nowMs must be ignored
            RawUsageEvent(90_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.tiktok.app")
        )
        val report = CircadianUsageEventsMath.reconstructSinceBoundary(events, start, now)
        assertEquals(50_000L, report.totalDistractionMs)
        assertEquals("com.tiktok.app", report.activeForegroundPackage)
        assertEquals(1, report.topApps.size)
        assertEquals(50_000L, report.topApps[0].foregroundDurationMs)
    }

    @Test
    fun outOfOrderAndDuplicateOverlappingResumesNeverDoubleCount() {
        val start = 0L
        val now = 100_000L
        val events = listOf(
            // Out of order + duplicate resume + overlapping second activity in same app
            RawUsageEvent(50_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.youtube", "WatchActivity"),
            RawUsageEvent(10_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube", "MainActivity"),
            RawUsageEvent(10_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube", "MainActivity"),
            RawUsageEvent(20_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.youtube", "WatchActivity"),
            RawUsageEvent(21_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.youtube", "MainActivity"),
            // Zero-duration interval must be ignored
            RawUsageEvent(60_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.zero.app"),
            RawUsageEvent(60_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.zero.app")
        )
        val report = CircadianUsageEventsMath.reconstructSinceBoundary(events, start, now)
        assertEquals(40_000L, report.totalDistractionMs)
        assertEquals(1, report.topApps.size)
        assertEquals("com.youtube", report.topApps[0].packageName)
        assertEquals(40_000L, report.topApps[0].foregroundDurationMs)
        assertEquals(1, report.topApps[0].sessionCount)
    }

    @Test
    fun excludesLauncherAndFocusLockFromTotalsWhileClosingPriorAppAndSortingTopApps() {
        val start = 0L
        val now = 600_000L
        val events = listOf(
            // App A: 60s, then switched directly to Samsung Launcher (closes A without PAUSED)
            RawUsageEvent(10_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.beta.app"),
            RawUsageEvent(70_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.sec.android.app.launcher"),
            // FocusLock self-time: 100s (must be excluded)
            RawUsageEvent(100_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.focuslock.app"),
            RawUsageEvent(200_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.focuslock.app"),
            // App B: 180s
            RawUsageEvent(210_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.alpha.app"),
            RawUsageEvent(390_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.alpha.app"),
            // App C: 60s (tie with App A -> alphabetical tie-break: com.beta.app < com.gamma.app)
            RawUsageEvent(400_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.gamma.app"),
            RawUsageEvent(460_000L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.gamma.app"),
            // Ends on Focus Launcher
            RawUsageEvent(470_000L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.focus.launcher")
        )
        val report = CircadianUsageEventsMath.reconstructSinceBoundary(events, start, now)
        assertEquals("com.focus.launcher", report.activeForegroundPackage)
        assertEquals(300_000L, report.totalDistractionMs)
        assertEquals(listOf("com.alpha.app", "com.beta.app", "com.gamma.app"), report.topApps.map { it.packageName })
        assertEquals(180_000L, report.topApps[0].foregroundDurationMs)
        assertEquals(60_000L, report.topApps[1].foregroundDurationMs)
        assertEquals(60_000L, report.topApps[2].foregroundDurationMs)
        assertTrue(report.topApps.none { it.packageName == "com.focuslock.app" || it.packageName == "com.sec.android.app.launcher" })
    }

    @Test
    fun formatsExactHoursAndMinutesAndAdvancesLiveForegroundPackage() {
        assertEquals("0h 0m", CircadianUsageEventsMath.formatHoursMinutes(0L))
        assertEquals("0h 0m", CircadianUsageEventsMath.formatHoursMinutes(-5_000L))
        assertEquals("0h 42m", CircadianUsageEventsMath.formatHoursMinutes(42L * 60_000L))
        assertEquals("2h 5m", CircadianUsageEventsMath.formatHoursMinutes((2L * 60L + 5L) * 60_000L))

        val held = CircadianUsageEventsMath.advanceForegroundPackage("com.youtube", emptyList(), 1_000L, 2_000L)
        assertEquals("com.youtube", held)

        val switched = CircadianUsageEventsMath.advanceForegroundPackage(
            previousPackage = "com.youtube",
            events = listOf(
                RawUsageEvent(1_200L, CircadianUsageEventsMath.ACTIVITY_PAUSED, "com.youtube"),
                RawUsageEvent(1_500L, CircadianUsageEventsMath.ACTIVITY_RESUMED, "com.instagram.android")
            ),
            sinceMs = 1_000L,
            nowMs = 2_000L
        )
        assertEquals("com.instagram.android", switched)

        val screenOff = CircadianUsageEventsMath.advanceForegroundPackage(
            previousPackage = "com.instagram.android",
            events = listOf(RawUsageEvent(1_800L, CircadianUsageEventsMath.SCREEN_NON_INTERACTIVE, "android")),
            sinceMs = 1_000L,
            nowMs = 2_000L
        )
        assertNull(screenOff)
    }
}
