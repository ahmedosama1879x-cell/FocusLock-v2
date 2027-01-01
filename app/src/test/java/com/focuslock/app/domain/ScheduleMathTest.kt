package com.focuslock.app.domain

import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleMathTest {

    private val utc: ZoneId = ZoneId.of("UTC")
    private val cairo: ZoneId = ZoneId.of("Africa/Cairo")

    private fun hm(hour: Int, minute: Int = 0): Int = hour * 60 + minute

    private fun zdt(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId = utc
    ): ZonedDateTime = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone)

    private val sameDayRule = ScheduleRule(
        id = "work",
        enabled = true,
        startMinuteOfDay = hm(9, 0),
        endMinuteOfDay = hm(17, 0),
        daysOfWeekMask = ScheduleMath.ALL_DAYS_MASK
    )

    private val mondayOvernightRule = ScheduleRule(
        id = "mon-night",
        enabled = true,
        startMinuteOfDay = hm(23, 0),
        endMinuteOfDay = hm(6, 0),
        daysOfWeekMask = ScheduleMath.dayBit(DayOfWeek.MONDAY)
    )

    @Test fun sameDayWindowBeforeStartIsInactive() {
        val now = zdt(2026, 6, 1, 8, 59) // Monday 08:59
        assertFalse(ScheduleMath.isRuleActiveAt(sameDayRule, now))
    }

    @Test fun sameDayWindowAtExactStartIsActive() {
        val now = zdt(2026, 6, 1, 9, 0) // Monday 09:00 (inclusive)
        assertTrue(ScheduleMath.isRuleActiveAt(sameDayRule, now))
    }

    @Test fun sameDayWindowInsideIsActive() {
        val now = zdt(2026, 6, 1, 13, 30) // Monday 13:30
        assertTrue(ScheduleMath.isRuleActiveAt(sameDayRule, now))
    }

    @Test fun sameDayWindowAtExactEndIsInactive() {
        val now = zdt(2026, 6, 1, 17, 0) // Monday 17:00 (exclusive)
        assertFalse(ScheduleMath.isRuleActiveAt(sameDayRule, now))
    }

    @Test fun sameDayWindowAfterEndIsInactive() {
        val now = zdt(2026, 6, 1, 17, 1) // Monday 17:01
        assertFalse(ScheduleMath.isRuleActiveAt(sameDayRule, now))
    }

    @Test fun overnightWindowMondayOnlyActiveMondayLateAndTuesdayEarly() {
        // 2026-06-01 is Monday, 2026-06-02 is Tuesday
        assertTrue(ScheduleMath.isRuleActiveAt(mondayOvernightRule, zdt(2026, 6, 1, 23, 30)))
        assertTrue(ScheduleMath.isRuleActiveAt(mondayOvernightRule, zdt(2026, 6, 2, 2, 0)))
    }

    @Test fun overnightWindowMondayOnlyInactiveTuesdayAtEndAndSundayLate() {
        // 2026-05-31 is Sunday, 2026-06-02 is Tuesday
        assertFalse(ScheduleMath.isRuleActiveAt(mondayOvernightRule, zdt(2026, 6, 2, 6, 0)))
        assertFalse(ScheduleMath.isRuleActiveAt(mondayOvernightRule, zdt(2026, 5, 31, 23, 30)))
    }

    @Test fun nextTransitionAcrossMidnightFindsMorningEnd() {
        val now = zdt(2026, 6, 1, 23, 30) // Monday 23:30
        val transition = ScheduleMath.nextTransitionAfter(listOf(mondayOvernightRule), now)
        assertNotNull(transition)
        assertEquals(zdt(2026, 6, 2, 6, 0), transition!!.instant)
        assertFalse(transition.targetActive)
    }

    @Test fun nextTransitionAcrossMultiDayGapFindsNextMatchingDay() {
        val fridayOnly = ScheduleRule(
            id = "fri",
            enabled = true,
            startMinuteOfDay = hm(20, 0),
            endMinuteOfDay = hm(22, 0),
            daysOfWeekMask = ScheduleMath.dayBit(DayOfWeek.FRIDAY)
        )
        val saturday = zdt(2026, 6, 6, 10, 0) // Saturday 10:00
        val transition = ScheduleMath.nextTransitionAfter(listOf(fridayOnly), saturday)
        assertNotNull(transition)
        assertEquals(zdt(2026, 6, 12, 20, 0), transition!!.instant) // Next Friday 20:00
        assertTrue(transition.targetActive)
    }

    @Test fun overlappingRulesSkipRedundantInnerBoundaries() {
        val r1 = ScheduleRule("r1", true, hm(22, 0), hm(2, 0), ScheduleMath.ALL_DAYS_MASK)
        val r2 = ScheduleRule("r2", true, hm(1, 0), hm(6, 0), ScheduleMath.ALL_DAYS_MASK)
        val now = zdt(2026, 6, 1, 23, 0) // Monday 23:00

        assertTrue(ScheduleMath.isAnyRuleActiveAt(listOf(r1, r2), now))
        val transition = ScheduleMath.nextTransitionAfter(listOf(r1, r2), now)
        assertNotNull(transition)
        assertEquals(zdt(2026, 6, 2, 6, 0), transition!!.instant)
        assertFalse(transition.targetActive)
    }

    @Test fun backToBackRulesSkipSeamBoundary() {
        val morning = ScheduleRule("am", true, hm(9, 0), hm(12, 0), ScheduleMath.ALL_DAYS_MASK)
        val afternoon = ScheduleRule("pm", true, hm(12, 0), hm(15, 0), ScheduleMath.ALL_DAYS_MASK)
        val now = zdt(2026, 6, 1, 10, 0)

        val transition = ScheduleMath.nextTransitionAfter(listOf(morning, afternoon), now)
        assertNotNull(transition)
        assertEquals(zdt(2026, 6, 1, 15, 0), transition!!.instant)
        assertFalse(transition.targetActive)
    }

    @Test fun disabledRuleIsInactiveAndReturnsNullTransition() {
        val disabled = sameDayRule.copy(enabled = false)
        val now = zdt(2026, 6, 1, 12, 0)
        assertFalse(ScheduleMath.isRuleActiveAt(disabled, now))
        assertNull(ScheduleMath.nextTransitionAfter(listOf(disabled), now))
    }

    @Test fun equalStartAndEndIsInactiveAndReturnsNullTransition() {
        val zeroLength = sameDayRule.copy(startMinuteOfDay = hm(10, 0), endMinuteOfDay = hm(10, 0))
        val now = zdt(2026, 6, 1, 10, 0)
        assertFalse(ScheduleMath.isRuleActiveAt(zeroLength, now))
        assertNull(ScheduleMath.nextTransitionAfter(listOf(zeroLength), now))
    }

    @Test fun zeroDayMaskAndOutOfRangeMinutesAreInactiveAndReturnNull() {
        val noDays = sameDayRule.copy(daysOfWeekMask = 0)
        val negativeStart = sameDayRule.copy(startMinuteOfDay = -1)
        val overflowEnd = sameDayRule.copy(endMinuteOfDay = 1440)
        val now = zdt(2026, 6, 1, 12, 0)

        val invalidRules = listOf(noDays, negativeStart, overflowEnd)
        assertFalse(ScheduleMath.isAnyRuleActiveAt(invalidRules, now))
        assertNull(ScheduleMath.nextTransitionAfter(invalidRules, now))
    }

    @Test fun continuous24x7CoverageReturnsNullTransition() {
        val firstHalf = ScheduleRule("h1", true, hm(0, 0), hm(12, 0), ScheduleMath.ALL_DAYS_MASK)
        val secondHalf = ScheduleRule("h2", true, hm(12, 0), hm(0, 0), ScheduleMath.ALL_DAYS_MASK)
        val now = zdt(2026, 6, 1, 10, 0)

        assertTrue(ScheduleMath.isAnyRuleActiveAt(listOf(firstHalf, secondHalf), now))
        assertNull(ScheduleMath.nextTransitionAfter(listOf(firstHalf, secondHalf), now))
    }

    @Test fun cairoDstSpringForwardProducesStrictlyIncreasingTransition() {
        // Africa/Cairo springs forward on last Friday of April (2026-04-24 00:00 -> 01:00)
        val rule = ScheduleRule("dst-spring", true, hm(23, 0), hm(6, 0), ScheduleMath.ALL_DAYS_MASK)
        val now = zdt(2026, 4, 23, 23, 30, cairo)

        assertTrue(ScheduleMath.isRuleActiveAt(rule, now))
        val transition = ScheduleMath.nextTransitionAfter(listOf(rule), now)
        assertNotNull(transition)
        assertTrue(transition!!.instant.isAfter(now))
        assertFalse(transition.targetActive)
    }

    @Test fun cairoDstFallBackProducesStrictlyIncreasingTransition() {
        // Africa/Cairo falls back on last Thursday of October (2026-10-29 24:00 -> 23:00)
        val rule = ScheduleRule("dst-fall", true, hm(23, 0), hm(6, 0), ScheduleMath.ALL_DAYS_MASK)
        val now = zdt(2026, 10, 29, 22, 30, cairo)

        assertFalse(ScheduleMath.isRuleActiveAt(rule, now))
        val startTransition = ScheduleMath.nextTransitionAfter(listOf(rule), now)
        assertNotNull(startTransition)
        assertTrue(startTransition!!.instant.isAfter(now))
        assertTrue(startTransition.targetActive)

        val endTransition = ScheduleMath.nextTransitionAfter(listOf(rule), startTransition.instant)
        assertNotNull(endTransition)
        assertTrue(endTransition!!.instant.isAfter(startTransition.instant))
        assertFalse(endTransition.targetActive)
    }

    @Test
    fun nextTransitionCoversYesterdayOvernightAndSevenDaysAhead() {
        // Overnight rule started Monday 22:00 -> ends Tuesday 06:00 (requires dayOffset = -1)
        val mondayOnlyOvernight = ScheduleRule(
            id = "mon_night",
            enabled = true,
            startMinuteOfDay = hm(22, 0),
            endMinuteOfDay = hm(6, 0),
            daysOfWeekMask = ScheduleMath.dayBit(DayOfWeek.MONDAY)
        )
        val tuesdayEarly = zdt(2026, 12, 22, 3, 0, utc) // Tuesday
        val endFromYesterday = ScheduleMath.nextTransitionAfter(listOf(mondayOnlyOvernight), tuesdayEarly)
        assertNotNull(endFromYesterday)
        assertEquals(zdt(2026, 12, 22, 6, 0, utc), endFromYesterday!!.instant)
        assertFalse(endFromYesterday.targetActive)

        // Single-day rule after today's end transitions next week (requires dayOffset >= 7)
        val tuesdayDay = ScheduleRule(
            id = "tue_day",
            enabled = true,
            startMinuteOfDay = hm(9, 0),
            endMinuteOfDay = hm(10, 0),
            daysOfWeekMask = ScheduleMath.dayBit(DayOfWeek.TUESDAY)
        )
        val tuesdayAfternoon = zdt(2026, 12, 22, 15, 0, utc)
        val nextWeek = ScheduleMath.nextTransitionAfter(listOf(tuesdayDay), tuesdayAfternoon)
        assertNotNull(nextWeek)
        assertEquals(zdt(2026, 12, 29, 9, 0, utc), nextWeek!!.instant)
        assertTrue(nextWeek.targetActive)
    }
}
