package com.focuslock.app.domain

/** Hardware-verified Galaxy A14 (`STK33512`) calibrated light-only Dark-Room Guard config. */
data class DarkRoomLuxConfig(val enterLux: Float = DarkRoomGuardMath.DEFAULT_ENTER_LUX, val exitLux: Float = DarkRoomGuardMath.DEFAULT_EXIT_LUX, val dwellMs: Long = DarkRoomGuardMath.DEFAULT_DWELL_MS)

enum class DarkRoomLuxPhase { DISARMED, SCREEN_OFF, AWAITING_SENSOR, BRIGHT, DWELLING, DARK_TRIGGERED }

data class DarkRoomLuxState(val lastTickMs: Long = -1L, val lastSeenLux: Float? = null, val isDarkLatched: Boolean = false, val darkSinceElapsedMs: Long? = null, val phase: DarkRoomLuxPhase = DarkRoomLuxPhase.DISARMED)

data class DarkRoomLuxDecision(val phase: DarkRoomLuxPhase, val effectiveLux: Float?, val dwellRemainingMs: Long, val shouldEnforceGuard: Boolean, val enteredGuardNow: Boolean, val nextState: DarkRoomLuxState)

/** Pure-JVM calibrated Galaxy A14 (`STK33512`) Dark-Room Guard evaluator (zero `android.*` imports). */
object DarkRoomGuardMath {

    const val DEFAULT_ENTER_LUX: Float = 2.0f
    const val DEFAULT_EXIT_LUX: Float = 6.0f
    const val DEFAULT_DWELL_MS: Long = 8_000L

    fun evaluateTick(
        prev: DarkRoomLuxState, nowElapsedMs: Long, freshLux: Float?, screenOn: Boolean, isArmed: Boolean, config: DarkRoomLuxConfig = DarkRoomLuxConfig()
    ): DarkRoomLuxDecision {
        if (nowElapsedMs < 0L || (prev.lastTickMs >= 0L && nowElapsedMs < prev.lastTickMs)) {
            return DarkRoomLuxDecision(prev.phase, prev.lastSeenLux, 0L, prev.phase == DarkRoomLuxPhase.DARK_TRIGGERED, false, prev)
        }
        if (!isArmed) return DarkRoomLuxDecision(DarkRoomLuxPhase.DISARMED, null, 0L, false, false, DarkRoomLuxState(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.DISARMED))
        if (!screenOn) return DarkRoomLuxDecision(DarkRoomLuxPhase.SCREEN_OFF, null, 0L, false, false, DarkRoomLuxState(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.SCREEN_OFF))
        val effectiveLux = if (freshLux != null && freshLux.isFinite() && freshLux >= 0f) freshLux else prev.lastSeenLux
        if (effectiveLux == null) return DarkRoomLuxDecision(DarkRoomLuxPhase.AWAITING_SENSOR, null, 0L, false, false, prev.copy(lastTickMs = nowElapsedMs, phase = DarkRoomLuxPhase.AWAITING_SENSOR))
        val enterLux = config.enterLux.coerceAtLeast(0f)
        val exitLux = config.exitLux.coerceAtLeast(enterLux)
        val isDarkNow = if (prev.isDarkLatched) effectiveLux < exitLux else effectiveLux <= enterLux
        if (!isDarkNow) return DarkRoomLuxDecision(DarkRoomLuxPhase.BRIGHT, effectiveLux, 0L, false, false, DarkRoomLuxState(nowElapsedMs, effectiveLux, false, null, DarkRoomLuxPhase.BRIGHT))
        val startedAt = prev.darkSinceElapsedMs ?: nowElapsedMs
        val requiredDwellMs = config.dwellMs.coerceAtLeast(0L)
        val elapsedDarkMs = (nowElapsedMs - startedAt).coerceAtLeast(0L)
        if (elapsedDarkMs < requiredDwellMs) {
            return DarkRoomLuxDecision(DarkRoomLuxPhase.DWELLING, effectiveLux, requiredDwellMs - elapsedDarkMs, false, false, DarkRoomLuxState(nowElapsedMs, effectiveLux, true, startedAt, DarkRoomLuxPhase.DWELLING))
        }
        return DarkRoomLuxDecision(DarkRoomLuxPhase.DARK_TRIGGERED, effectiveLux, 0L, true, prev.phase != DarkRoomLuxPhase.DARK_TRIGGERED, DarkRoomLuxState(nowElapsedMs, effectiveLux, true, startedAt, DarkRoomLuxPhase.DARK_TRIGGERED))
    }

