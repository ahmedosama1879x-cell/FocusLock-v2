package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkRoomCalibrationMathTest {

    private val dayMs = 24L * 60L * 60L * 1_000L

    @Test
    fun hardClampsRejectAllOutOfRangeAndNonFiniteValues() {
        val tooLow = DarkRoomCalibrationMath.clampParameters(
            DarkRoomParameters(enterLux = -5.0f, exitLux = 0.0f, dwellSeconds = 2)
        )
        assertEquals(1.0f, tooLow.enterLux, 0.001f)
        assertEquals(4.0f, tooLow.exitLux, 0.001f) // enterLux + 3.0f minimum hysteresis
        assertEquals(15, tooLow.dwellSeconds)

        val tooHigh = DarkRoomCalibrationMath.clampParameters(
            DarkRoomParameters(enterLux = 25.0f, exitLux = 99.0f, dwellSeconds = 600)
        )
        assertEquals(4.0f, tooHigh.enterLux, 0.001f)
        assertEquals(12.0f, tooHigh.exitLux, 0.001f)
        assertEquals(45, tooHigh.dwellSeconds)

        val narrowGap = DarkRoomCalibrationMath.clampParameters(
            DarkRoomParameters(enterLux = 3.5f, exitLux = 4.0f, dwellSeconds = 20)
        )
        assertEquals(3.5f, narrowGap.enterLux, 0.001f)
        assertEquals(6.5f, narrowGap.exitLux, 0.001f) // strictly >= enterLux + 3.0f
        assertEquals(20, narrowGap.dwellSeconds)

        val nonFinite = DarkRoomCalibrationMath.clampParameters(
            DarkRoomParameters(enterLux = Float.NaN, exitLux = Float.POSITIVE_INFINITY, dwellSeconds = -10)
        )
        assertEquals(DarkRoomCalibrationMath.DEFAULT_ENTER_LUX, nonFinite.enterLux, 0.001f)
        assertEquals(DarkRoomCalibrationMath.DEFAULT_EXIT_LUX, nonFinite.exitLux, 0.001f)
        assertEquals(15, nonFinite.dwellSeconds)
    }

    @Test
    fun ringBufferIsStrictlyBoundedAt30Entries() {
        var state = DarkRoomCalibrationState()
        for (i in 1..45) {
            state = DarkRoomCalibrationMath.recordOutcome(
                state = state,
                event = DarkRoomOutcomeEvent(
                    timestampMs = i * 10_000L,
                    outcome = DarkRoomOutcomeType.ENFORCED,
                    luxAtTrigger = 1.0f,
                    dwellSecondsUsed = 20,
                    foregroundPackage = "com.youtube"
                )
            )
        }
        assertEquals(DarkRoomCalibrationMath.MAX_RING_BUFFER_SIZE, state.events.size)
        assertEquals(16 * 10_000L, state.events.first().timestampMs)
        assertEquals(45 * 10_000L, state.events.last().timestampMs)
        assertNull(state.pendingSuggestion)
    }

    @Test
    fun threeFalseAlarmsWithin7DaysGeneratesSuggestionWithoutAutoApplying() {
        var state = DarkRoomCalibrationState()
        val t0 = 10 * dayMs
        for (i in 0 until 3) {
            state = DarkRoomCalibrationMath.recordOutcome(
                state = state,
                event = DarkRoomOutcomeEvent(
                    timestampMs = t0 + i * dayMs,
                    outcome = DarkRoomOutcomeType.CANCELLED_FALSE_ALARM,
                    luxAtTrigger = 1.8f,
                    dwellSecondsUsed = 20,
                    foregroundPackage = "com.instagram.android"
                )
            )
        }
        // Never auto-applies silently
        assertEquals(DarkRoomCalibrationMath.DEFAULT_PARAMETERS, state.active)
        assertNull(state.previous)

        val suggestion = state.pendingSuggestion
        assertNotNull(suggestion)
        assertEquals(25, suggestion!!.proposed.dwellSeconds)
        assertEquals(1.5f, suggestion.proposed.enterLux, 0.001f)
        assertTrue(suggestion.proposed.exitLux >= suggestion.proposed.enterLux + 3.0f)
        assertTrue(suggestion.proposed.exitLux <= 12.0f)
        assertEquals(3, suggestion.recentFalseAlarmCount7d)
        assertTrue(DarkRoomCalibrationMath.shouldShowCalibrationBanner(state))
    }

    @Test
    fun falseAlarmRatioExceeding40PercentOver5PlusEventsTriggersSuggestionEvenOutside7dWindow() {
        val t0 = 100 * dayMs
        // 3 false alarms spaced 10 days apart (< 3 within any 7d window) + 2 enforced = 3/5 = 60% > 40%
        val events = listOf(
            DarkRoomOutcomeEvent(t0 - 30 * dayMs, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 0.5f, 20, "com.youtube"),
            DarkRoomOutcomeEvent(t0 - 20 * dayMs, DarkRoomOutcomeType.ENFORCED, 0.5f, 20, "com.youtube"),
            DarkRoomOutcomeEvent(t0 - 15 * dayMs, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 0.5f, 20, "com.youtube"),
            DarkRoomOutcomeEvent(t0 - 10 * dayMs, DarkRoomOutcomeType.ENFORCED, 0.5f, 20, "com.youtube"),
            DarkRoomOutcomeEvent(t0, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 0.5f, 20, "com.youtube")
        )
        val suggestion = DarkRoomCalibrationMath.evaluateSuggestion(
            active = DarkRoomCalibrationMath.DEFAULT_PARAMETERS,
            events = events,
            nowMs = t0
        )
        assertNotNull(suggestion)
        assertEquals(25, suggestion!!.proposed.dwellSeconds)
        assertTrue(suggestion.falseAlarmRatio > 0.40)

        // Exactly 40% (2/5) and < 3 in 7d must NOT trigger
        val at40 = events.drop(1) + DarkRoomOutcomeEvent(t0 + 1_000L, DarkRoomOutcomeType.CLEARED_BY_LIGHT, 8.0f, 20, "com.youtube")
        val noSuggestion = DarkRoomCalibrationMath.evaluateSuggestion(
            active = DarkRoomCalibrationMath.DEFAULT_PARAMETERS,
            events = at40,
            nowMs = t0 + 1_000L
        )
        assertNull(noSuggestion)
    }

    @Test
    fun applySuggestionRollbackAndResetToGalaxyA14DefaultsAreDeterministic() {
        var state = DarkRoomCalibrationState()
        val t0 = 20 * dayMs
        for (i in 0 until 3) {
            state = DarkRoomCalibrationMath.recordOutcome(
                state,
                DarkRoomOutcomeEvent(t0 + i * 60_000L, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 1.9f, 20, "com.reddit.frontpage")
            )
        }
        assertNotNull(state.pendingSuggestion)

        // Apply stores previous snapshot and clears pending suggestion
        val applied = DarkRoomCalibrationMath.applySuggestion(state)
        assertEquals(25, applied.active.dwellSeconds)
        assertEquals(1.5f, applied.active.enterLux, 0.001f)
        assertEquals(DarkRoomCalibrationMath.DEFAULT_PARAMETERS, applied.previous)
        assertNull(applied.pendingSuggestion)
        assertTrue(DarkRoomCalibrationMath.isCustomCalibrationActive(applied))
        assertTrue(DarkRoomCalibrationMath.shouldShowCalibrationBanner(applied))

        // Wire codec round-trip preserves active, previous, baseline, and events
        val encoded = DarkRoomCalibrationMath.encodeState(applied)
        val decoded = DarkRoomCalibrationMath.decodeState(encoded, nowMs = t0 + 180_000L)
        assertEquals(applied.active, decoded.active)
        assertEquals(applied.previous, decoded.previous)
        assertEquals(applied.events, decoded.events)
        assertNull(decoded.pendingSuggestion)

        // One-tap rollback restores exact previous snapshot
        val rolledBack = DarkRoomCalibrationMath.rollback(decoded)
        assertEquals(DarkRoomCalibrationMath.DEFAULT_PARAMETERS, rolledBack.active)
        assertNull(rolledBack.previous)
        assertFalse(DarkRoomCalibrationMath.isCustomCalibrationActive(rolledBack))
        assertFalse(DarkRoomCalibrationMath.shouldShowCalibrationBanner(rolledBack))

        // Reset to Galaxy A14 defaults from custom state restores 2.0 lx / 6.0 lx / 20s
        val reset = DarkRoomCalibrationMath.resetToDefaults(applied)
        assertEquals(2.0f, reset.active.enterLux, 0.001f)
        assertEquals(6.0f, reset.active.exitLux, 0.001f)
        assertEquals(20, reset.active.dwellSeconds)
        assertNull(reset.previous)
        assertNull(reset.pendingSuggestion)
    }

    @Test
    fun calibrationNeverAffectsImmutableGrayscaleLockOrAppSuspensionDurations() {
        var state = DarkRoomCalibrationState()
        val policyBefore = DarkRoomCalibrationMath.effectiveEnforcementPolicy(state)
        assertEquals(60L * 60L * 1_000L, policyBefore.grayscaleLockDurationMs)
        assertEquals(15L * 60L * 1_000L, policyBefore.distractionSuspendDurationMs)
        assertFalse(policyBefore.allowsSilentAutoApply)

        // Even after repeated false alarms hitting max clamps (45s / 1.0 lx), policy stays immutable
        var t = 50 * dayMs
        repeat(8) {
            repeat(3) {
                t += 60_000L
                state = DarkRoomCalibrationMath.recordOutcome(
                    state,
                    DarkRoomOutcomeEvent(t, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 2.0f, state.active.dwellSeconds, "com.youtube")
                )
            }
            if (state.pendingSuggestion != null) {
                state = DarkRoomCalibrationMath.applySuggestion(state)
            }
        }
        assertEquals(45, state.active.dwellSeconds)
        assertEquals(1.0f, state.active.enterLux, 0.001f)
        assertTrue(state.active.exitLux >= 4.0f && state.active.exitLux <= 12.0f)
        // Once at clamps, further false alarms produce null suggestion (cannot exceed safety clamps)
        repeat(3) {
            t += 60_000L
            state = DarkRoomCalibrationMath.recordOutcome(
                state,
                DarkRoomOutcomeEvent(t, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, 1.0f, 45, "com.youtube")
            )
        }
        assertNull(state.pendingSuggestion)

        val policyAfter = DarkRoomCalibrationMath.effectiveEnforcementPolicy(state)
        assertEquals(60L * 60L * 1_000L, policyAfter.grayscaleLockDurationMs)
        assertEquals(15L * 60L * 1_000L, policyAfter.distractionSuspendDurationMs)
        assertFalse(policyAfter.allowsSilentAutoApply)
    }
}
