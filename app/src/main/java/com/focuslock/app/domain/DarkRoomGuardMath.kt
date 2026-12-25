package com.focuslock.app.domain

import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Pure JVM configuration for the Dark-Room Guard state machine.
 *
 * Defaults are initial placeholder thresholds tuned for Samsung Galaxy A14
 * (SM-A145F/DS, STK33512 light sensor + LIS2DLC12 accelerometer) and should be
 * calibrated on-device before enabling automated enforcement.
 */
data class DarkRoomConfig(
    val enterLuxThreshold: Float = 14f,
    val exitHysteresisLux: Float = 8f,
    val minHandheldTiltDeg: Float = 12f,
    val maxMotionVarianceMs2: Float = 2.5f,
    val enterDebounceMs: Long = 8_000L,
    val exitDebounceMs: Long = 5_000L,
    val lockDurationMs: Long = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.defaultDurationMs,
    val targetPackages: Set<String> = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.packages,
    val cooldownAfterTriggerMs: Long = 5L * 60L * 1_000L
) {
    val exitLuxThreshold: Float
        get() = enterLuxThreshold + exitHysteresisLux
}

/**
 * Immutable snapshot of sensor and context inputs for a single evaluation tick.
 */
data class SensorSample(
    val elapsedRealtimeMs: Long,
    val lux: Float,
    val ax: Float,
    val ay: Float,
    val az: Float,
    val accelStdDevMs2: Float,
    val screenInteractive: Boolean,
    val foregroundPackage: String?,
    val isGuardEnabled: Boolean,
    val isInAllowedStudyWindow: Boolean = false
)

enum class DarkRoomState {
    DISABLED,
    SCREEN_OFF,
    BRIGHT,
    FLAT_OR_MOVING,
    ARMED_COUNTDOWN,
    TRIGGER_LOCK,
    COOLDOWN
}

/**
 * Pure state carried between consecutive [DarkRoomGuardEvaluator.step] calls.
 */
data class DarkRoomInternalState(
    val lastSampleMs: Long = -1L,
    val isDarkLatched: Boolean = false,
    val darkConditionStartedMs: Long? = null,
    val brightSinceElapsedMs: Long? = null,
    val cooldownUntilElapsedMs: Long = 0L,
    val lastState: DarkRoomState = DarkRoomState.DISABLED,
    val lastCountdownRemainingMs: Long = 0L
)

/**
 * Result of a single [DarkRoomGuardEvaluator.step] transition.
 */
data class DarkRoomDecision(
    val state: DarkRoomState,
    val countdownRemainingMs: Long,
    val shouldTriggerQuickBlock: Boolean,
    val updatedSession: QuickBlockSession?,
    val tiltDegFromFlatFaceUp: Float,
    val nextInternalState: DarkRoomInternalState
)

/**
 * Computes the tilt angle in degrees relative to flat face-up `(0, 0, +g)`.
 *
 * - `0°` = flat face-up `(0, 0, +g)`
 * - `90°` = vertical or side-lying `(±g, 0, 0)` or `(0, ±g, 0)`
 * - `180°` = flat face-down `(0, 0, -g)`
 *
 * Returns `0f` for non-finite inputs or near-zero magnitude vectors (`norm < 1e-4f`).
 */
fun computeTiltDegFromFlatFaceUp(ax: Float, ay: Float, az: Float): Float {
    if (!ax.isFinite() || !ay.isFinite() || !az.isFinite()) return 0f
    val norm = sqrt((ax.toDouble() * ax.toDouble()) + (ay.toDouble() * ay.toDouble()) + (az.toDouble() * az.toDouble()))
    if (!norm.isFinite() || norm < 1e-4) return 0f
    val cosTheta = (az.toDouble() / norm).coerceIn(-1.0, 1.0)
    return Math.toDegrees(acos(cosTheta)).toFloat()
}

/**
 * Pure JVM state machine for Dark-Room Guard (zero Android SDK dependencies).
 */
object DarkRoomGuardEvaluator {

