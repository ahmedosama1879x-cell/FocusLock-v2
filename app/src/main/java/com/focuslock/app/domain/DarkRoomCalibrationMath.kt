package com.focuslock.app.domain

import kotlin.math.round

enum class DarkRoomOutcomeType {
    CANCELLED_FALSE_ALARM,
    ENFORCED,
    CLEARED_BY_LIGHT
}

data class DarkRoomOutcomeEvent(
    val timestampMs: Long,
    val outcome: DarkRoomOutcomeType,
    val luxAtTrigger: Float,
    val dwellSecondsUsed: Int,
    val foregroundPackage: String
)

/**
 * Bounded sensor/dwell parameters for Dark-Room Guard.
 * Intentionally excludes Greyscale lock duration (immutable 1h) and distraction suspension
 * duration (immutable 15m) so self-calibration can never shorten or disable enforcement.
 */
data class DarkRoomParameters(
    val enterLux: Float = DarkRoomCalibrationMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomCalibrationMath.DEFAULT_EXIT_LUX,
    val dwellSeconds: Int = DarkRoomCalibrationMath.DEFAULT_DWELL_SECONDS
)

data class DarkRoomCalibrationSuggestion(
    val proposed: DarkRoomParameters,
    val reason: String,
    val recentFalseAlarmCount7d: Int,
    val recentEventCount: Int,
    val falseAlarmRatio: Double
)

data class DarkRoomCalibrationState(
    val active: DarkRoomParameters = DarkRoomCalibrationMath.DEFAULT_PARAMETERS,
    val previous: DarkRoomParameters? = null,
    val events: List<DarkRoomOutcomeEvent> = emptyList(),
    val pendingSuggestion: DarkRoomCalibrationSuggestion? = null,
    val baselineEventTimestampMs: Long = 0L
)

/**
 * Immutable enforcement policy invariants unaffected by calibration.
 */
data class DarkRoomImmutableEnforcementPolicy(
    val grayscaleLockDurationMs: Long = DarkRoomCalibrationMath.IMMUTABLE_GRAYSCALE_LOCK_MS,
    val distractionSuspendDurationMs: Long = DarkRoomCalibrationMath.IMMUTABLE_SUSPEND_DURATION_MS,
    val allowsSilentAutoApply: Boolean = false
)

/**
 * Pure-JVM bounded on-device self-calibration engine for Dark-Room Guard (zero `android.*`
 * imports).
 *
 * Safety invariants:
 * - Ring buffer bounded strictly to [MAX_RING_BUFFER_SIZE] = 30 entries.
 * - Hard-coded immutable clamps: `dwellSeconds in [15, 45]`, `enterLux in [1.0f, 4.0f]`,
 *   `exitLux in [enterLux + 3.0f, 12.0f]`.
 * - Never auto-applies silently; requires explicit user acceptance via [applySuggestion].
 * - Stores previous parameter snapshot for one-tap deterministic [rollback] plus
 *   [resetToDefaults] (`2.0 lx / 6.0 lx / 20s`).
 * - Can never shorten or disable the 1-hour Greyscale lock or 15-minute distraction suspension.
 */
object DarkRoomCalibrationMath {

    const val MAX_RING_BUFFER_SIZE: Int = 30
    const val FALSE_ALARM_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1_000L
    const val MIN_FALSE_ALARMS_7D: Int = 3
    const val MIN_EVENTS_FOR_RATIO: Int = 5
    const val FALSE_ALARM_RATIO_THRESHOLD: Double = 0.40

    const val DEFAULT_ENTER_LUX: Float = 2.0f
    const val DEFAULT_EXIT_LUX: Float = 6.0f
    const val DEFAULT_DWELL_SECONDS: Int = 20

    const val MIN_DWELL_SECONDS: Int = 15
    const val MAX_DWELL_SECONDS: Int = 45
    const val DWELL_STEP_SECONDS: Int = 5

    const val MIN_ENTER_LUX: Float = 1.0f
    const val MAX_ENTER_LUX: Float = 4.0f
    const val MIN_HYSTERESIS_GAP_LUX: Float = 3.0f
    const val MAX_EXIT_LUX: Float = 12.0f
    const val ENTER_LUX_TIGHTEN_STEP: Float = 0.5f

    const val IMMUTABLE_GRAYSCALE_LOCK_MS: Long = 60L * 60L * 1_000L
    const val IMMUTABLE_SUSPEND_DURATION_MS: Long = 15L * 60L * 1_000L

