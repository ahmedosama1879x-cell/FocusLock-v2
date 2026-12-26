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
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.DarkRoomLuxConfig
import com.focuslock.app.domain.DarkRoomLuxPhase
import com.focuslock.app.domain.DarkRoomLuxState
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import java.util.concurrent.Executors

data class DarkRoomGuardStatus(
    val isArmed: Boolean = false,
    val isCardLockArmed: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val isEffectivelyLocked: Boolean = false,
    val hasLightSensor: Boolean = false,
    val sensorRegistered: Boolean = false,
    val phase: DarkRoomLuxPhase = DarkRoomLuxPhase.DISARMED,
    val lastSeenLux: Float? = null,
    val dwellRemainingMs: Long = 0L,
    val enterLux: Float = DarkRoomGuardMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomGuardMath.DEFAULT_EXIT_LUX,
    val triggerCount: Int = 0
)

data class DarkRoomGuardToggleResult(
    val success: Boolean,
    val status: DarkRoomGuardStatus,
    val message: String
)

/**
 * Calibrated Galaxy A14 (`STK33512`) Dark-Room Guard runtime manager.
 * Registers `Sensor.TYPE_LIGHT` ONLY while armed AND screen is ON; unregisters on `ACTION_SCREEN_OFF`.
 */
object DarkRoomGuardManager {

    const val TAG = "FocusLockDarkRoom"
    private const val DWELL_TICK_INTERVAL_MS = 1_000L

    private val config = DarkRoomLuxConfig()
    private val stateLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val actionExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var appContextRef: Context? = null
    @Volatile private var luxState: DarkRoomLuxState = DarkRoomLuxState()
    @Volatile private var lastDwellRemainingMs: Long = 0L
    @Volatile private var sensorRegistered: Boolean = false
    @Volatile private var receiverRegistered: Boolean = false
    @Volatile private var triggerCount: Int = 0