    fun evaluateArmedToggle(
        currentlyArmed: Boolean, requestedArmed: Boolean, cardCooldownLockArmed: Boolean, coreTimerArmed: Boolean, forceEmergencyClear: Boolean = false
    ): ShieldMutationDecision = ShieldCardLockMath.evaluateToggle(currentlyArmed, requestedArmed, cardCooldownLockArmed, coreTimerArmed, forceEmergencyClear)

    const val GUARD_DEFAULT_DWELL_SECONDS: Int = DarkRoomCalibrationMath.DEFAULT_DWELL_SECONDS
    const val GUARD_WARNING_SECONDS: Int = 10
    const val GUARD_WARNING_LIGHT_CANCEL_SECONDS: Int = 2
    const val BRIEF_DIP_IMMEDIATE_RECOVERY_MS: Long = 3_000L
    const val DEFAULT_NIGHT_START_MINUTE: Int = 22 * 60
    const val DEFAULT_NIGHT_END_MINUTE: Int = 6 * 60
    const val ENFORCED_GRAYSCALE_LOCK_DURATION_MS: Long = DarkRoomCalibrationMath.IMMUTABLE_GRAYSCALE_LOCK_MS
    const val ENFORCED_SUSPEND_DURATION_MS: Long = DarkRoomCalibrationMath.IMMUTABLE_SUSPEND_DURATION_MS
    const val CANCEL_SUPPRESS_COOLDOWN_MS: Long = 60_000L

    val BENIGN_ALWAYS_EXCLUDED_PACKAGES: Set<String> = setOf(
        "android", "com.focuslock.app", "com.android.systemui", "com.android.settings",
        "com.samsung.accessibility", "com.samsung.android.lool",
        "com.focus.launcher", "com.sec.android.app.launcher", "com.sec.android.emergencylauncher",
        "com.android.launcher", "com.android.launcher3", "com.google.android.apps.nexuslauncher",
        "com.android.phone", "com.android.server.telecom", "com.android.dialer",
        "com.google.android.dialer", "com.samsung.android.dialer", "com.samsung.android.incallui",
        "com.android.emergency", "com.samsung.android.emergency",
        "com.sec.android.app.camera", "com.android.camera", "com.android.camera2", "com.google.android.GoogleCamera",
        "com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock",
        "com.android.vending", "com.google.android.googlequicksearchbox"
    )

    fun isWithinNightWindow(
        localMinuteOfDay: Int,
        startMinuteOfDay: Int = DEFAULT_NIGHT_START_MINUTE,
        endMinuteOfDay: Int = DEFAULT_NIGHT_END_MINUTE
    ): Boolean {
        val m = localMinuteOfDay.coerceIn(0, 1439)
        val start = startMinuteOfDay.coerceIn(0, 1439)
        val end = endMinuteOfDay.coerceIn(0, 1439)
        return when {
            start == end -> true
            start > end -> m >= start || m < end
            else -> m in start until end
        }
    }

    fun isEligibleDistractionPackage(
        foregroundPackage: String?,
        monitoredPackages: Set<String>,
        extraBenignPackages: Set<String> = emptySet()
    ): Boolean {
        val pkg = foregroundPackage?.trim().orEmpty()
        if (pkg.isEmpty() || pkg in BENIGN_ALWAYS_EXCLUDED_PACKAGES || pkg in extraBenignPackages) return false
        return pkg in monitoredPackages
    }