    val DEFAULT_PARAMETERS: DarkRoomParameters = DarkRoomParameters(
        enterLux = DEFAULT_ENTER_LUX,
        exitLux = DEFAULT_EXIT_LUX,
        dwellSeconds = DEFAULT_DWELL_SECONDS
    )

    val IMMUTABLE_ENFORCEMENT_POLICY: DarkRoomImmutableEnforcementPolicy =
        DarkRoomImmutableEnforcementPolicy()

    private const val WIRE_PREFIX = "DRCAL1"
    private const val SEP = "|"

    /** Clamps any candidate parameters strictly inside immutable hardware safety bounds. */
    fun clampParameters(raw: DarkRoomParameters): DarkRoomParameters {
        val dwell = raw.dwellSeconds.coerceIn(MIN_DWELL_SECONDS, MAX_DWELL_SECONDS)
        val finiteEnter = if (raw.enterLux.isFinite()) raw.enterLux else DEFAULT_ENTER_LUX
        val enter = roundTenth(finiteEnter.coerceIn(MIN_ENTER_LUX, MAX_ENTER_LUX))
            .coerceIn(MIN_ENTER_LUX, MAX_ENTER_LUX)
        val exitMin = roundTenth(enter + MIN_HYSTERESIS_GAP_LUX)
        val finiteExit = if (raw.exitLux.isFinite()) raw.exitLux else DEFAULT_EXIT_LUX
        val exit = roundTenth(finiteExit.coerceIn(exitMin, MAX_EXIT_LUX))
            .coerceIn(exitMin, MAX_EXIT_LUX)
        return DarkRoomParameters(enterLux = enter, exitLux = exit, dwellSeconds = dwell)
    }

    /**
     * Appends [event] into the bounded 30-entry ring buffer and recomputes [DarkRoomCalibrationState.pendingSuggestion]
     * without ever mutating [DarkRoomCalibrationState.active].
     */
    fun recordOutcome(
        state: DarkRoomCalibrationState,
        event: DarkRoomOutcomeEvent,
        nowMs: Long = event.timestampMs
    ): DarkRoomCalibrationState {
        val safeActive = clampParameters(state.active)
        val safePrevious = state.previous?.let { clampParameters(it) }
        val sanitizedEvent = event.copy(
            timestampMs = event.timestampMs.coerceAtLeast(0L),
            luxAtTrigger = if (event.luxAtTrigger.isFinite() && event.luxAtTrigger >= 0f) event.luxAtTrigger else 0f,
            dwellSecondsUsed = event.dwellSecondsUsed.coerceIn(MIN_DWELL_SECONDS, MAX_DWELL_SECONDS),
            foregroundPackage = sanitizeToken(event.foregroundPackage)
        )
        val updatedEvents = (state.events + sanitizedEvent).takeLast(MAX_RING_BUFFER_SIZE)
        val effectiveNow = maxOf(nowMs, sanitizedEvent.timestampMs)
        val suggestion = evaluateSuggestion(
            active = safeActive,
            events = updatedEvents,
            nowMs = effectiveNow,
            sinceTimestampMs = state.baselineEventTimestampMs
        )
        return state.copy(
            active = safeActive,
            previous = safePrevious,
            events = updatedEvents,
            pendingSuggestion = suggestion
        )
    }

