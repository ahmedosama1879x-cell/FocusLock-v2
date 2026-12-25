package com.focuslock.app.domain

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageQuotaMathTest {

    private val minute = 60_000L
    private val hour = 60L * minute
    private val day = 24L * hour

    private fun utcMillis(year: Int, month: Int, dayOfMonth: Int, hourOfDay: Int, min: Int, sec: Int = 0, ms: Int = 0): Long =
        LocalDateTime.of(year, month, dayOfMonth, hourOfDay, min, sec, ms * 1_000_000)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    @Test
    fun lateNightAfterMidnightStaysOnPreviousLogicalQuotaDayUntilFourThirty() {
        val twoFifteenAm = utcMillis(2026, 4, 10, 2, 15)
        val window = UsageQuotaMath.circadianDayWindow(nowWallMs = twoFifteenAm)

        assertEquals(270, window.effectiveResetMinuteOfDay)
        assertEquals("2026-04-09", window.logicalDayKey)
        assertEquals(utcMillis(2026, 4, 9, 4, 30), window.windowStartWallMs)
        assertEquals(utcMillis(2026, 4, 10, 4, 30), window.nextResetWallMs)
        assertEquals(2 * hour + 15 * minute, window.remainingUntilResetMs)
        assertEquals("2026-04-09", UsageQuotaMath.circadianQuotaDayKey(twoFifteenAm))
        assertEquals(2 * hour + 15 * minute, UsageQuotaMath.remainingMsUntilCircadianReset(twoFifteenAm))
    }

    @Test
    fun exactCircadianBoundaryTransitionsLogicalDayAndResetsRemainingToFullDay() {
        val oneMsBeforeReset = utcMillis(2026, 4, 10, 4, 29, 59, 999)
        val beforeWindow = UsageQuotaMath.circadianDayWindow(oneMsBeforeReset)
        assertEquals("2026-04-09", beforeWindow.logicalDayKey)
        assertEquals(1L, beforeWindow.remainingUntilResetMs)
        assertEquals(utcMillis(2026, 4, 10, 4, 30), beforeWindow.nextResetWallMs)

        val exactReset = utcMillis(2026, 4, 10, 4, 30, 0, 0)
        val atResetWindow = UsageQuotaMath.circadianDayWindow(exactReset)
        assertEquals("2026-04-10", atResetWindow.logicalDayKey)
        assertEquals(day, atResetWindow.remainingUntilResetMs)
        assertEquals(exactReset, atResetWindow.windowStartWallMs)
        assertEquals(utcMillis(2026, 4, 11, 4, 30), atResetWindow.nextResetWallMs)
    }

    @Test
    fun daytimeAndPreMidnightStayOnCurrentLogicalDay() {
        val lateEvening = utcMillis(2026, 4, 10, 23, 45)
        val window = UsageQuotaMath.circadianDayWindow(lateEvening)

        assertEquals("2026-04-10", window.logicalDayKey)
        assertEquals(4 * hour + 45 * minute, window.remainingUntilResetMs)
        assertEquals(utcMillis(2026, 4, 10, 4, 30), window.windowStartWallMs)
        assertEquals(utcMillis(2026, 4, 11, 4, 30), window.nextResetWallMs)
    }

    @Test
    fun positiveAndNegativeZoneOffsetsApplyDeterministically() {
        // 02:00 UTC in UTC+03:00 is 05:00 local -> past 04:30 -> logical day 2026-04-10.
        val utc0200 = utcMillis(2026, 4, 10, 2, 0)
        val plusThree = UsageQuotaMath.circadianDayWindow(
            nowWallMs = utc0200,
            zoneOffsetMinutes = 180
        )
        assertEquals("2026-04-10", plusThree.logicalDayKey)
        assertEquals(utcMillis(2026, 4, 10, 1, 30), plusThree.windowStartWallMs)
        assertEquals(23 * hour + 30 * minute, plusThree.remainingUntilResetMs)

        // 05:00 UTC in UTC-05:00 is 00:00 local -> before 04:30 -> logical day 2026-04-09.
        val utc0500 = utcMillis(2026, 4, 10, 5, 0)
        val minusFive = UsageQuotaMath.circadianDayWindow(
            nowWallMs = utc0500,
            zoneOffsetMinutes = -300
        )
        assertEquals("2026-04-09", minusFive.logicalDayKey)
        assertEquals(4 * hour + 30 * minute, minusFive.remainingUntilResetMs)
    }

    @Test
    fun resetMinuteOfDayClampsOutOfRangeValuesToZeroThrough1439() {
        val midnight = utcMillis(2026, 4, 10, 0, 0)
        val clampedLow = UsageQuotaMath.circadianDayWindow(
            nowWallMs = midnight,
            resetMinuteOfDay = -45
        )
        assertEquals(0, clampedLow.effectiveResetMinuteOfDay)
        assertEquals("2026-04-10", clampedLow.logicalDayKey)
        assertEquals(day, clampedLow.remainingUntilResetMs)

        val clampedHigh = UsageQuotaMath.circadianDayWindow(
            nowWallMs = utcMillis(2026, 4, 10, 23, 58),
            resetMinuteOfDay = 9_999
        )
        assertEquals(1439, clampedHigh.effectiveResetMinuteOfDay)
        assertEquals("2026-04-09", clampedHigh.logicalDayKey)
        assertEquals(1 * minute, clampedHigh.remainingUntilResetMs)
    }

    @Test
    fun zoneOffsetClampsAndNegativeWallTimestampIsRejected() {
        val sample = utcMillis(2026, 4, 10, 12, 0)
        val clampedPos = UsageQuotaMath.circadianDayWindow(sample, zoneOffsetMinutes = 2_000, resetMinuteOfDay = 0)
        val exactMax = UsageQuotaMath.circadianDayWindow(sample, zoneOffsetMinutes = 18 * 60, resetMinuteOfDay = 0)
        assertEquals(exactMax, clampedPos)

        val clampedNeg = UsageQuotaMath.circadianDayWindow(sample, zoneOffsetMinutes = -2_000, resetMinuteOfDay = 0)
        val exactMin = UsageQuotaMath.circadianDayWindow(sample, zoneOffsetMinutes = -18 * 60, resetMinuteOfDay = 0)
        assertEquals(exactMin, clampedNeg)

        try {
            UsageQuotaMath.circadianDayWindow(nowWallMs = -1L)
            throw AssertionError("Expected IllegalArgumentException for negative nowWallMs")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun existingEvaluateBehaviorRemainsBackwardCompatible() {
        val quota = DailyAppQuota(packageName = "com.example.app", limitActiveMs = 30 * minute)
        val mismatchSummary = AppUsageSummary(
            packageName = "com.other.app",
            activeEngagedMs = 25 * minute,
            passiveIdleMs = 10 * minute,
            sessionCount = 1,
            longestActiveMs = 25 * minute
        )
        val eval = UsageQuotaMath.evaluate(quota, mismatchSummary)
        assertEquals(QuotaStatus.OK, eval.status)
        assertEquals(0L, eval.usedActiveMs)
        assertEquals(30 * minute, eval.remainingActiveMs)
    }
}