    fun sanitizeMonitoredPackages(raw: Set<String>): Set<String> = raw
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it !in BENIGN_ALWAYS_EXCLUDED_PACKAGES && !it.startsWith("com.sec.android.") }
        .toSet()

    /** Returns true iff ambient light is bright enough (`lux >= exitLux`) to initiate light-to-cancel. */
    fun canCancelWarningByLight(effectiveLux: Float?, exitLux: Float): Boolean =
        effectiveLux != null && effectiveLux.isFinite() && effectiveLux >= exitLux.coerceAtLeast(0f)

    /** Returns true iff ambient light returned immediately at the start of WARNING (brief dark dip). */
    fun isBriefDarkDipLightRecovery(warningSinceElapsedMs: Long?, lightRecoverySinceElapsedMs: Long?): Boolean =
        warningSinceElapsedMs != null &&
            lightRecoverySinceElapsedMs != null &&
            (lightRecoverySinceElapsedMs - warningSinceElapsedMs) in 0L..BRIEF_DIP_IMMEDIATE_RECOVERY_MS

    /** Distraction apps are add-only while Dark-Room Guard Timer Lock is active (never remove while locked). */
    fun evaluateMonitoredPackagesMutation(
        currentPackages: Set<String>,
        requestedPackages: Set<String>,
        isTimerLocked: Boolean,
        forceEmergencyClear: Boolean = false
    ): MonitoredPackagesMutationResult {
        val current = sanitizeMonitoredPackages(currentPackages)
        val requested = sanitizeMonitoredPackages(requestedPackages)
        if (!isTimerLocked || forceEmergencyClear) {
            return MonitoredPackagesMutationResult(allowed = true, resultingPackages = requested, blockedRemovals = emptySet())
        }
        val blocked = current - requested
        return if (blocked.isEmpty()) {
            MonitoredPackagesMutationResult(allowed = true, resultingPackages = requested, blockedRemovals = emptySet())
        } else {
            MonitoredPackagesMutationResult(allowed = false, resultingPackages = current + requested, blockedRemovals = blocked)
        }
    }

    /** `"Block distraction apps in QuickBlock (15m)"`: tightening-only (ON allowed, OFF blocked while Timer Locked). */
    fun evaluateQuickBlockSubToggle(
        currentlyEnabled: Boolean,
        requestedEnabled: Boolean,
        isTimerLocked: Boolean,
        forceEmergencyClear: Boolean = false
    ): ShieldMutationDecision = if (!forceEmergencyClear && isTimerLocked && currentlyEnabled && !requestedEnabled) {
        ShieldMutationDecision.REJECT_LOCKED
    } else {
        ShieldMutationDecision.ALLOW
    }

    /** `"NIGHT WINDOW (22:00–06:00)"`: tightening-only (OFF -> 24/7 allowed, ON -> loosening blocked while Timer Locked). */
    fun evaluateNightWindowSubToggle(
        currentlyEnabled: Boolean,
        requestedEnabled: Boolean,
        isTimerLocked: Boolean,
        forceEmergencyClear: Boolean = false
    ): ShieldMutationDecision = if (!forceEmergencyClear && isTimerLocked && !currentlyEnabled && requestedEnabled) {
        ShieldMutationDecision.REJECT_LOCKED
    } else {
        ShieldMutationDecision.ALLOW
    }

    /** Computes the upward-only Greyscale Lock duration (>= 1h, preserving any longer existing lock). */
    fun computeEnforcedGrayscaleLockDurationMs(
        existingCardLockArmed: Boolean,
        existingArmedDurationMs: Long?,
        pendingCooldownDurationMs: Long? = null
    ): Long {
        val existingArmed = if (existingCardLockArmed) (existingArmedDurationMs ?: 0L).coerceAtLeast(0L) else 0L
        val existingPending = (pendingCooldownDurationMs ?: 0L).coerceAtLeast(0L)
        return maxOf(ENFORCED_GRAYSCALE_LOCK_DURATION_MS, existingArmed, existingPending)
    }

    fun evaluateGuardedTick(
        prev: DarkRoomGuardState,
        nowElapsedMs: Long,
        freshLux: Float?,
        screenOn: Boolean,
        isArmed: Boolean,
        foregroundPackage: String?,
        localMinuteOfDay: Int,
        config: DarkRoomGuardConfig = DarkRoomGuardConfig()
    ): DarkRoomGuardDecision {
        if (nowElapsedMs < 0L || (prev.lastTickMs >= 0L && nowElapsedMs < prev.lastTickMs)) {
            return DarkRoomGuardDecision(prev.phase, prev.lastSeenLux, 0L, 0L, false, false, false, prev.activeTriggerPackage, prev)
        }
        if (!isArmed) {
            return DarkRoomGuardDecision(DarkRoomGuardPhase.DISARMED, null, 0L, 0L, false, false, false, null, DarkRoomGuardState(lastTickMs = nowElapsedMs, phase = DarkRoomGuardPhase.DISARMED))
        }
        if (!screenOn) {
            return DarkRoomGuardDecision(DarkRoomGuardPhase.SCREEN_OFF, null, 0L, 0L, false, false, false, null, DarkRoomGuardState(lastTickMs = nowElapsedMs, phase = DarkRoomGuardPhase.SCREEN_OFF))
        }
        val effectiveLux = if (freshLux != null && freshLux.isFinite() && freshLux >= 0f) freshLux else prev.lastSeenLux
        if (config.nightWindowEnabled && !isWithinNightWindow(localMinuteOfDay, config.nightStartMinuteOfDay, config.nightEndMinuteOfDay)) {
            val next = DarkRoomGuardState(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, phase = DarkRoomGuardPhase.OUTSIDE_NIGHT_WINDOW)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.OUTSIDE_NIGHT_WINDOW, effectiveLux, 0L, 0L, false, false, false, null, next)
        }
        val pkg = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() }
        if (!isEligibleDistractionPackage(pkg, config.monitoredPackages, config.extraBenignPackages)) {
            val next = DarkRoomGuardState(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, cancelledUntilElapsedMs = prev.cancelledUntilElapsedMs, phase = DarkRoomGuardPhase.NON_DISTRACTION_APP)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.NON_DISTRACTION_APP, effectiveLux, 0L, 0L, false, false, false, null, next)
        }
        if (effectiveLux == null) {
            val next = prev.copy(lastTickMs = nowElapsedMs, phase = DarkRoomGuardPhase.AWAITING_SENSOR)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.AWAITING_SENSOR, null, 0L, 0L, false, false, false, pkg, next)
        }
        val clamped = DarkRoomCalibrationMath.clampParameters(DarkRoomParameters(config.enterLux, config.exitLux, config.dwellSeconds))
        val isDarkNow = if (prev.isDarkLatched) effectiveLux < clamped.exitLux else effectiveLux <= clamped.enterLux
        val warnMs = config.warningSeconds.coerceAtLeast(1).toLong() * 1_000L

        if (prev.phase == DarkRoomGuardPhase.WARNING) {
            val warnStart = prev.warningSinceElapsedMs ?: nowElapsedMs
            val elapsedWarn = (nowElapsedMs - warnStart).coerceAtLeast(0L)
            if (!isDarkNow) {
                val lightCancelMs = config.warningLightCancelSeconds.coerceAtLeast(1).toLong() * 1_000L
                val lightStart = prev.lightRecoverySinceElapsedMs ?: nowElapsedMs
                val lightElapsed = (nowElapsedMs - lightStart).coerceAtLeast(0L)
                if (lightElapsed >= lightCancelMs) {
                    val briefDip = isBriefDarkDipLightRecovery(warnStart, lightStart)
                    val next = DarkRoomGuardState(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, phase = DarkRoomGuardPhase.BRIGHT)
                    return DarkRoomGuardDecision(DarkRoomGuardPhase.BRIGHT, effectiveLux, 0L, 0L, false, false, true, prev.activeTriggerPackage ?: pkg, next, true, 0L, briefDip)
                }
                val warnRem = (warnMs - elapsedWarn).coerceAtLeast(1_000L)
                val next = prev.copy(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, isDarkLatched = true, warningSinceElapsedMs = warnStart, activeTriggerPackage = pkg, lightRecoverySinceElapsedMs = lightStart)
                return DarkRoomGuardDecision(DarkRoomGuardPhase.WARNING, effectiveLux, 0L, warnRem, false, false, false, pkg, next, false, lightCancelMs - lightElapsed, false)
            }
            if (elapsedWarn < warnMs) {
                val next = prev.copy(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, isDarkLatched = true, warningSinceElapsedMs = warnStart, activeTriggerPackage = pkg, lightRecoverySinceElapsedMs = null)
                return DarkRoomGuardDecision(DarkRoomGuardPhase.WARNING, effectiveLux, 0L, warnMs - elapsedWarn, false, false, false, pkg, next)
            }
            val next = prev.copy(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, isDarkLatched = true, activeTriggerPackage = pkg, phase = DarkRoomGuardPhase.ENFORCED, lightRecoverySinceElapsedMs = null)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.ENFORCED, effectiveLux, 0L, 0L, false, true, false, pkg, next)
        }

        if (!isDarkNow) {
            val clearedByLight = prev.phase == DarkRoomGuardPhase.ENFORCED
            val next = DarkRoomGuardState(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, phase = DarkRoomGuardPhase.BRIGHT)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.BRIGHT, effectiveLux, 0L, 0L, false, false, clearedByLight, prev.activeTriggerPackage ?: pkg, next)
        }
        if (prev.cancelledUntilElapsedMs > 0L && nowElapsedMs < prev.cancelledUntilElapsedMs) {
            val next = prev.copy(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, isDarkLatched = true, darkSinceElapsedMs = null, warningSinceElapsedMs = null, phase = DarkRoomGuardPhase.CANCELLED_COOLDOWN, lightRecoverySinceElapsedMs = null)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.CANCELLED_COOLDOWN, effectiveLux, 0L, 0L, false, false, false, pkg, next)
        }
        if (prev.phase == DarkRoomGuardPhase.ENFORCED) {
            val next = prev.copy(lastTickMs = nowElapsedMs, lastSeenLux = effectiveLux, isDarkLatched = true, activeTriggerPackage = prev.activeTriggerPackage ?: pkg, lightRecoverySinceElapsedMs = null)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.ENFORCED, effectiveLux, 0L, 0L, false, false, false, next.activeTriggerPackage, next)
        }
        val darkStart = prev.darkSinceElapsedMs ?: nowElapsedMs
        val dwellMs = clamped.dwellSeconds.toLong() * 1_000L
        val elapsedDark = (nowElapsedMs - darkStart).coerceAtLeast(0L)
        if (elapsedDark < dwellMs) {
            val next = DarkRoomGuardState(nowElapsedMs, effectiveLux, true, darkStart, null, 0L, pkg, DarkRoomGuardPhase.DWELLING, null)
            return DarkRoomGuardDecision(DarkRoomGuardPhase.DWELLING, effectiveLux, dwellMs - elapsedDark, 0L, false, false, false, pkg, next)
        }
        val next = DarkRoomGuardState(nowElapsedMs, effectiveLux, true, darkStart, nowElapsedMs, 0L, pkg, DarkRoomGuardPhase.WARNING, null)
        return DarkRoomGuardDecision(DarkRoomGuardPhase.WARNING, effectiveLux, 0L, warnMs, true, false, false, pkg, next)
    }

    @Deprecated("M18D removed free cancel in dark; production code uses 2s light-to-cancel via evaluateGuardedTick.")
    fun cancelWarning(
        prev: DarkRoomGuardState,
        nowElapsedMs: Long,
        config: DarkRoomGuardConfig = DarkRoomGuardConfig()
    ): Pair<DarkRoomGuardState, Boolean> {
        if (prev.phase != DarkRoomGuardPhase.WARNING) return prev to false
        val suppressMs = config.cancelSuppressCooldownMs.coerceAtLeast(0L)
        val until = if (Long.MAX_VALUE - nowElapsedMs < suppressMs) Long.MAX_VALUE else nowElapsedMs + suppressMs
        val next = prev.copy(
            lastTickMs = maxOf(prev.lastTickMs, nowElapsedMs),
            darkSinceElapsedMs = null, warningSinceElapsedMs = null,
            cancelledUntilElapsedMs = until, phase = DarkRoomGuardPhase.CANCELLED_COOLDOWN, lightRecoverySinceElapsedMs = null
        )
        return next to true
    }
}