    /**
     * Evaluates whether recorded outcomes warrant a bounded parameter tightening suggestion.
     * Triggers when either:
     * - `>= 3` [DarkRoomOutcomeType.CANCELLED_FALSE_ALARM] events occurred in the last 7 days, OR
     * - `>= 5` events are recorded and false-alarm ratio strictly exceeds `40%`.
     */
    fun evaluateSuggestion(
        active: DarkRoomParameters,
        events: List<DarkRoomOutcomeEvent>,
        nowMs: Long,
        sinceTimestampMs: Long = 0L
    ): DarkRoomCalibrationSuggestion? {
        val current = clampParameters(active)
        val scoped = if (sinceTimestampMs > 0L) {
            events.filter { it.timestampMs > sinceTimestampMs }
        } else {
            events
        }
        if (scoped.isEmpty()) return null

        val windowStart = (nowMs - FALSE_ALARM_WINDOW_MS).coerceAtLeast(0L)
        val falseAlarms7d = scoped.filter {
            it.outcome == DarkRoomOutcomeType.CANCELLED_FALSE_ALARM &&
                it.timestampMs in windowStart..nowMs
        }
        val totalFalseAlarms = scoped.count { it.outcome == DarkRoomOutcomeType.CANCELLED_FALSE_ALARM }
        val ratio = totalFalseAlarms.toDouble() / scoped.size.toDouble()

        val triggeredBy7dCount = falseAlarms7d.size >= MIN_FALSE_ALARMS_7D
        val triggeredByRatio = scoped.size >= MIN_EVENTS_FOR_RATIO && ratio > FALSE_ALARM_RATIO_THRESHOLD
        if (!triggeredBy7dCount && !triggeredByRatio) return null

        val nextDwell = (current.dwellSeconds + DWELL_STEP_SECONDS).coerceIn(MIN_DWELL_SECONDS, MAX_DWELL_SECONDS)
        val recentCancelLuxes = (if (falseAlarms7d.isNotEmpty()) falseAlarms7d else scoped.filter { it.outcome == DarkRoomOutcomeType.CANCELLED_FALSE_ALARM })
            .map { it.luxAtTrigger }
        val avgCancelLux = if (recentCancelLuxes.isNotEmpty()) recentCancelLuxes.average().toFloat() else 0f
        val shouldTightenEnterLux = current.enterLux > MIN_ENTER_LUX &&
            (avgCancelLux >= (current.enterLux - 0.5f) || nextDwell == current.dwellSeconds)
        val nextEnter = if (shouldTightenEnterLux) {
            (current.enterLux - ENTER_LUX_TIGHTEN_STEP).coerceIn(MIN_ENTER_LUX, MAX_ENTER_LUX)
        } else {
            current.enterLux
        }
        val proposed = clampParameters(
            DarkRoomParameters(
                enterLux = nextEnter,
                exitLux = current.exitLux,
                dwellSeconds = nextDwell
            )
        )
        if (proposed == current) return null

        val reason = if (triggeredBy7dCount) {
            "${falseAlarms7d.size} false alarms in 7d"
        } else {
            "${round(ratio * 100.0).toInt()}% false alarms (${totalFalseAlarms}/${scoped.size})"
        }
        return DarkRoomCalibrationSuggestion(
            proposed = proposed,
            reason = reason,
            recentFalseAlarmCount7d = falseAlarms7d.size,
            recentEventCount = scoped.size,
            falseAlarmRatio = ratio
        )
    }

    /** Explicitly applies [DarkRoomCalibrationState.pendingSuggestion], saving [DarkRoomCalibrationState.previous] for rollback. */
    fun applySuggestion(state: DarkRoomCalibrationState): DarkRoomCalibrationState {
        val pending = state.pendingSuggestion ?: return state
        val currentSafe = clampParameters(state.active)
        val nextSafe = clampParameters(pending.proposed)
        val newBaseline = maxOf(
            state.baselineEventTimestampMs,
            state.events.maxOfOrNull { it.timestampMs } ?: 0L
        )
        return state.copy(
            active = nextSafe,
            previous = currentSafe,
            pendingSuggestion = null,
            baselineEventTimestampMs = newBaseline
        )
    }

    /** One-tap deterministic rollback to the saved previous parameter snapshot. */
    fun rollback(state: DarkRoomCalibrationState): DarkRoomCalibrationState {
        val prev = state.previous ?: return state
        val newBaseline = maxOf(
            state.baselineEventTimestampMs,
            state.events.maxOfOrNull { it.timestampMs } ?: 0L
        )
        return state.copy(
            active = clampParameters(prev),
            previous = null,
            pendingSuggestion = null,
            baselineEventTimestampMs = newBaseline
        )
    }

    /** Resets strictly back to Galaxy A14 hardware-calibrated defaults (`2.0 lx / 6.0 lx / 20s`). */
    fun resetToDefaults(state: DarkRoomCalibrationState): DarkRoomCalibrationState {
        val newBaseline = maxOf(
            state.baselineEventTimestampMs,
            state.events.maxOfOrNull { it.timestampMs } ?: 0L
        )
        return state.copy(
            active = DEFAULT_PARAMETERS,
            previous = null,
            pendingSuggestion = null,
            baselineEventTimestampMs = newBaseline
        )
    }

    fun isCustomCalibrationActive(state: DarkRoomCalibrationState): Boolean =
        clampParameters(state.active) != DEFAULT_PARAMETERS

