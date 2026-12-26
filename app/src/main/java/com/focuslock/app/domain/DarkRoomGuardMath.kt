package com.focuslock.app.domain

import kotlin.math.acos
import kotlin.math.sqrt

/** Hardware-verified Galaxy A14 (`STK33512`) calibrated light-only Dark-Room Guard config. */
data class DarkRoomLuxConfig(
    val enterLux: Float = DarkRoomGuardMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomGuardMath.DEFAULT_EXIT_LUX,
    val dwellMs: Long = DarkRoomGuardMath.DEFAULT_DWELL_MS
)

enum class DarkRoomLuxPhase { DISARMED, SCREEN_OFF, AWAITING_SENSOR, BRIGHT, DWELLING, DARK_TRIGGERED }

data class DarkRoomLuxState(
    val lastTickMs: Long = -1L,
    val lastSeenLux: Float? = null,
    val isDarkLatched: Boolean = false,
    val darkSinceElapsedMs: Long? = null,
    val phase: DarkRoomLuxPhase = DarkRoomLuxPhase.DISARMED
)

data class DarkRoomLuxDecision(
    val phase: DarkRoomLuxPhase,
    val effectiveLux: Float?,
    val dwellRemainingMs: Long,
    val shouldEnforceGuard: Boolean,
    val enteredGuardNow: Boolean,
    val nextState: DarkRoomLuxState
)

/**
 * Pure-JVM calibrated Galaxy A14 (`STK33512`) Dark-Room Guard evaluator (zero `android.*` imports).
 * `DEFAULT_ENTER_LUX = 2.0f`, `DEFAULT_EXIT_LUX = 6.0f`, with last-seen lux hold across dwell ticks.
 */
object DarkRoomGuardMath {

    const val DEFAULT_ENTER_LUX: Float = 2.0f
    const val DEFAULT_EXIT_LUX: Float = 6.0f
    const val DEFAULT_DWELL_MS: Long = 8_000L

    fun evaluateTick(
        prev: DarkRoomLuxState,
        nowElapsedMs: Long,
        freshLux: Float?,
        screenOn: Boolean,
        isArmed: Boolean,
        config: DarkRoomLuxConfig = DarkRoomLuxConfig()
    ): DarkRoomLuxDecision {
        if (nowElapsedMs < 0L || (prev.lastTickMs >= 0L && nowElapsedMs < prev.lastTickMs)) {
            return DarkRoomLuxDecision(prev.phase, prev.lastSeenLux, 0L, prev.phase == DarkRoomLuxPhase.DARK_TRIGGERED, false, prev)
        }
        if (!isArmed) {
            return DarkRoomLuxDecision(DarkRoomLuxPhase.DISARMED, null, 0L, false, false, DarkRoomLuxState(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.DISARMED))
        }
        if (!screenOn) {
            return DarkRoomLuxDecision(DarkRoomLuxPhase.SCREEN_OFF, null, 0L, false, false, DarkRoomLuxState(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.SCREEN_OFF))
        }
        val effectiveLux = if (freshLux != null && freshLux.isFinite() && freshLux >= 0f) freshLux else prev.lastSeenLux
        if (effectiveLux == null) {
            val next = prev.copy(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.AWAITING_SENSOR)
            return DarkRoomLuxDecision(DarkRoomLuxPhase.AWAITING_SENSOR, null, 0L, false, false, next)
        }
        val enterLux = config.enterLux.coerceAtLeast(0f)
        val exitLux = config.exitLux.coerceAtLeast(enterLux)
        val isDarkNow = if (prev.isDarkLatched) effectiveLux < exitLux else effectiveLux <= enterLux
        if (!isDarkNow) {
            val next = DarkRoomLuxState(nowElapsedMs, effectiveLux, false, null, DarkRoomLuxPhase.BRIGHT)
            return DarkRoomLuxDecision(DarkRoomLuxPhase.BRIGHT, effectiveLux, 0L, false, false, next)
        }
        val startedAt = prev.darkSinceElapsedMs ?: nowElapsedMs
        val requiredDwellMs = config.dwellMs.coerceAtLeast(0L)
        val elapsedDarkMs = (nowElapsedMs - startedAt).coerceAtLeast(0L)
        if (elapsedDarkMs < requiredDwellMs) {
            val rem = requiredDwellMs - elapsedDarkMs
            val next = DarkRoomLuxState(nowElapsedMs, effectiveLux, true, startedAt, DarkRoomLuxPhase.DWELLING)
            return DarkRoomLuxDecision(DarkRoomLuxPhase.DWELLING, effectiveLux, rem, false, false, next)
        }
        val enteredNow = prev.phase != DarkRoomLuxPhase.DARK_TRIGGERED
        val next = DarkRoomLuxState(nowElapsedMs, effectiveLux, true, startedAt, DarkRoomLuxPhase.DARK_TRIGGERED)
        return DarkRoomLuxDecision(DarkRoomLuxPhase.DARK_TRIGGERED, effectiveLux, 0L, true, enteredNow, next)
    }

