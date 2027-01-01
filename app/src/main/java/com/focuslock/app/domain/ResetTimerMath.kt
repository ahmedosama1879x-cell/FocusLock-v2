package com.focuslock.app.domain

enum class ResetTimerPreset(val durationMs: Long, val label: String) {
    URGE_RESET_10M(10L * 60_000L, "10m Reset"),
    FOCUS_50M(50L * 60_000L, "50m Focus"),
    BREAK_10M(10L * 60_000L, "10m Break")
}

enum class BreathingPhase(val label: String) {
    INHALE("Inhale"),
    HOLD_IN("Hold"),
    EXHALE("Exhale"),
    HOLD_OUT("Hold")
}

data class BreathingCue(
    val phase: BreathingPhase,
    val secondInPhase: Int,
    val phaseDurationSec: Int
)

data class ResetTimerState(
    val preset: ResetTimerPreset,
    val durationMs: Long,
    val startedElapsedMs: Long,
    val startedWallMs: Long,
    val startedBootCount: Int,
    val active: Boolean
)

enum class CoreTimerToggleDecision {
    ALLOW,
    REJECT_CORE_TIMER_LOCKED
}

/** Pure JVM reset timer and 4-4-4-4 box-breathing math (no android.* dependencies). */
object ResetTimerMath {

    fun elapsedMs(
        state: ResetTimerState,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int
    ): Long {
        if (!state.active || state.durationMs <= 0L) return 0L
        val sameBoot = currentBootCount == state.startedBootCount &&
            state.startedBootCount >= 0 &&
            nowElapsedMs >= state.startedElapsedMs
        if (sameBoot) {
            return nowElapsedMs - state.startedElapsedMs
        }
        return (nowWallMs - state.startedWallMs).coerceIn(0L, state.durationMs)
    }

    fun remainingMs(
        state: ResetTimerState,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int
    ): Long {
        if (!state.active || state.durationMs <= 0L) return 0L
        val elapsed = elapsedMs(state, nowElapsedMs, nowWallMs, currentBootCount)
        if (elapsed >= state.durationMs) return 0L
        return (state.durationMs - elapsed).coerceIn(0L, state.durationMs)
    }

    fun isFinished(
        state: ResetTimerState,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int
    ): Boolean {
        if (!state.active) return false
        return remainingMs(state, nowElapsedMs, nowWallMs, currentBootCount) == 0L
    }

    fun isCoreTimerArmed(
        state: ResetTimerState?,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int
    ): Boolean = state != null &&
        state.active &&
        remainingMs(state, nowElapsedMs, nowWallMs, currentBootCount) > 0L

    /**
     * Enforces upward-only Core-Timer lock gating for toggles (History Accountability, Zen, Grayscale):
     * - Emergency recovery teardown always allows turn-off.
     * - When Core Timer is disarmed, turning ON or OFF is freely allowed.
     * - When Core Timer is armed, turning ON is allowed (tighten), while turning OFF an already-ON
     *   toggle is rejected until the Core Timer expires.
     */
    fun evaluateCoreTimerLockedToggle(
        currentlyEnabled: Boolean,
        requestedEnabled: Boolean,
        coreTimerArmed: Boolean,
        forceEmergencyClear: Boolean = false
    ): CoreTimerToggleDecision {
        if (forceEmergencyClear) return CoreTimerToggleDecision.ALLOW
        if (!coreTimerArmed) return CoreTimerToggleDecision.ALLOW
        if (currentlyEnabled && !requestedEnabled) {
            return CoreTimerToggleDecision.REJECT_CORE_TIMER_LOCKED
        }
        return CoreTimerToggleDecision.ALLOW
    }

    fun progressFraction(
        state: ResetTimerState,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int
    ): Float {
        if (!state.active || state.durationMs <= 0L) return 0f
        val elapsed = elapsedMs(state, nowElapsedMs, nowWallMs, currentBootCount)
        return (elapsed.toDouble() / state.durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun breathingCueAt(elapsedInSessionMs: Long, phaseSec: Int = 4): BreathingCue {
        val safePhaseSec = phaseSec.coerceAtLeast(1)
        val elapsedSec = elapsedInSessionMs.coerceAtLeast(0L) / 1_000L
        val cycleSec = 4L * safePhaseSec.toLong()
        val inCycleSec = (elapsedSec % cycleSec).toInt()
        val phase = when (inCycleSec / safePhaseSec) {
            0 -> BreathingPhase.INHALE
            1 -> BreathingPhase.HOLD_IN
            2 -> BreathingPhase.EXHALE
            else -> BreathingPhase.HOLD_OUT
        }
        val secondInPhase = (inCycleSec % safePhaseSec) + 1
        return BreathingCue(
            phase = phase,
            secondInPhase = secondInPhase,
            phaseDurationSec = safePhaseSec
        )
    }

    fun formatMmSs(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = (ms / 1_000L) + if (ms % 1_000L > 0L) 1L else 0L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val minStr = minutes.toString().padStart(2, '0')
        val secStr = seconds.toString().padStart(2, '0')
        return "$minStr:$secStr"
    }
}