enum class DarkRoomGuardPhase {
    DISARMED, SCREEN_OFF, OUTSIDE_NIGHT_WINDOW, NON_DISTRACTION_APP, AWAITING_SENSOR, BRIGHT, DWELLING, WARNING, ENFORCED, CANCELLED_COOLDOWN
}

data class MonitoredPackagesMutationResult(
    val allowed: Boolean,
    val resultingPackages: Set<String>,
    val blockedRemovals: Set<String>
)

data class DarkRoomGuardConfig(
    val enterLux: Float = DarkRoomCalibrationMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomCalibrationMath.DEFAULT_EXIT_LUX,
    val dwellSeconds: Int = DarkRoomGuardMath.GUARD_DEFAULT_DWELL_SECONDS,
    val warningSeconds: Int = DarkRoomGuardMath.GUARD_WARNING_SECONDS,
    val nightWindowEnabled: Boolean = true,
    val nightStartMinuteOfDay: Int = DarkRoomGuardMath.DEFAULT_NIGHT_START_MINUTE,
    val nightEndMinuteOfDay: Int = DarkRoomGuardMath.DEFAULT_NIGHT_END_MINUTE,
    val monitoredPackages: Set<String> = emptySet(),
    val extraBenignPackages: Set<String> = emptySet(),
    val cancelSuppressCooldownMs: Long = DarkRoomGuardMath.CANCEL_SUPPRESS_COOLDOWN_MS,
    val warningLightCancelSeconds: Int = DarkRoomGuardMath.GUARD_WARNING_LIGHT_CANCEL_SECONDS
)

data class DarkRoomGuardState(
    val lastTickMs: Long = -1L,
    val lastSeenLux: Float? = null,
    val isDarkLatched: Boolean = false,
    val darkSinceElapsedMs: Long? = null,
    val warningSinceElapsedMs: Long? = null,
    val cancelledUntilElapsedMs: Long = 0L,
    val activeTriggerPackage: String? = null,
    val phase: DarkRoomGuardPhase = DarkRoomGuardPhase.DISARMED,
    val lightRecoverySinceElapsedMs: Long? = null
)

data class DarkRoomGuardDecision(
    val phase: DarkRoomGuardPhase,
    val effectiveLux: Float?,
    val dwellRemainingMs: Long,
    val warningRemainingMs: Long,
    val enteredWarningNow: Boolean,
    val shouldEnforceNow: Boolean,
    val clearedByLightNow: Boolean,
    val triggerPackage: String?,
    val nextState: DarkRoomGuardState,
    val abortedWarningByLightNow: Boolean = false,
    val lightCancelRemainingMs: Long = 0L,
    val isBriefDipRecovery: Boolean = false
)
