package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DurationInputMathTest {

    private val minDetoxMs = DigitalDetoxMath.MIN_DURATION_MS // 15m
    private val maxDetoxMs = DigitalDetoxMath.MAX_DURATION_MS // 24h
    private val minTimerMs = 30_000L // 30s
    private val maxTimerMs = 7L * DurationInputMath.MS_PER_DAY // 168h

    @Test
    fun parsesValidHhMmWithinBoundsAndHandlesSingleEmptyField() {
        val detox = DurationInputMath.evaluateCustomDuration("01", "45", minDetoxMs, maxDetoxMs)
        assertTrue(detox.isValid)
        assertEquals(DurationValidationError.NONE, detox.error)
        assertEquals(105L * DurationInputMath.MS_PER_MINUTE, detox.parsedMs)
        assertNull(detox.errorMessage)

        val minsOnly = DurationInputMath.evaluateCustomDuration("", "30", minDetoxMs, maxDetoxMs)
        assertTrue(minsOnly.isValid)
        assertEquals(30L * DurationInputMath.MS_PER_MINUTE, minsOnly.parsedMs)

        val hoursOnly = DurationInputMath.evaluateCustomDuration("24", "", minDetoxMs, maxDetoxMs)
        assertTrue(hoursOnly.isValid)
        assertEquals(maxDetoxMs, hoursOnly.parsedMs)

        val threeDigitTimer = DurationInputMath.evaluateCustomDuration("168", "00", minTimerMs, maxTimerMs)
        assertTrue(threeDigitTimer.isValid)
        assertEquals(maxTimerMs, threeDigitTimer.parsedMs)
    }

    @Test
    fun rejectsEmptyInvalidNonDigitsAndMinutesAbove59() {
        val bothEmpty = DurationInputMath.evaluateCustomDuration("", " ", minDetoxMs, maxDetoxMs)
        assertFalse(bothEmpty.isValid)
        assertEquals(DurationValidationError.EMPTY_OR_INVALID, bothEmpty.error)
        assertNull(bothEmpty.parsedMs)

        val nonDigits = DurationInputMath.evaluateCustomDuration("1a", "15", minDetoxMs, maxDetoxMs)
        assertFalse(nonDigits.isValid)
        assertEquals(DurationValidationError.EMPTY_OR_INVALID, nonDigits.error)

        val badMinutes = DurationInputMath.evaluateCustomDuration("01", "60", minDetoxMs, maxDetoxMs)
        assertFalse(badMinutes.isValid)
        assertEquals(DurationValidationError.MINUTES_OUT_OF_RANGE, badMinutes.error)
        assertNotNull(badMinutes.errorMessage)
    }

    @Test
    fun rejectsZeroBelowMinAboveMaxAndHugeOverflowWithSafeClamping() {
        val zero = DurationInputMath.evaluateCustomDuration("00", "00", minDetoxMs, maxDetoxMs)
        assertFalse(zero.isValid)
        assertEquals(DurationValidationError.ZERO_DURATION, zero.error)
        assertEquals(minDetoxMs, zero.clampedMs)

        val belowMin = DurationInputMath.evaluateCustomDuration("00", "14", minDetoxMs, maxDetoxMs)
        assertFalse(belowMin.isValid)
        assertEquals(DurationValidationError.BELOW_MIN, belowMin.error)
        assertEquals(minDetoxMs, belowMin.clampedMs)

        val aboveDetoxMax = DurationInputMath.evaluateCustomDuration("24", "01", minDetoxMs, maxDetoxMs)
        assertFalse(aboveDetoxMax.isValid)
        assertEquals(DurationValidationError.ABOVE_MAX, aboveDetoxMax.error)
        assertEquals(maxDetoxMs, aboveDetoxMax.clampedMs)

        val aboveTimerMax = DurationInputMath.evaluateCustomDuration("168", "01", minTimerMs, maxTimerMs)
        assertFalse(aboveTimerMax.isValid)
        assertEquals(DurationValidationError.ABOVE_MAX, aboveTimerMax.error)
        assertEquals(maxTimerMs, aboveTimerMax.clampedMs)

        val overflow = DurationInputMath.evaluateCustomDuration("9999999999999999", "59", minTimerMs, maxTimerMs)
        assertFalse(overflow.isValid)
        assertEquals(DurationValidationError.ABOVE_MAX, overflow.error)
        assertEquals(maxTimerMs, overflow.clampedMs)

        assertEquals(minDetoxMs, DurationInputMath.clampDurationMs(1_000L, minDetoxMs, maxDetoxMs))
        assertEquals(maxDetoxMs, DurationInputMath.clampDurationMs(maxTimerMs, minDetoxMs, maxDetoxMs))
    }

    @Test
    fun enforcesStrictUpwardOnlyBoundaryWhenLockedFloorPresent() {
        val floor1h = 1L * DurationInputMath.MS_PER_HOUR

        val shorter = DurationInputMath.evaluateCustomDuration("00", "45", minTimerMs, maxTimerMs, lockedFloorMs = floor1h)
        assertFalse(shorter.isValid)
        assertEquals(DurationValidationError.NOT_UPWARD_EXTENSION, shorter.error)

        val equal = DurationInputMath.evaluateCustomDuration("01", "00", minTimerMs, maxTimerMs, lockedFloorMs = floor1h)
        assertFalse(equal.isValid)
        assertEquals(DurationValidationError.NOT_UPWARD_EXTENSION, equal.error)

        val extended = DurationInputMath.evaluateCustomDuration("01", "01", minTimerMs, maxTimerMs, lockedFloorMs = floor1h)
        assertTrue(extended.isValid)
        assertEquals(61L * DurationInputMath.MS_PER_MINUTE, extended.parsedMs)

        val from30sTo1m = DurationInputMath.evaluateCustomDuration("00", "01", minTimerMs, maxTimerMs, lockedFloorMs = minTimerMs)
        assertTrue(from30sTo1m.isValid)
        assertEquals(DurationInputMath.MS_PER_MINUTE, from30sTo1m.parsedMs)

        val atMaxCap = DurationInputMath.evaluateCustomDuration("168", "00", minTimerMs, maxTimerMs, lockedFloorMs = maxTimerMs)
        assertFalse(atMaxCap.isValid)
        assertEquals(DurationValidationError.NOT_UPWARD_EXTENSION, atMaxCap.error)
    }

    @Test
    fun formatsDigitsCompactLabelsAndEffectiveLockedDurationCleanly() {
        assertEquals(2, DurationInputMath.maxHourDigits(maxDetoxMs))
        assertEquals(3, DurationInputMath.maxHourDigits(maxTimerMs))

        assertEquals("00", DurationInputMath.formatHourPart(30_000L))
        assertEquals("00", DurationInputMath.formatMinutePart(30_000L))
        assertEquals("02", DurationInputMath.formatHourPart(150L * DurationInputMath.MS_PER_MINUTE))
        assertEquals("30", DurationInputMath.formatMinutePart(150L * DurationInputMath.MS_PER_MINUTE))
        assertEquals("168", DurationInputMath.formatHourPart(maxTimerMs))

        assertEquals("30s", DurationInputMath.formatDurationCompact(30_000L))
        assertEquals("45m", DurationInputMath.formatDurationCompact(45L * DurationInputMath.MS_PER_MINUTE))
        assertEquals("1h", DurationInputMath.formatDurationCompact(1L * DurationInputMath.MS_PER_HOUR))
        assertEquals("2h 30m", DurationInputMath.formatDurationCompact(150L * DurationInputMath.MS_PER_MINUTE))
        assertEquals("24h", DurationInputMath.formatDurationCompact(maxDetoxMs))
        assertEquals("7d", DurationInputMath.formatDurationCompact(maxTimerMs))

        assertEquals(
            150L * DurationInputMath.MS_PER_MINUTE,
            DurationInputMath.resolveEffectiveLockedDurationMs(
                isLocked = true,
                armedDurationMs = 150L * DurationInputMath.MS_PER_MINUTE,
                preferredDurationMs = 30_000L,
                pendingCooldownDurationMs = null
            )
        )
        assertEquals(
            90L * DurationInputMath.MS_PER_MINUTE,
            DurationInputMath.resolveEffectiveLockedDurationMs(
                isLocked = false,
                armedDurationMs = 150L * DurationInputMath.MS_PER_MINUTE,
                preferredDurationMs = 90L * DurationInputMath.MS_PER_MINUTE,
                pendingCooldownDurationMs = null
            )
        )
    }
}
