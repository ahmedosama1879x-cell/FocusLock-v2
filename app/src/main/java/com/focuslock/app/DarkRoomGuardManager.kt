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
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M18C 3-Layer Dark-Room Guard runtime manager for Samsung Galaxy A14 (`STK33512`).
 * Registers `Sensor.TYPE_LIGHT` only while armed AND screen is ON; enforces distraction-app gate,
 * 20s dwell + 10s heads-up warning (`Accidental / Cancel`), `22:00–06:00` night window, 1h
 * upward-only Greyscale Lock, optional 15m distraction suspension, and bounded self-calibration.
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
                        lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L
                    }
                    DarkRoomEnforcementHelper.cancelWarningNotification(ctx)
                    Log.d(TAG, "ACTION_SCREEN_OFF: unregistered TYPE_LIGHT sensor")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> syncLifecycle(ctx)
            }
        }
    }

    private val tickRunnable = Runnable { appContextRef?.let { scheduleBackgroundEval(it) } }

    fun getStatus(context: Context): DarkRoomGuardStatus {
        val appContext = context.applicationContext
        val armed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
        val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
        val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val hasSensor = runCatching { (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_LIGHT) != null }.getOrDefault(false)
        val calState = DarkRoomGuardStore.readCalibrationState(appContext)
        val activeParams = DarkRoomCalibrationMath.clampParameters(calState.active)
        val suspState = DarkRoomGuardStore.readSuspensionState(appContext)
        val suspRem = suspState.remainingMs(System.currentTimeMillis(), SystemClock.elapsedRealtime(), WatchdogPreferences.getCurrentBootCount(appContext))
        val st = guardState
        return DarkRoomGuardStatus(
            isArmed = armed, isCardLockArmed = cardLockArmed, isCoreTimerArmed = coreTimerArmed,
            isEffectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(cardLockArmed, coreTimerArmed),
            hasLightSensor = hasSensor, hasUsageAccess = UsageBehaviorMonitor.hasUsageAccess(appContext),
            sensorRegistered = sensorRegistered, phase = if (armed) st.phase else DarkRoomGuardPhase.DISARMED,
            lastSeenLux = if (armed) st.lastSeenLux else null,
            dwellRemainingMs = if (armed && st.phase == DarkRoomGuardPhase.DWELLING) lastDwellRemainingMs else 0L,
            warningRemainingMs = if (armed && st.phase == DarkRoomGuardPhase.WARNING) lastWarningRemainingMs else 0L,
            activeForegroundPackage = if (armed) lastForegroundPackage else null,
            enterLux = activeParams.enterLux, exitLux = activeParams.exitLux, dwellSeconds = activeParams.dwellSeconds,
            nightWindowEnabled = DarkRoomGuardStore.isNightWindowEnabled(appContext),
            suspendDistractionAppsEnabled = DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext),
            monitoredPackages = DarkRoomGuardStore.getMonitoredPackages(appContext),
            activeSuspensionRemainingMs = suspRem, activeSuspendedCount = if (suspRem > 0L) suspState.suspendedPackages.size else 0,
            calibrationState = calState, triggerCount = triggerCount
        )
    }

    fun setArmed(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        synchronized(stateLock) {
            appContextRef = appContext
            val currentlyArmed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            if (DarkRoomGuardMath.evaluateArmedToggle(currentlyArmed, enabled, cardLockArmed, coreTimerArmed, forceEmergencyClear) == ShieldMutationDecision.REJECT_LOCKED) {
                return DarkRoomGuardToggleResult(false, getStatus(appContext), "Dark-Room Guard is LOCKED ON (${ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)}).")
            }
            WatchdogPreferences.setDarkRoomGuardEnabledDirectBoot(appContext, enabled)
            if (enabled) {
                registerScreenReceiverLocked(appContext)
                if (isScreenInteractive(appContext)) { registerLightSensorLocked(appContext); scheduleBackgroundEval(appContext) }
                else {
                    unregisterLightSensorLocked(appContext)
                    guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.SCREEN_OFF)
                    lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L
                }
                val p = DarkRoomCalibrationMath.clampParameters(DarkRoomGuardStore.readCalibrationState(appContext).active)
                Log.i(TAG, "Dark-Room Guard ARMED (${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard armed (${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s).")
            } else {
                unregisterLightSensorLocked(appContext); unregisterScreenReceiverLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.DISARMED)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L
                DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
                if (forceEmergencyClear) DarkRoomEnforcementHelper.reconcileSuspensions(appContext, "emergency_disarm", forceClear = true)
                Log.i(TAG, "Dark-Room Guard DISARMED (emergency=$forceEmergencyClear)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard disarmed.")
            }
        }
    }

    fun setNightWindowEnabled(context: Context, enabled: Boolean): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        DarkRoomGuardStore.setNightWindowEnabled(appContext, enabled)
        scheduleBackgroundEval(appContext)
        return DarkRoomGuardToggleResult(true, getStatus(appContext), if (enabled) "Night window ON (22:00–06:00 local)." else "Night window OFF (24h active).")
    }

    fun setSuspendDistractionAppsEnabled(context: Context, enabled: Boolean): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        DarkRoomGuardStore.setSuspendDistractionAppsEnabled(appContext, enabled)
        return DarkRoomGuardToggleResult(true, getStatus(appContext), if (enabled) "15m distraction app suspension enabled." else "15m distraction app suspension disabled.")
    }

    fun setMonitoredPackages(context: Context, packages: Set<String>): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        val saved = DarkRoomGuardStore.setMonitoredPackages(appContext, packages)
        scheduleBackgroundEval(appContext)
        return DarkRoomGuardToggleResult(true, getStatus(appContext), "Monitoring ${saved.size} distraction app(s).")
    }

    fun handleWarningCancelled(context: Context): Boolean {
        val appContext = context.applicationContext
        val cancelledEvent: DarkRoomOutcomeEvent?
        synchronized(stateLock) {
            val cfg = DarkRoomGuardStore.buildRuntimeConfig(appContext)
            val prev = guardState
            val (next, didCancel) = DarkRoomGuardMath.cancelWarning(prev, SystemClock.elapsedRealtime(), cfg)
            if (!didCancel) return false
            guardState = next
            lastWarningRemainingMs = 0L; lastDwellRemainingMs = 0L
            cancelledEvent = DarkRoomOutcomeEvent(
                System.currentTimeMillis(), DarkRoomOutcomeType.CANCELLED_FALSE_ALARM,
                prev.lastSeenLux ?: 0f, cfg.dwellSeconds, prev.activeTriggerPackage ?: lastForegroundPackage ?: "unknown"
            )
            scheduleNextTickLocked(IDLE_DARK_POLL_MS)
        }
        DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
        if (cancelledEvent != null) {
            DarkRoomGuardStore.recordCalibrationOutcome(appContext, cancelledEvent)
            Log.i(TAG, "Dark-Room warning cancelled (false alarm recorded at lux=${cancelledEvent.luxAtTrigger})")
        }
        return true
    }

    fun applyPendingCalibration(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.applyPendingCalibration(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun rollbackCalibration(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.rollbackCalibration(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun resetCalibrationToDefaults(context: Context): DarkRoomGuardToggleResult =
        DarkRoomGuardStore.resetCalibrationToDefaults(context).let { (ok, msg) -> DarkRoomGuardToggleResult(ok, getStatus(context), msg) }

    fun reconcileSuspensions(context: Context, reason: String): Int =
        DarkRoomEnforcementHelper.reconcileSuspensions(context.applicationContext, reason, forceClear = false)

    fun emergencyClearAll(context: Context) {
        val appContext = context.applicationContext
        DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
        DarkRoomEnforcementHelper.reconcileSuspensions(appContext, "emergency_recovery", forceClear = true)
        setArmed(appContext, enabled = false, forceEmergencyClear = true)
    }

    fun syncLifecycle(context: Context) {
        val appContext = context.applicationContext
        runCatching { DarkRoomEnforcementHelper.reconcileSuspensions(appContext, "sync_lifecycle") }
        synchronized(stateLock) {
            appContextRef = appContext
            if (!WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)) {
                unregisterLightSensorLocked(appContext); unregisterScreenReceiverLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(phase = DarkRoomGuardPhase.DISARMED)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L
                DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
                return
            }
            registerScreenReceiverLocked(appContext)
            if (isScreenInteractive(appContext)) {
                registerLightSensorLocked(appContext); scheduleBackgroundEval(appContext)
            } else {
                unregisterLightSensorLocked(appContext); cancelTickerLocked()
                guardState = DarkRoomGuardState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomGuardPhase.SCREEN_OFF)
                lastDwellRemainingMs = 0L; lastWarningRemainingMs = 0L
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
            lastDwellRemainingMs = d.dwellRemainingMs; lastWarningRemainingMs = d.warningRemainingMs; lastForegroundPackage = fgPkg
            val nextDelay = when {
                !armed || !screenOn -> null
                d.phase == DarkRoomGuardPhase.DWELLING || d.phase == DarkRoomGuardPhase.WARNING -> FAST_TICK_MS
                (d.phase == DarkRoomGuardPhase.NON_DISTRACTION_APP || d.phase == DarkRoomGuardPhase.OUTSIDE_NIGHT_WINDOW || d.phase == DarkRoomGuardPhase.CANCELLED_COOLDOWN) &&
                    d.effectiveLux != null && d.effectiveLux <= cfg.enterLux -> IDLE_DARK_POLL_MS
                else -> null
            }
            if (nextDelay != null) scheduleNextTickLocked(nextDelay) else cancelTickerLocked()
            d
        }

        if (decision.phase == DarkRoomGuardPhase.WARNING) {
            DarkRoomEnforcementHelper.postWarningNotification(
                appContext, decision.warningRemainingMs, decision.effectiveLux, decision.triggerPackage,
                DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext), decision.enteredWarningNow
            )
        } else {
            DarkRoomEnforcementHelper.cancelWarningNotification(appContext)
        }
        if (decision.clearedByLightNow) {
            DarkRoomGuardStore.recordCalibrationOutcome(
                appContext, DarkRoomOutcomeEvent(nowWall, DarkRoomOutcomeType.CLEARED_BY_LIGHT, decision.effectiveLux ?: cfg.exitLux, cfg.dwellSeconds, decision.triggerPackage ?: "unknown")
            )
        }
        if (decision.shouldEnforceNow) {
            triggerCount += 1
            Log.i(TAG, "Dark-Room ENFORCED at lux=${decision.effectiveLux ?: -1f} in ${decision.triggerPackage} (triggerCount=$triggerCount)")
            DarkRoomEnforcementHelper.enforceGrayscaleOneHourLock(appContext)
            DarkRoomEnforcementHelper.enforceDistractionSuspension15mIfEnabled(appContext, cfg.monitoredPackages)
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
