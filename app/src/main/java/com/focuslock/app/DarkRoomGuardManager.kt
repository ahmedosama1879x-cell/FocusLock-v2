package com.focuslock.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.focuslock.app.domain.DarkRoomCalibrationMath
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.DarkRoomGuardPhase
import com.focuslock.app.domain.DarkRoomGuardState
import com.focuslock.app.domain.DarkRoomOutcomeEvent
import com.focuslock.app.domain.DarkRoomOutcomeType
import com.focuslock.app.domain.QuickBlockEngine
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M18D 3-Layer Dark-Room Guard runtime manager for Samsung Galaxy A14 (`STK33512`).
 * Registers `Sensor.TYPE_LIGHT` only while armed AND screen is ON; enforces distraction-app gate,
 * 20s dwell + 10s heads-up warning (2s light-to-cancel only — no free cancel), `22:00–06:00` night window,
 * 1h upward-only Greyscale Timer Lock, optional 15m QuickBlock routing, and bounded self-calibration.
 */
object DarkRoomGuardManager {

    const val TAG = "FocusLockDarkRoom"
    private const val FAST_TICK_MS = 1_000L
    private const val IDLE_DARK_POLL_MS = 3_000L

    private val stateLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val evalExecutor = Executors.newSingleThreadExecutor()
    private val evalQueued = AtomicBoolean(false)

    @Volatile private var appContextRef: Context? = null
    @Volatile private var pendingFreshLux: Float? = null
    @Volatile private var guardState: DarkRoomGuardState = DarkRoomGuardState()
    @Volatile private var lastDwellRemainingMs: Long = 0L
    @Volatile private var lastWarningRemainingMs: Long = 0L
    @Volatile private var lastLightCancelRemainingMs: Long = 0L
    @Volatile private var lastForegroundPackage: String? = null
    @Volatile private var sensorRegistered: Boolean = false
    @Volatile private var receiverRegistered: Boolean = false
    @Volatile private var triggerCount: Int = 0