    fun evaluateArmedToggle(
        currentlyArmed: Boolean,
        requestedArmed: Boolean,
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean,
        forceEmergencyClear: Boolean = false
    ): ShieldMutationDecision = ShieldCardLockMath.evaluateToggle(
        currentlyEnabled = currentlyArmed,
        requestedEnabled = requestedArmed,
        cardCooldownLockArmed = cardCooldownLockArmed,
        coreTimerArmed = coreTimerArmed,
        forceEmergencyClear = forceEmergencyClear
    )
}

/** Legacy tilt + motion Dark-Room Guard config preserved for backward-compatible domain suite. */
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
    val exitLuxThreshold: Float get() = enterLuxThreshold + exitHysteresisLux
}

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

enum class DarkRoomState { DISABLED, SCREEN_OFF, BRIGHT, FLAT_OR_MOVING, ARMED_COUNTDOWN, TRIGGER_LOCK, COOLDOWN }

data class DarkRoomInternalState(
    val lastSampleMs: Long = -1L,
    val isDarkLatched: Boolean = false,
    val darkConditionStartedMs: Long? = null,
    val brightSinceElapsedMs: Long? = null,
    val cooldownUntilElapsedMs: Long = 0L,
    val lastState: DarkRoomState = DarkRoomState.DISABLED,
    val lastCountdownRemainingMs: Long = 0L
)

data class DarkRoomDecision(
    val state: DarkRoomState,
    val countdownRemainingMs: Long,
    val shouldTriggerQuickBlock: Boolean,
    val updatedSession: QuickBlockSession?,
    val tiltDegFromFlatFaceUp: Float,
    val nextInternalState: DarkRoomInternalState
)

fun computeTiltDegFromFlatFaceUp(ax: Float, ay: Float, az: Float): Float {
    if (!ax.isFinite() || !ay.isFinite() || !az.isFinite()) return 0f
    val norm = sqrt((ax.toDouble() * ax.toDouble()) + (ay.toDouble() * ay.toDouble()) + (az.toDouble() * az.toDouble()))
    if (!norm.isFinite() || norm < 1e-4) return 0f
    return Math.toDegrees(acos((az.toDouble() / norm).coerceIn(-1.0, 1.0))).toFloat()
}

object DarkRoomGuardEvaluator {

