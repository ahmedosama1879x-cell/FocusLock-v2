package com.focuslock.app.domain

import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ZenRulePolicyMathTest {

    private fun hm(hour: Int, minute: Int = 0): Int = hour * 60 + minute

    private val allDays = DayOfWeek.values().toSet()

    private val daytimeWorkWindow = ZenWindowSpec(
        id = "work",
        enabled = true,
        daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
        startMinuteOfDay = hm(9, 0),
        endMinuteOfDay = hm(17, 0),
        effects = ZenEffectSpec(grayscale = true, dimWallpaper = false, nightMode = false, suppressAmbientDisplay = false),
        interruptionTier = ZenInterruptionTier.PRIORITY_ONLY
    )

    private val mondayOvernightWindow = ZenWindowSpec(
        id = "mon-sleep",
        enabled = true,
        daysOfWeek = setOf(DayOfWeek.MONDAY),
        startMinuteOfDay = hm(22, 0),
        endMinuteOfDay = hm(7, 0),
        effects = ZenEffectSpec(
            grayscale = true,
            dimWallpaper = true,
            nightMode = true,
            suppressAmbientDisplay = true
        ),
        interruptionTier = ZenInterruptionTier.ALARMS_ONLY
    )

    @Test
    fun sameDayWindowEvaluatesInclusiveStartAndExclusiveEnd() {
        val before = ZenRulePolicyMath.evaluate(listOf(daytimeWorkWindow), DayOfWeek.MONDAY, hm(8, 59))
        assertFalse(before.isActive)
        assertEquals(ZenInterruptionTier.ALL, before.effectiveInterruptionTier)
        assertEquals(1, before.nextTransitionMinutes)

        val atStart = ZenRulePolicyMath.evaluate(listOf(daytimeWorkWindow), DayOfWeek.MONDAY, hm(9, 0))
        assertTrue(atStart.isActive)
        assertTrue(atStart.effectiveEffects.grayscale)
        assertEquals(ZenInterruptionTier.PRIORITY_ONLY, atStart.effectiveInterruptionTier)
        assertEquals(listOf("work"), atStart.activeWindowIds)
        assertEquals(8 * 60, atStart.nextTransitionMinutes)

        val atEnd = ZenRulePolicyMath.evaluate(listOf(daytimeWorkWindow), DayOfWeek.MONDAY, hm(17, 0))
        assertFalse(atEnd.isActive)
        assertEquals(ZenInterruptionTier.ALL, atEnd.effectiveInterruptionTier)
        assertTrue(atEnd.activeWindowIds.isEmpty())
    }

    @Test
    fun overnightWindowHandlesMidnightRolloverAndPreviousDayMatching() {
        // Sunday night is NOT matched by Monday-only overnight rule
        val sundayLate = ZenRulePolicyMath.evaluate(listOf(mondayOvernightWindow), DayOfWeek.SUNDAY, hm(23, 0))
        assertFalse(sundayLate.isActive)

        // Monday 22:00 starts active
        val monStart = ZenRulePolicyMath.evaluate(listOf(mondayOvernightWindow), DayOfWeek.MONDAY, hm(22, 0))
        assertTrue(monStart.isActive)
        assertEquals(9 * 60, monStart.nextTransitionMinutes)

        // Tuesday 00:00 (midnight) and 06:59 remain active from Monday's rollover
        val tueMidnight = ZenRulePolicyMath.evaluate(listOf(mondayOvernightWindow), DayOfWeek.TUESDAY, hm(0, 0))
        assertTrue(tueMidnight.isActive)
        assertEquals(7 * 60, tueMidnight.nextTransitionMinutes)

        val tueJustBeforeEnd = ZenRulePolicyMath.evaluate(listOf(mondayOvernightWindow), DayOfWeek.TUESDAY, hm(6, 59))
        assertTrue(tueJustBeforeEnd.isActive)
        assertEquals(1, tueJustBeforeEnd.nextTransitionMinutes)

        // Tuesday 07:00 is exclusive end => inactive
        val tueEnd = ZenRulePolicyMath.evaluate(listOf(mondayOvernightWindow), DayOfWeek.TUESDAY, hm(7, 0))
        assertFalse(tueEnd.isActive)
        // Next Monday 22:00 is 6 days + 15 hours away
        assertEquals(6 * 1440 + 15 * 60, tueEnd.nextTransitionMinutes)
    }

    @Test
    fun sundayOvernightWrapsCleanlyAcrossWeekBoundaryIntoMonday() {
        val sundaySleep = mondayOvernightWindow.copy(
            id = "sun-sleep",
            daysOfWeek = setOf(DayOfWeek.SUNDAY)
        )

        val sunLate = ZenRulePolicyMath.evaluate(listOf(sundaySleep), DayOfWeek.SUNDAY, hm(23, 30))
        assertTrue(sunLate.isActive)
        assertEquals(7 * 60 + 30, sunLate.nextTransitionMinutes)

        val monEarly = ZenRulePolicyMath.evaluate(listOf(sundaySleep), DayOfWeek.MONDAY, hm(3, 0))
        assertTrue(monEarly.isActive)
        assertEquals(4 * 60, monEarly.nextTransitionMinutes)

        val monAfterEnd = ZenRulePolicyMath.evaluate(listOf(sundaySleep), DayOfWeek.MONDAY, hm(7, 0))
        assertFalse(monAfterEnd.isActive)
        assertEquals(6 * 1440 + 15 * 60, monAfterEnd.nextTransitionMinutes)
    }

    @Test
    fun overlappingWindowsUnionVisualEffectsAndPickStrictestInterruptionTier() {
        val softWindow = ZenWindowSpec(
            id = "evening-winddown",
            enabled = true,
            daysOfWeek = allDays,
            startMinuteOfDay = hm(21, 0),
            endMinuteOfDay = hm(23, 0),
            effects = ZenEffectSpec(
                grayscale = true,
                dimWallpaper = true,
                nightMode = false,
                suppressAmbientDisplay = false
            ),
            interruptionTier = ZenInterruptionTier.PRIORITY_ONLY
        )
        val strictWindow = ZenWindowSpec(
            id = "deep-sleep",
            enabled = true,
            daysOfWeek = allDays,
            startMinuteOfDay = hm(22, 0),
            endMinuteOfDay = hm(6, 0),
            effects = ZenEffectSpec(
                grayscale = false,
                dimWallpaper = false,
                nightMode = true,
                suppressAmbientDisplay = true
            ),
            interruptionTier = ZenInterruptionTier.NONE
        )

        // At 21:30 only softWindow matches -> next transition is 22:00 when strictWindow joins
        val at2130 = ZenRulePolicyMath.evaluate(listOf(softWindow, strictWindow), DayOfWeek.THURSDAY, hm(21, 30))
        assertTrue(at2130.isActive)
        assertTrue(at2130.effectiveEffects.grayscale)
        assertTrue(at2130.effectiveEffects.dimWallpaper)
        assertFalse(at2130.effectiveEffects.nightMode)
        assertFalse(at2130.effectiveEffects.suppressAmbientDisplay)
        assertEquals(ZenInterruptionTier.PRIORITY_ONLY, at2130.effectiveInterruptionTier)
        assertEquals(30, at2130.nextTransitionMinutes)

        // At 22:30 both overlap -> union of all 4 visual flags, strictest tier NONE wins
        val at2230 = ZenRulePolicyMath.evaluate(listOf(softWindow, strictWindow), DayOfWeek.THURSDAY, hm(22, 30))
        assertTrue(at2230.isActive)
        assertTrue(at2230.effectiveEffects.grayscale)
        assertTrue(at2230.effectiveEffects.dimWallpaper)
        assertTrue(at2230.effectiveEffects.nightMode)
        assertTrue(at2230.effectiveEffects.suppressAmbientDisplay)
        assertEquals(ZenInterruptionTier.NONE, at2230.effectiveInterruptionTier)
        assertEquals(listOf("evening-winddown", "deep-sleep"), at2230.activeWindowIds)
        // At 23:00 softWindow ends (grayscale/dimWallpaper turn off), so next transition is 30 min
        assertEquals(30, at2230.nextTransitionMinutes)

        // Order independence: reversing input list yields identical effects and tier
        val reversed = ZenRulePolicyMath.evaluate(listOf(strictWindow, softWindow), DayOfWeek.THURSDAY, hm(22, 30))
        assertEquals(at2230.effectiveEffects, reversed.effectiveEffects)
        assertEquals(at2230.effectiveInterruptionTier, reversed.effectiveInterruptionTier)
        assertEquals(at2230.nextTransitionMinutes, reversed.nextTransitionMinutes)
    }

    @Test
    fun identicalBackToBackWindowsSkipRedundantSeamBoundary() {
        val am = ZenWindowSpec(
            id = "am",
            enabled = true,
            daysOfWeek = allDays,
            startMinuteOfDay = hm(9, 0),
            endMinuteOfDay = hm(12, 0),
            effects = ZenEffectSpec(grayscale = true),
            interruptionTier = ZenInterruptionTier.PRIORITY_ONLY
        )
        val pm = am.copy(id = "pm", startMinuteOfDay = hm(12, 0), endMinuteOfDay = hm(15, 0))

        val eval = ZenRulePolicyMath.evaluate(listOf(am, pm), DayOfWeek.TUESDAY, hm(10, 0))
        assertTrue(eval.isActive)
        // Policy does not change at 12:00 seam; next real transition is 15:00 (300 min)
        assertEquals(5 * 60, eval.nextTransitionMinutes)
    }

    @Test
    fun disabledOrInvalidWindowsReturnInactiveAndNullNextTransition() {
        val disabled = daytimeWorkWindow.copy(enabled = false)
        val zeroLength = daytimeWorkWindow.copy(startMinuteOfDay = hm(10, 0), endMinuteOfDay = hm(10, 0))
        val emptyDays = daytimeWorkWindow.copy(daysOfWeek = emptySet())
        val outOfRangeStart = daytimeWorkWindow.copy(startMinuteOfDay = -1)
        val outOfRangeEnd = daytimeWorkWindow.copy(endMinuteOfDay = 1440)

        val eval = ZenRulePolicyMath.evaluate(
            listOf(disabled, zeroLength, emptyDays, outOfRangeStart, outOfRangeEnd),
            DayOfWeek.MONDAY,
            hm(12, 0)
        )
        assertFalse(eval.isActive)
        assertNull(eval.nextTransitionMinutes)
        assertTrue(eval.effectiveEffects.allowAlarms)
        assertTrue(eval.effectiveEffects.allowEmergency)

        val emptyEval = ZenRulePolicyMath.evaluate(emptyList(), DayOfWeek.MONDAY, hm(12, 0))
        assertFalse(emptyEval.isActive)
        assertNull(emptyEval.nextTransitionMinutes)
    }

    @Test
    fun continuous24x7IdenticalCoverageReturnsNullNextTransition() {
        val firstHalf = ZenWindowSpec(
            id = "h1",
            enabled = true,
            daysOfWeek = allDays,
            startMinuteOfDay = hm(0, 0),
            endMinuteOfDay = hm(12, 0),
            effects = ZenEffectSpec(grayscale = true),
            interruptionTier = ZenInterruptionTier.ALARMS_ONLY
        )
        val secondHalf = firstHalf.copy(
            id = "h2",
            startMinuteOfDay = hm(12, 0),
            endMinuteOfDay = hm(0, 0)
        )

        val eval = ZenRulePolicyMath.evaluate(listOf(firstHalf, secondHalf), DayOfWeek.WEDNESDAY, hm(10, 0))
        assertTrue(eval.isActive)
        assertNull(eval.nextTransitionMinutes)
    }

    @Test
    fun safetyInvariantsAlwaysForceAllowAlarmsAndAllowEmergencyTrue() {
        val unsafeSpec = ZenEffectSpec(
            grayscale = true,
            dimWallpaper = true,
            nightMode = false,
            suppressAmbientDisplay = true,
            allowAlarms = false,
            allowEmergency = false
        )
        val normalized = ZenRulePolicyMath.normalizeEffects(unsafeSpec)
        assertTrue(normalized.allowAlarms)
        assertTrue(normalized.allowEmergency)
        assertTrue(normalized.grayscale)
        assertTrue(normalized.dimWallpaper)
        assertFalse(normalized.nightMode)
        assertTrue(normalized.suppressAmbientDisplay)

        val unsafeWindow = ZenWindowSpec(
            id = "unsafe-attempt",
            enabled = true,
            daysOfWeek = setOf(DayOfWeek.MONDAY),
            startMinuteOfDay = hm(10, 0),
            endMinuteOfDay = hm(12, 0),
            effects = unsafeSpec,
            interruptionTier = ZenInterruptionTier.NONE
        )

        val activeEval = ZenRulePolicyMath.evaluate(listOf(unsafeWindow), DayOfWeek.MONDAY, hm(11, 0))
        assertTrue(activeEval.isActive)
        assertTrue(activeEval.effectiveEffects.allowAlarms)
        assertTrue(activeEval.effectiveEffects.allowEmergency)

        val inactiveEval = ZenRulePolicyMath.evaluate(listOf(unsafeWindow), DayOfWeek.MONDAY, hm(13, 0))
        assertFalse(inactiveEval.isActive)
        assertTrue(inactiveEval.effectiveEffects.allowAlarms)
        assertTrue(inactiveEval.effectiveEffects.allowEmergency)
    }

    @Test
    fun rejectsOutOfRangeNowMinuteOfDay() {
        for (badMinute in listOf(-1, 1440, 2000)) {
            try {
                ZenRulePolicyMath.evaluate(listOf(daytimeWorkWindow), DayOfWeek.MONDAY, badMinute)
                fail("Expected IllegalArgumentException for nowMinuteOfDay=$badMinute")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }
}