    private val lightSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val rawLux = event?.values?.firstOrNull() ?: return
            val ctx = appContextRef ?: return
            evaluateAndAct(ctx, freshLux = rawLux)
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
                        cancelDwellTickerLocked()
                        val decision = DarkRoomGuardMath.evaluateTick(
                            luxState, SystemClock.elapsedRealtime(), null, false,
                            WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(ctx), config
                        )
                        luxState = decision.nextState
                        lastDwellRemainingMs = 0L
                    }
                    Log.d(TAG, "ACTION_SCREEN_OFF: unregistered TYPE_LIGHT sensor")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> syncLifecycle(ctx)
            }
        }
    }

    private val dwellTickRunnable = object : Runnable {
        override fun run() {
            val ctx = appContextRef ?: return
            if (evaluateAndAct(ctx, freshLux = null)) {
                mainHandler.postDelayed(this, DWELL_TICK_INTERVAL_MS)
            }
        }
    }

    fun getStatus(context: Context): DarkRoomGuardStatus {
        val appContext = context.applicationContext
        val armed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
        val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
        val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val hasSensor = runCatching {
            (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_LIGHT) != null
        }.getOrDefault(false)
        val st = luxState
        return DarkRoomGuardStatus(
            isArmed = armed,
            isCardLockArmed = cardLockArmed,
            isCoreTimerArmed = coreTimerArmed,
            isEffectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(cardLockArmed, coreTimerArmed),
            hasLightSensor = hasSensor,
            sensorRegistered = sensorRegistered,
            phase = if (armed) st.phase else DarkRoomLuxPhase.DISARMED,
            lastSeenLux = if (armed) st.lastSeenLux else null,
            dwellRemainingMs = if (armed && st.phase == DarkRoomLuxPhase.DWELLING) lastDwellRemainingMs else 0L,
            enterLux = config.enterLux,
            exitLux = config.exitLux,
            triggerCount = triggerCount
        )
    }

    fun setArmed(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): DarkRoomGuardToggleResult {
        val appContext = context.applicationContext
        synchronized(stateLock) {
            appContextRef = appContext
            val currentlyArmed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val decision = DarkRoomGuardMath.evaluateArmedToggle(currentlyArmed, enabled, cardLockArmed, coreTimerArmed, forceEmergencyClear)
            if (decision == ShieldMutationDecision.REJECT_LOCKED) {
                val reason = ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)
                return DarkRoomGuardToggleResult(false, getStatus(appContext), "Dark-Room Guard is LOCKED ON ($reason).")
            }
            WatchdogPreferences.setDarkRoomGuardEnabledDirectBoot(appContext, enabled)
            if (enabled) {
                registerScreenReceiverLocked(appContext)
                if (isScreenInteractive(appContext)) {
                    registerLightSensorLocked(appContext)
                    val tick = DarkRoomGuardMath.evaluateTick(luxState, SystemClock.elapsedRealtime(), null, true, true, config)
                    luxState = tick.nextState
                    lastDwellRemainingMs = tick.dwellRemainingMs
                } else {
                    unregisterLightSensorLocked(appContext)
                    luxState = DarkRoomLuxState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomLuxPhase.SCREEN_OFF)
                    lastDwellRemainingMs = 0L
                }
                Log.i(TAG, "Dark-Room Guard ARMED (enter=${config.enterLux} lx, exit=${config.exitLux} lx)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard armed (enter ${config.enterLux} lx / exit ${config.exitLux} lx).")
            } else {
                unregisterLightSensorLocked(appContext)
                unregisterScreenReceiverLocked(appContext)
                cancelDwellTickerLocked()
                luxState = DarkRoomLuxState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomLuxPhase.DISARMED)
                lastDwellRemainingMs = 0L
                Log.i(TAG, "Dark-Room Guard DISARMED (emergency=$forceEmergencyClear)")
                return DarkRoomGuardToggleResult(true, getStatus(appContext), "Dark-Room Guard disarmed.")
            }
        }
    }

    fun syncLifecycle(context: Context) {
        val appContext = context.applicationContext
        synchronized(stateLock) {
            appContextRef = appContext
            if (!WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)) {
                unregisterLightSensorLocked(appContext)
                unregisterScreenReceiverLocked(appContext)
                cancelDwellTickerLocked()
                luxState = DarkRoomLuxState(phase = DarkRoomLuxPhase.DISARMED)
                lastDwellRemainingMs = 0L
                return
            }
            registerScreenReceiverLocked(appContext)
            if (isScreenInteractive(appContext)) {
                registerLightSensorLocked(appContext)
            } else {
                unregisterLightSensorLocked(appContext)
                cancelDwellTickerLocked()
                luxState = DarkRoomLuxState(lastTickMs = SystemClock.elapsedRealtime(), phase = DarkRoomLuxPhase.SCREEN_OFF)
                lastDwellRemainingMs = 0L
            }
        }
    }

    private fun evaluateAndAct(appContext: Context, freshLux: Float?): Boolean {
        val enteredGuardNow: Boolean
        val effectiveLux: Float?
        val shouldContinueDwell: Boolean

        synchronized(stateLock) {
            val armed = WatchdogPreferences.isDarkRoomGuardEnabledDirectBoot(appContext)
            val screenOn = isScreenInteractive(appContext)
            if (!armed || !screenOn) {
                unregisterLightSensorLocked(appContext)
                cancelDwellTickerLocked()
            }
            val decision = DarkRoomGuardMath.evaluateTick(luxState, SystemClock.elapsedRealtime(), freshLux, screenOn, armed, config)
            luxState = decision.nextState
            lastDwellRemainingMs = decision.dwellRemainingMs
            enteredGuardNow = decision.enteredGuardNow
            effectiveLux = decision.effectiveLux
            shouldContinueDwell = armed && screenOn && decision.phase == DarkRoomLuxPhase.DWELLING

            if (shouldContinueDwell && freshLux != null) {
                mainHandler.removeCallbacks(dwellTickRunnable)
                mainHandler.postDelayed(dwellTickRunnable, DWELL_TICK_INTERVAL_MS)
            } else if (!shouldContinueDwell) {
                cancelDwellTickerLocked()
            }
            Unit
        }

        if (enteredGuardNow) {
            triggerCount += 1
            Log.i(TAG, "Dark-room triggered at lux=${effectiveLux ?: -1f} (triggerCount=$triggerCount); enabling Greyscale")
            actionExecutor.execute {
                runCatching { ZenRuleManager.setGrayscaleEnabled(appContext, enabled = true) }
                    .onFailure { Log.w(TAG, "Dark-room Greyscale trigger failed", it) }
            }
        }
        return shouldContinueDwell
    }

    private fun registerLightSensorLocked(appContext: Context) {
        if (sensorRegistered) return
        val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        sensorRegistered = runCatching { sm.registerListener(lightSensorListener, sensor, SensorManager.SENSOR_DELAY_NORMAL) }.getOrDefault(false)
        if (sensorRegistered) Log.d(TAG, "Registered TYPE_LIGHT sensor (${sensor.name})")
    }

    private fun unregisterLightSensorLocked(appContext: Context) {
        if (!sensorRegistered) return
        runCatching { (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(lightSensorListener) }
        sensorRegistered = false
    }

    private fun registerScreenReceiverLocked(appContext: Context) {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(screenReceiver, filter)
            }
            receiverRegistered = true
        }.onFailure { Log.w(TAG, "Failed registering screen receiver for Dark-Room Guard", it) }
    }

    private fun unregisterScreenReceiverLocked(appContext: Context) {
        if (!receiverRegistered) return
        runCatching { appContext.unregisterReceiver(screenReceiver) }
        receiverRegistered = false
    }

    private fun cancelDwellTickerLocked() {
        mainHandler.removeCallbacks(dwellTickRunnable)
    }

    private fun isScreenInteractive(appContext: Context): Boolean = runCatching {
        (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
    }.getOrDefault(true)
}
