package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResetTimerMathTest {

    private val tenMinMs = ResetTimerPreset.URGE_RESET_10M.durationMs
    private val fiftyMinMs = ResetTimerPreset.FOCUS_50M.durationMs

    private fun activeState(
        preset: ResetTimerPreset = ResetTimerPreset.URGE_RESET_10M,
        durationMs: Long = preset.durationMs,
        startedElapsedMs: Long = 10_000L,
        startedWallMs: Long = 1_700_000_000_000L,
        startedBootCount: Int = 5,
        active: Boolean = true
    ) = ResetTimerState(
        preset = preset,
        durationMs = durationMs,
        startedElapsedMs = startedElapsedMs,
        startedWallMs = startedWallMs,
        startedBootCount = startedBootCount,
        active = active
    )

    @Test fun presetsHaveExpectedDurationsAndLabels() {
        assertEquals(600_000L, ResetTimerPreset.URGE_RESET_10M.durationMs)
        assertEquals("10m Reset", ResetTimerPreset.URGE_RESET_10M.label)
        assertEquals(3_000_000L, ResetTimerPreset.FOCUS_50M.durationMs)
        assertEquals("50m Focus", ResetTimerPreset.FOCUS_50M.label)
        assertEquals(600_000L, ResetTimerPreset.BREAK_10M.durationMs)
        assertEquals("10m Break", ResetTimerPreset.BREAK_10M.label)
    }

    @Test fun sameBootStartAndMidpointCountdown() {
        val state = activeState()
        assertEquals(0L, ResetTimerMath.elapsedMs(state, 10_000L, state.startedWallMs, 5))
        assertEquals(tenMinMs, ResetTimerMath.remainingMs(state, 10_000L, state.startedWallMs, 5))
        assertFalse(ResetTimerMath.isFinished(state, 10_000L, state.startedWallMs, 5))
        assertEquals(0f, ResetTimerMath.progressFraction(state, 10_000L, state.startedWallMs, 5), 0.0001f)

        val midElapsed = state.startedElapsedMs + tenMinMs / 2
        val midWall = state.startedWallMs + tenMinMs / 2
        assertEquals(tenMinMs / 2, ResetTimerMath.elapsedMs(state, midElapsed, midWall, 5))
        assertEquals(tenMinMs / 2, ResetTimerMath.remainingMs(state, midElapsed, midWall, 5))
        assertFalse(ResetTimerMath.isFinished(state, midElapsed, midWall, 5))
        assertEquals(0.5f, ResetTimerMath.progressFraction(state, midElapsed, midWall, 5), 0.0001f)
    }

    @Test fun sameBootExactFinishAndPastFinish() {
        val state = activeState()
        val exactEndElapsed = state.startedElapsedMs + tenMinMs
        assertEquals(0L, ResetTimerMath.remainingMs(state, exactEndElapsed, state.startedWallMs + tenMinMs, 5))
        assertTrue(ResetTimerMath.isFinished(state, exactEndElapsed, state.startedWallMs + tenMinMs, 5))
        assertEquals(1f, ResetTimerMath.progressFraction(state, exactEndElapsed, state.startedWallMs + tenMinMs, 5), 0.0001f)

        val pastEndElapsed = exactEndElapsed + 120_000L
        assertEquals(tenMinMs + 120_000L, ResetTimerMath.elapsedMs(state, pastEndElapsed, state.startedWallMs, 5))
        assertEquals(0L, ResetTimerMath.remainingMs(state, pastEndElapsed, state.startedWallMs, 5))
        assertTrue(ResetTimerMath.isFinished(state, pastEndElapsed, state.startedWallMs, 5))
        assertEquals(1f, ResetTimerMath.progressFraction(state, pastEndElapsed, state.startedWallMs, 5), 0.0001f)
    }

    @Test fun sameBootIgnoresWallClockTampering() {
        val state = activeState(preset = ResetTimerPreset.FOCUS_50M)
        val nowElapsed = state.startedElapsedMs + 60_000L

        // Wall clock jumped 24 hours forward
        val forwardWall = state.startedWallMs + 24L * 3_600_000L
        assertEquals(fiftyMinMs - 60_000L, ResetTimerMath.remainingMs(state, nowElapsed, forwardWall, 5))
        assertFalse(ResetTimerMath.isFinished(state, nowElapsed, forwardWall, 5))

        // Wall clock jumped 24 hours backward
        val backwardWall = state.startedWallMs - 24L * 3_600_000L
        assertEquals(fiftyMinMs - 60_000L, ResetTimerMath.remainingMs(state, nowElapsed, backwardWall, 5))
    }

    @Test fun rebootFallbackUsesForwardWallClockProgress() {
        val state = activeState(startedBootCount = 5)
        val nowWall = state.startedWallMs + 180_000L
        assertEquals(180_000L, ResetTimerMath.elapsedMs(state, nowElapsedMs = 500L, nowWallMs = nowWall, currentBootCount = 6))
        assertEquals(tenMinMs - 180_000L, ResetTimerMath.remainingMs(state, nowElapsedMs = 500L, nowWallMs = nowWall, currentBootCount = 6))
        assertFalse(ResetTimerMath.isFinished(state, nowElapsedMs = 500L, nowWallMs = nowWall, currentBootCount = 6))
        assertEquals(0.3f, ResetTimerMath.progressFraction(state, nowElapsedMs = 500L, nowWallMs = nowWall, currentBootCount = 6), 0.0001f)
    }

    @Test fun rebootFallbackClampsBackwardWallClockJump() {
        val state = activeState(startedBootCount = 5)
        val backwardWall = state.startedWallMs - 3_600_000L
        assertEquals(0L, ResetTimerMath.elapsedMs(state, nowElapsedMs = 500L, nowWallMs = backwardWall, currentBootCount = 6))
        assertEquals(tenMinMs, ResetTimerMath.remainingMs(state, nowElapsedMs = 500L, nowWallMs = backwardWall, currentBootCount = 6))
        assertFalse(ResetTimerMath.isFinished(state, nowElapsedMs = 500L, nowWallMs = backwardWall, currentBootCount = 6))
        assertEquals(0f, ResetTimerMath.progressFraction(state, nowElapsedMs = 500L, nowWallMs = backwardWall, currentBootCount = 6), 0.0001f)
    }

    @Test fun rebootFallbackClampsHugeForwardWallClockJumpToFinished() {
        val state = activeState(startedBootCount = 5)
        val hugeForwardWall = state.startedWallMs + 48L * 3_600_000L
        assertEquals(tenMinMs, ResetTimerMath.elapsedMs(state, nowElapsedMs = 500L, nowWallMs = hugeForwardWall, currentBootCount = 6))
        assertEquals(0L, ResetTimerMath.remainingMs(state, nowElapsedMs = 500L, nowWallMs = hugeForwardWall, currentBootCount = 6))
        assertTrue(ResetTimerMath.isFinished(state, nowElapsedMs = 500L, nowWallMs = hugeForwardWall, currentBootCount = 6))
        assertEquals(1f, ResetTimerMath.progressFraction(state, nowElapsedMs = 500L, nowWallMs = hugeForwardWall, currentBootCount = 6), 0.0001f)
    }

    @Test fun inactiveStateIsSafeAndNotFinished() {
        val state = activeState(active = false)
        assertEquals(0L, ResetTimerMath.elapsedMs(state, 50_000L, state.startedWallMs + 50_000L, 5))
        assertEquals(0L, ResetTimerMath.remainingMs(state, 50_000L, state.startedWallMs + 50_000L, 5))
        assertFalse(ResetTimerMath.isFinished(state, 50_000L, state.startedWallMs + 50_000L, 5))
        assertEquals(0f, ResetTimerMath.progressFraction(state, 50_000L, state.startedWallMs + 50_000L, 5), 0.0001f)
    }

    @Test fun zeroAndNegativeDurationSafety() {
        val zeroState = activeState(durationMs = 0L)
        assertEquals(0L, ResetTimerMath.elapsedMs(zeroState, 20_000L, zeroState.startedWallMs + 10_000L, 5))
        assertEquals(0L, ResetTimerMath.remainingMs(zeroState, 20_000L, zeroState.startedWallMs + 10_000L, 5))
        assertTrue(ResetTimerMath.isFinished(zeroState, 20_000L, zeroState.startedWallMs + 10_000L, 5))
        assertEquals(0f, ResetTimerMath.progressFraction(zeroState, 20_000L, zeroState.startedWallMs + 10_000L, 5), 0.0001f)

        val negativeState = activeState(durationMs = -5_000L)
        assertEquals(0L, ResetTimerMath.elapsedMs(negativeState, 20_000L, negativeState.startedWallMs + 10_000L, 5))
        assertEquals(0L, ResetTimerMath.remainingMs(negativeState, 20_000L, negativeState.startedWallMs + 10_000L, 5))
        assertTrue(ResetTimerMath.isFinished(negativeState, 20_000L, negativeState.startedWallMs + 10_000L, 5))
        assertEquals(0f, ResetTimerMath.progressFraction(negativeState, 20_000L, negativeState.startedWallMs + 10_000L, 5), 0.0001f)
    }

    @Test fun breathingCueAtInhaleBoundaries() {
        assertEquals(BreathingCue(BreathingPhase.INHALE, 1, 4), ResetTimerMath.breathingCueAt(0L))
        assertEquals(BreathingCue(BreathingPhase.INHALE, 4, 4), ResetTimerMath.breathingCueAt(3_999L))
        assertEquals("Inhale", BreathingPhase.INHALE.label)
    }

    @Test fun breathingCueAtHoldExhaleHoldOutAndWrap() {
        assertEquals(BreathingCue(BreathingPhase.HOLD_IN, 1, 4), ResetTimerMath.breathingCueAt(4_000L))
        assertEquals(BreathingCue(BreathingPhase.EXHALE, 1, 4), ResetTimerMath.breathingCueAt(8_000L))
        assertEquals(BreathingCue(BreathingPhase.HOLD_OUT, 1, 4), ResetTimerMath.breathingCueAt(12_000L))
        assertEquals(BreathingCue(BreathingPhase.HOLD_OUT, 4, 4), ResetTimerMath.breathingCueAt(15_999L))
        assertEquals(BreathingCue(BreathingPhase.INHALE, 1, 4), ResetTimerMath.breathingCueAt(16_000L))
    }

    @Test fun breathingCueAtNegativeInputClampsToStart() {
        assertEquals(BreathingCue(BreathingPhase.INHALE, 1, 4), ResetTimerMath.breathingCueAt(-10_000L))
        assertEquals(BreathingCue(BreathingPhase.INHALE, 1, 4), ResetTimerMath.breathingCueAt(-1L))
    }

    @Test fun formatMmSsHandlesZeroPartialAndStandardDurations() {
        assertEquals("00:00", ResetTimerMath.formatMmSs(0L))
        assertEquals("00:01", ResetTimerMath.formatMmSs(1L))
        assertEquals("00:01", ResetTimerMath.formatMmSs(1_000L))
        assertEquals("00:02", ResetTimerMath.formatMmSs(1_001L))
        assertEquals("01:00", ResetTimerMath.formatMmSs(60_000L))
        assertEquals("10:00", ResetTimerMath.formatMmSs(600_000L))
        assertEquals("50:00", ResetTimerMath.formatMmSs(3_000_000L))
    }

    @Test fun formatMmSsClampsNegativeToZero() {
        assertEquals("00:00", ResetTimerMath.formatMmSs(-1L))
        assertEquals("00:00", ResetTimerMath.formatMmSs(-600_000L))
    }

    @Test fun elapsedAtExactStartUsesSameBootPathEvenIfWallClockJumped() {
        val state = activeState(
            durationMs = tenMinMs,
            startedElapsedMs = 5_000L,
            startedWallMs = 1_000_000L,
            startedBootCount = 2
        )
        assertEquals(0L, ResetTimerMath.elapsedMs(state, nowElapsedMs = 5_000L, nowWallMs = 1_050_000L, currentBootCount = 2))
    }

    @Test fun breathingCueAtClampsToOneSecondMinimumAndHonorsPhaseSecOne() {
        val clamped = ResetTimerMath.breathingCueAt(elapsedInSessionMs = 0L, phaseSec = 0)
        assertEquals(1, clamped.phaseDurationSec)
        assertEquals(BreathingPhase.INHALE, clamped.phase)

        val oneSecHold = ResetTimerMath.breathingCueAt(elapsedInSessionMs = 1_000L, phaseSec = 1)
        assertEquals(1, oneSecHold.phaseDurationSec)
        assertEquals(BreathingPhase.HOLD_IN, oneSecHold.phase)
    }
}