    fun shouldShowCalibrationBanner(state: DarkRoomCalibrationState): Boolean =
        state.pendingSuggestion != null || isCustomCalibrationActive(state)

    @Suppress("UNUSED_PARAMETER")
    fun effectiveEnforcementPolicy(state: DarkRoomCalibrationState): DarkRoomImmutableEnforcementPolicy =
        IMMUTABLE_ENFORCEMENT_POLICY

    fun encodeState(state: DarkRoomCalibrationState): String {
        val active = clampParameters(state.active)
        val prev = state.previous?.let { clampParameters(it) }
        val sb = StringBuilder(256)
        sb.append(WIRE_PREFIX).append(SEP)
            .append(active.enterLux).append(SEP)
            .append(active.exitLux).append(SEP)
            .append(active.dwellSeconds).append(SEP)
            .append(prev?.enterLux ?: "").append(SEP)
            .append(prev?.exitLux ?: "").append(SEP)
            .append(prev?.dwellSeconds ?: "").append(SEP)
            .append(state.baselineEventTimestampMs)
        for (ev in state.events.takeLast(MAX_RING_BUFFER_SIZE)) {
            sb.append('\n')
                .append(ev.timestampMs).append(SEP)
                .append(ev.outcome.name).append(SEP)
                .append(ev.luxAtTrigger).append(SEP)
                .append(ev.dwellSecondsUsed).append(SEP)
                .append(sanitizeToken(ev.foregroundPackage))
        }
        return sb.toString()
    }

    fun decodeState(raw: String?, nowMs: Long = Long.MAX_VALUE): DarkRoomCalibrationState {
        if (raw.isNullOrBlank()) return DarkRoomCalibrationState()
        val lines = raw.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return DarkRoomCalibrationState()
        val header = lines[0].split(SEP)
        if (header.size < 8 || header[0] != WIRE_PREFIX) return DarkRoomCalibrationState()

        val active = clampParameters(
            DarkRoomParameters(
                enterLux = header[1].toFloatOrNull() ?: DEFAULT_ENTER_LUX,
                exitLux = header[2].toFloatOrNull() ?: DEFAULT_EXIT_LUX,
                dwellSeconds = header[3].toIntOrNull() ?: DEFAULT_DWELL_SECONDS
            )
        )
        val prevEnter = header[4].toFloatOrNull()
        val prevExit = header[5].toFloatOrNull()
        val prevDwell = header[6].toIntOrNull()
        val previous = if (prevEnter != null && prevExit != null && prevDwell != null) {
            clampParameters(DarkRoomParameters(prevEnter, prevExit, prevDwell))
        } else {
            null
        }
        val baselineTs = header[7].toLongOrNull()?.coerceAtLeast(0L) ?: 0L

        val events = ArrayList<DarkRoomOutcomeEvent>(MAX_RING_BUFFER_SIZE)
        for (idx in 1 until lines.size) {
            val parts = lines[idx].split(SEP)
            if (parts.size < 5) continue
            val ts = parts[0].toLongOrNull() ?: continue
            val outcome = runCatching { DarkRoomOutcomeType.valueOf(parts[1]) }.getOrNull() ?: continue
            val lux = parts[2].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: 0f
            val dwell = parts[3].toIntOrNull()?.coerceIn(MIN_DWELL_SECONDS, MAX_DWELL_SECONDS) ?: DEFAULT_DWELL_SECONDS
            events.add(DarkRoomOutcomeEvent(ts.coerceAtLeast(0L), outcome, lux, dwell, sanitizeToken(parts[4])))
        }
        val boundedEvents = events.takeLast(MAX_RING_BUFFER_SIZE)
        val evalNow = if (nowMs == Long.MAX_VALUE) {
            boundedEvents.maxOfOrNull { it.timestampMs } ?: 0L
        } else {
            nowMs
        }
        val pending = evaluateSuggestion(active, boundedEvents, evalNow, baselineTs)
        return DarkRoomCalibrationState(
            active = active,
            previous = previous,
            events = boundedEvents,
            pendingSuggestion = pending,
            baselineEventTimestampMs = baselineTs
        )
    }

    private fun roundTenth(value: Float): Float = round(value * 10f) / 10f

    private fun sanitizeToken(raw: String): String =
        raw.trim().replace("|", "_").replace("\n", "").replace("\r", "")
}