    private val lightSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val rawLux = event?.values?.firstOrNull() ?: return
            val ctx = appContextRef ?: return
            pendingFreshLux = rawLux
            scheduleBackgroundEval(ctx)
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = (context ?: appContextRef)?.applicationContext ?: return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    synchronized(stateLock) {
                        unregisterLightSensorLocked(ctx)
                        cancelTickerLocked()
                        guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.SCREEN_OFF)
                        lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L; lastLightCancelRemainingMs = 0L
                    }
                    DarkRoomEnforcementHelper.cancelWarningNotification(ctx)
                    Log.d(TAG, "ACTION_SCREEN_OFF: unregistered TYPE_LIGHT sensor")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> syncLifecycle(ctx)
            }
        }
    }

    private val tickRunnable = Runnable { appContextRef?.let { scheduleBackgroundEval(it) } }

    fun isWarningActive(): Boolean = guardState.phase == DarkRoomGuardPhase.WARNING

    fun getStatus(context: Context): DarkRoomGuardStatus {
        val appContext = context.applicationContext
        val armed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
        val timerLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
        val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val isTimerLocked = DarkRoomGuardStore.isTimerLocked(appContext)
        val hasSensor = runCatching { (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_LIGHT) != null }.getOrDefault(false)
        val calState = DarkRoomGuardStore.readCalibrationState(appContext)
        val activeParams = DarkRoomCalibrationMath.clampParameters(calState.active)
        val nowElapsed = SystemClock.elapsedRealtime()
        val activeQbSessions = runCatching { QuickBlockManager.getActiveSessions(appContext) }.getOrDefault(emptyList())
        val qbRem = activeQbSessions.maxOfOrNull { QuickBlockEngine.remainingMs(it, nowElapsed) } ?: 0L
        val qbPkgs = QuickBlockEngine.activePackages(activeQbSessions, nowElapsed)
        val st = guardState
        return DarkRoomGuardStatus(
            isArmed = armed, isTimerLockArmed = timerLockArmed, isCoreTimerArmed = coreTimerArmed,
            isTimerLocked = isTimerLocked,
            hasLightSensor = hasSensor, hasUsageAccess = UsageBehaviorMonitor.hasUsageAccess(appContext),
            sensorRegistered = sensorRegistered, phase = if (armed) st.phase else DarkRoomGuardPhase.DISARMED,
            lastSeenLux = if (armed) st.lastSeenLux else null,
            dwellRemainingMs = if (armed && st.phase == DarkRoomGuardPhase.DWELLING) lastDwellRemainingMs else 0L,
            warningRemainingMs = if (armed && st.phase == DarkRoomGuardPhase.WARNING) lastWarningRemainingMs else 0L,
            lightCancelRemainingMs = if (armed && st.phase == DarkRoomGuardPhase.WARNING) lastLightCancelRemainingMs else 0L,
            activeForegroundPackage = if (armed) lastForegroundPackage else null,
            enterLux = activeParams.enterLux, exitLux = activeParams.exitLux, dwellSeconds = activeParams.dwellSeconds,
            nightWindowEnabled = DarkRoomGuardStore.isNightWindowEnabled(appContext),
            quickBlockDistractionAppsEnabled = DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext),
            monitoredPackages = DarkRoomGuardStore.getMonitoredPackages(appContext),
            activeQuickBlockRemainingMs = qbRem, activeQuickBlockCount = if (qbRem > 0L) qbPkgs.size else 0,
            calibrationState = calState, triggerCount = triggerCount
        )
    }

    fun setArmed(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        synchronized(stateLock) {
            appContextRef = appContext
            val currentlyArmed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
            val timerLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            if (DarkRoomGuardMath.evaluateArmedToggle(currentlyArmed, enabled, timerLockArmed, coreTimerArmed, forceEmergencyClear) == ShieldMutationDecision.REJECT_LOCKED) {
                return DarkRoomGuardToggleResult(false, getStatus(appContext), "Dark-Room Guard is LOCKED ON (${ShieldCardLockMath.lockReasonLabel(timerLockArmed, coreTimerArmed)}).")
            }
            WatchdogPreferences.setDarkRoomGuardEnabledDirectBoot(appContext, enabled)
            if (enabled) {
                registerScreenReceiverLocked(appContext)
                if (isScreenInteractive(appContext)) { registerLightSensorLocked(appContext); scheduleBackgroundEval(appContext) }
                else {
                    unregisterLightSensorLocked(appContext)
                    guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.SCREEN_OFF)
                    lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L; lastLightCancelRemainingMs = 0L
                }
                val p = DarkRoomCalibrationMath.clampParameters(DarkRoomGuardStore.readCalibrationState(appContext).active)
                Log.i(TAG, "Dark-Room Guard ARMED (${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard armed (${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s).")
            } else {
                unregisterLightSensorLocked(appContext); unregisterScreenReceiverLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.DISARMED)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L; lastLightCancelRemainingMs = 0L
                DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
                if (forceEmergencyClear) DarkRoomEnforcementHelper.reconcileLegacyM18cSuspensions(appContext, "emergency_disarm")
                Log.i(TAG, "Dark-Room Guard DISARMED (emergency=$forceEmergencyClear)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard disarmed.")
            }
        }
    }

    fun setNightWindowEnabled(context: Context, enabled: Boolean): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        val saved = DarkRoomGuardStore.setNightWindowEnabled(appContext, enabled)
        if (!saved) {
            return DarkRoomGuardToggleResult(false, getStatus(appContext), "Night Window cannot be enabled while Timer Lock is active (24/7 tightening only).")
        }
        scheduleBackgroundEval(appContext)
        return DarkRoomGuardToggleResult(true, getStatus(appContext), if (enabled) "Night window ON (22:00–06:00 local)." else "Night window OFF (24/7 enforcement).")
    }

    fun setSuspendDistractionAppsEnabled(context: Context, enabled: Boolean): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        val saved = DarkRoomGuardStore.setSuspendDistractionAppsEnabled(appContext, enabled)
        if (!saved) {
            return DarkRoomGuardToggleResult(false, getStatus(appContext), "QuickBlock (15m) cannot be disabled while Timer Lock is active.")
        }
        return DarkRoomGuardToggleResult(true, getStatus(appContext), if (enabled) "15m QuickBlock on distraction apps enabled." else "15m QuickBlock on distraction apps disabled.")
    }

    fun setMonitoredPackages(context: Context, packages: Set<String>): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        val res = DarkRoomGuardStore.setMonitoredPackages(appContext, packages)
        if (!res.allowed) {
            return DarkRoomGuardToggleResult(false, getStatus(appContext), "Distraction apps are add-only while Timer Lock is active.")
        }
        scheduleBackgroundEval(appContext)
        return DarkRoomGuardToggleResult(true, getStatus(appContext), "Monitoring ${res.resultingPackages.size} distraction app(s).")
    }

    fun applyPendingCalibration(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.applyPendingCalibration(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun rollbackCalibration(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.rollbackCalibration(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun resetCalibrationToDefaults(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.resetCalibrationToDefaults(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun emergencyClearAll(context: Context) {
        val appContext = context.applicationContext
        DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
        DarkRoomEnforcementHelper.reconcileLegacyM18cSuspensions(appContext, "emergency_recovery")
        setArmed(appContext, enabled = false, forceEmergencyClear = true)
    }

    fun syncLifecycle(context: Context) {
        val appContext = context.applicationContext
        runCatching { DarkRoomEnforcementHelper.reconcileLegacyM18cSuspensions(appContext, "sync_lifecycle") }
        synchronized(stateLock) {
            appContextRef = appContext
            if (!WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)) {
                unregisterLightSensorLocked(appContext); unregisterScreenReceiverLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(phase = DarkRoomGuardPhase.DISARMED)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L; lastLightCancelRemainingMs = 0L
                DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
                return
            }
            registerScreenReceiverLocked(appContext)
            if (isScreenInteractive(appContext)) {
                registerLightSensorLocked(appContext); scheduleBackgroundEval(appContext)
            } else {
                unregisterLightSensorLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.SCREEN_OFF)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L; lastLightCancelRemainingMs = 0L
                DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
            }
        }
    }

    private fun scheduleBackgroundEval(appContext: Context) {
        appContextRef = appContext.applicationContext
        if (!evalQueued.compareAndSet(false, true)) return
        evalExecutor.execute {
            evalQueued.set(false)
            val freshLux = pendingFreshLux; pendingFreshLux = null
            evaluateAndAct(appContext.applicationContext, freshLux)
        }
    }

    private fun evaluateAndAct(appContext: Context, freshLux: Float?) {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val armed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
        val screenOn = isScreenInteractive(appContext)
        val fgPkg = if (armed && screenOn) UsageBehaviorMonitor.queryLiveForegroundPackage(appContext, nowWall) else null
        val localMinute = runCatching { val z = ZonedDateTime.now(); z.hour * 60 + z.minute }.getOrDefault(0)
        val cfg = DarkRoomGuardStore.buildRuntimeConfig(appContext, DarkRoomGuardStore.readCalibrationState(appContext, nowWall))

        val decision = synchronized(stateLock) {
            if (!armed || !screenOn) { unregisterLightSensorLocked(appContext); cancelTickerLocked() }
            val d = DarkRoomGuardMath.evaluateGuardedTick(guardState, nowElapsed, freshLux, screenOn, armed, fgPkg, localMinute, cfg)
            guardState = d.nextState
            lastDwellRemainingMs = d.dwellRemainingMs
            lastWarningRemainingMs = d.warningRemainingMs
            lastLightCancelRemainingMs = d.lightCancelRemainingMs
            lastForegroundPackage = fgPkg
            val nextDelay = when {
                !armed || !screenOn -> null
                d.phase == DarkRoomGuardPhase.DWELLING || d.phase == DarkRoomGuardPhase.WARNING -> FAST_TICK_MS
                (d.phase == DarkRoomGuardPhase.NON_DISTRACTION_APP || d.phase == DarkRoomGuardPhase.OUTSIDE_NIGHT_WINDOW) &&
                    d.effectiveLux != null && d.effectiveLux <= cfg.enterLux -> IDLE_DARK_POLL_MS
                else -> null
            }
            if (nextDelay != null) scheduleNextTickLocked(nextDelay) else cancelTickerLocked()
            d
        }

        if (decision.phase == DarkRoomGuardPhase.WARNING) {
            DarkRoomEnforcementHelper.postWarningNotification(
                appContext, decision.warningRemainingMs, cfg.exitLux, decision.triggerPackage,
                DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext), decision.enteredWarningNow
            )
        } else {
            DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
        }
        if (decision.abortedWarningByLightNow) {
            Log.i(TAG, "Dark-Room warning aborted by ambient light (>= ${cfg.exitLux} lx for 2s; briefDip=${decision.isBriefDipRecovery})")
            if (decision.isBriefDipRecovery) {
                DarkRoomGuardStore.recordCalibrationOutcome(
                    appContext, DarkRoomOutcomeEvent(nowWall, DarkRoomOutcomeType.CANCELLED_FALSE_ALARM, cfg.enterLux, cfg.dwellSeconds, decision.triggerPackage ?: "unknown")
                )
            }
        } else if (decision.clearedByLightNow) {
            Log.i(TAG, "Dark-Room recovered cleanly on ambient light (lux=${decision.effectiveLux ?: cfg.exitLux})")
            DarkRoomGuardStore.recordCalibrationOutcome(
                appContext, DarkRoomOutcomeEvent(nowWall, DarkRoomOutcomeType.CLEARED_BY_LIGHT, decision.effectiveLux ?: cfg.exitLux, cfg.dwellSeconds, decision.triggerPackage ?: "unknown")
            )
        }
        if (decision.shouldEnforceNow) {
            triggerCount += 1
            Log.i(TAG, "Dark-Room ENFORCED at lux=${decision.effectiveLux ?: -1f} in ${decision.triggerPackage} (triggerCount=$triggerCount)")
            DarkRoomEnforcementHelper.enforceGrayscaleOneHourLock(appContext)
            DarkRoomEnforcementHelper.enforceDistractionQuickBlock15mIfEnabled(appContext, cfg.monitoredPackages)
            DarkRoomGuardStore.recordCalibrationOutcome(
                appContext, DarkRoomOutcomeEvent(nowWall, DarkRoomOutcomeType.ENFORCED, decision.effectiveLux ?: 0f, cfg.dwellSeconds, decision.triggerPackage ?: "unknown")
            )
        }
    }

    private fun registerLightSensorLocked(appContext: Context) {
        if (sensorRegistered) return
        val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        sensorRegistered = runCatching { sm.registerListener(lightSensorListener, sensor, SensorManager.SENSOR_DELAY_NORMAL) }.getOrDefault(false)
    }

    private fun unregisterLightSensorLocked(appContext: Context) {
        if (!sensorRegistered) return
        runCatching { (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(lightSensorListener) }
        sensorRegistered = false
    }

    private fun registerScreenReceiverLocked(appContext: Context) {
        if (receiverRegistered) return
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") appContext.registerReceiver(screenReceiver, filter)
            receiverRegistered = true
        }.onFailure { Log.w(TAG, "Failed registering screen receiver for Dark-Room Guard", it) }
    }

    private fun unregisterScreenReceiverLocked(appContext: Context) {
        if (!receiverRegistered) return
        runCatching { appContext.unregisterReceiver(screenReceiver) }
        receiverRegistered = false
    }

    private fun scheduleNextTickLocked(delayMs: Long) { mainHandler.removeCallbacks(tickRunnable); mainHandler.postDelayed(tickRunnable, delayMs) }
    private fun cancelTickerLocked() { mainHandler.removeCallbacks(tickRunnable) }
    private fun isScreenInteractive(appContext: Context): Boolean = runCatching {
        (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
    }.getOrDefault(true)
}