    fun step(
        prevState: DarkRoomInternalState,
        sample: SensorSample,
        existingSession: QuickBlockSession? = null,
        config: DarkRoomConfig = DarkRoomConfig()
    ): DarkRoomDecision {
        val tilt = computeTiltDegFromFlatFaceUp(sample.ax, sample.ay, sample.az)
        if (sample.elapsedRealtimeMs < 0L || (prevState.lastSampleMs >= 0L && sample.elapsedRealtimeMs < prevState.lastSampleMs)) {
            return DarkRoomDecision(prevState.lastState, prevState.lastCountdownRemainingMs, false, null, tilt, prevState)
        }
        val nowMs = sample.elapsedRealtimeMs
        if (!sample.isGuardEnabled || sample.isInAllowedStudyWindow) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = false, darkConditionStartedMs = null, brightSinceElapsedMs = null, lastState = DarkRoomState.DISABLED, lastCountdownRemainingMs = 0L)
            return DarkRoomDecision(DarkRoomState.DISABLED, 0L, false, null, tilt, next)
        }
        if (!sample.screenInteractive) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = false, darkConditionStartedMs = null, brightSinceElapsedMs = null, lastState = DarkRoomState.SCREEN_OFF, lastCountdownRemainingMs = 0L)
            return DarkRoomDecision(DarkRoomState.SCREEN_OFF, 0L, false, null, tilt, next)
        }
        val isDark = if (!sample.lux.isFinite()) false else if (prevState.isDarkLatched) sample.lux < config.exitLuxThreshold else sample.lux < config.enterLuxThreshold
        if (nowMs < prevState.cooldownUntilElapsedMs) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = isDark, darkConditionStartedMs = null, brightSinceElapsedMs = if (isDark) null else (prevState.brightSinceElapsedMs ?: nowMs), lastState = DarkRoomState.COOLDOWN, lastCountdownRemainingMs = 0L)
            return DarkRoomDecision(DarkRoomState.COOLDOWN, 0L, false, null, tilt, next)
        }
        if (!isDark) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = false, darkConditionStartedMs = null, brightSinceElapsedMs = prevState.brightSinceElapsedMs ?: nowMs, lastState = DarkRoomState.BRIGHT, lastCountdownRemainingMs = 0L)
            return DarkRoomDecision(DarkRoomState.BRIGHT, 0L, false, null, tilt, next)
        }
        val isHandheld = tilt >= config.minHandheldTiltDeg
        val isStill = sample.accelStdDevMs2.isFinite() && sample.accelStdDevMs2 >= 0f && sample.accelStdDevMs2 <= config.maxMotionVarianceMs2
        if (!isHandheld || !isStill) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = true, darkConditionStartedMs = null, brightSinceElapsedMs = null, lastState = DarkRoomState.FLAT_OR_MOVING, lastCountdownRemainingMs = 0L)
            return DarkRoomDecision(DarkRoomState.FLAT_OR_MOVING, 0L, false, null, tilt, next)
        }
        val reqDebounce = config.enterDebounceMs.coerceAtLeast(0L)
        if (sample.foregroundPackage != null && sample.foregroundPackage !in config.targetPackages) {
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = true, darkConditionStartedMs = null, brightSinceElapsedMs = null, lastState = DarkRoomState.ARMED_COUNTDOWN, lastCountdownRemainingMs = reqDebounce)
            return DarkRoomDecision(DarkRoomState.ARMED_COUNTDOWN, reqDebounce, false, null, tilt, next)
        }
        val startedAt = prevState.darkConditionStartedMs ?: nowMs
        val elapsedDark = (nowMs - startedAt).coerceAtLeast(0L)
        if (elapsedDark < reqDebounce) {
            val rem = reqDebounce - elapsedDark
            val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = true, darkConditionStartedMs = startedAt, brightSinceElapsedMs = null, lastState = DarkRoomState.ARMED_COUNTDOWN, lastCountdownRemainingMs = rem)
            return DarkRoomDecision(DarkRoomState.ARMED_COUNTDOWN, rem, false, null, tilt, next)
        }
        val targets = config.targetPackages.ifEmpty { QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.packages }
        val updated = QuickBlockEngine.startOrExtend(existingSession, QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.id, targets, nowMs, config.lockDurationMs, QuickBlockSource.DARK_ROOM_GUARD)
        val cooldown = config.cooldownAfterTriggerMs.coerceAtLeast(0L)
        val until = if (Long.MAX_VALUE - nowMs < cooldown) Long.MAX_VALUE else nowMs + cooldown
        val next = prevState.copy(lastSampleMs = nowMs, isDarkLatched = true, darkConditionStartedMs = null, brightSinceElapsedMs = null, cooldownUntilElapsedMs = until, lastState = DarkRoomState.TRIGGER_LOCK, lastCountdownRemainingMs = 0L)
        return DarkRoomDecision(DarkRoomState.TRIGGER_LOCK, 0L, true, updated, tilt, next)
    }
}