    fun step(
        prevState: DarkRoomInternalState,
        sample: SensorSample,
        existingSession: QuickBlockSession? = null,
        config: DarkRoomConfig = DarkRoomConfig()
    ): DarkRoomDecision {
        val tiltDeg = computeTiltDegFromFlatFaceUp(sample.ax, sample.ay, sample.az)

        // Monotonic clock protection: ignore negative or regressive timestamps without mutating state.
        if (sample.elapsedRealtimeMs < 0L ||
            (prevState.lastSampleMs >= 0L && sample.elapsedRealtimeMs < prevState.lastSampleMs)
        ) {
            return DarkRoomDecision(
                state = prevState.lastState,
                countdownRemainingMs = prevState.lastCountdownRemainingMs,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = prevState
            )
        }

        val nowMs = sample.elapsedRealtimeMs

        if (!sample.isGuardEnabled || sample.isInAllowedStudyWindow) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = false,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = null,
                lastState = DarkRoomState.DISABLED,
                lastCountdownRemainingMs = 0L
            )
            return DarkRoomDecision(
                state = DarkRoomState.DISABLED,
                countdownRemainingMs = 0L,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        if (!sample.screenInteractive) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = false,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = null,
                lastState = DarkRoomState.SCREEN_OFF,
                lastCountdownRemainingMs = 0L
            )
            return DarkRoomDecision(
                state = DarkRoomState.SCREEN_OFF,
                countdownRemainingMs = 0L,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        val exitLuxThreshold = config.exitLuxThreshold
        val isDarkNow = if (!sample.lux.isFinite()) {
            false
        } else if (prevState.isDarkLatched) {
            sample.lux < exitLuxThreshold
        } else {
            sample.lux < config.enterLuxThreshold
        }

        if (nowMs < prevState.cooldownUntilElapsedMs) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = isDarkNow,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = if (isDarkNow) null else (prevState.brightSinceElapsedMs ?: nowMs),
                lastState = DarkRoomState.COOLDOWN,
                lastCountdownRemainingMs = 0L
            )
            return DarkRoomDecision(
                state = DarkRoomState.COOLDOWN,
                countdownRemainingMs = 0L,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        if (!isDarkNow) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = false,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = prevState.brightSinceElapsedMs ?: nowMs,
                lastState = DarkRoomState.BRIGHT,
                lastCountdownRemainingMs = 0L
            )
            return DarkRoomDecision(
                state = DarkRoomState.BRIGHT,
                countdownRemainingMs = 0L,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        val isHandheld = tiltDeg >= config.minHandheldTiltDeg
        val isStill = sample.accelStdDevMs2.isFinite() &&
            sample.accelStdDevMs2 >= 0f &&
            sample.accelStdDevMs2 <= config.maxMotionVarianceMs2

        if (!isHandheld || !isStill) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = true,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = null,
                lastState = DarkRoomState.FLAT_OR_MOVING,
                lastCountdownRemainingMs = 0L
            )
            return DarkRoomDecision(
                state = DarkRoomState.FLAT_OR_MOVING,
                countdownRemainingMs = 0L,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        val requiredDebounceMs = config.enterDebounceMs.coerceAtLeast(0L)
        val isTargetForeground = sample.foregroundPackage == null ||
            sample.foregroundPackage in config.targetPackages

        if (!isTargetForeground) {
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = true,
                darkConditionStartedMs = null,
                brightSinceElapsedMs = null,
                lastState = DarkRoomState.ARMED_COUNTDOWN,
                lastCountdownRemainingMs = requiredDebounceMs
            )
            return DarkRoomDecision(
                state = DarkRoomState.ARMED_COUNTDOWN,
                countdownRemainingMs = requiredDebounceMs,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        val startedAt = prevState.darkConditionStartedMs ?: nowMs
        val elapsedDarkMs = (nowMs - startedAt).coerceAtLeast(0L)

        if (elapsedDarkMs < requiredDebounceMs) {
            val remainingMs = requiredDebounceMs - elapsedDarkMs
            val next = prevState.copy(
                lastSampleMs = nowMs,
                isDarkLatched = true,
                darkConditionStartedMs = startedAt,
                brightSinceElapsedMs = null,
                lastState = DarkRoomState.ARMED_COUNTDOWN,
                lastCountdownRemainingMs = remainingMs
            )
            return DarkRoomDecision(
                state = DarkRoomState.ARMED_COUNTDOWN,
                countdownRemainingMs = remainingMs,
                shouldTriggerQuickBlock = false,
                updatedSession = null,
                tiltDegFromFlatFaceUp = tiltDeg,
                nextInternalState = next
            )
        }

        val targetPackages = config.targetPackages.ifEmpty {
            QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.packages
        }
        val updatedSession = QuickBlockEngine.startOrExtend(
            existing = existingSession,
            profileId = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.id,
            packages = targetPackages,
            nowElapsedMs = nowMs,
            requestedDurationMs = config.lockDurationMs,
            source = QuickBlockSource.DARK_ROOM_GUARD
        )
        val cooldownDuration = config.cooldownAfterTriggerMs.coerceAtLeast(0L)
        val cooldownUntil = safeAdd(nowMs, cooldownDuration)
        val next = prevState.copy(
            lastSampleMs = nowMs,
            isDarkLatched = true,
            darkConditionStartedMs = null,
            brightSinceElapsedMs = null,
            cooldownUntilElapsedMs = cooldownUntil,
            lastState = DarkRoomState.TRIGGER_LOCK,
            lastCountdownRemainingMs = 0L
        )
        return DarkRoomDecision(
            state = DarkRoomState.TRIGGER_LOCK,
            countdownRemainingMs = 0L,
            shouldTriggerQuickBlock = true,
            updatedSession = updatedSession,
            tiltDegFromFlatFaceUp = tiltDeg,
            nextInternalState = next
        )
    }

    private fun safeAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
