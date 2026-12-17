package com.focuslock.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AccessibilityWatchdogService : Service() {

    companion object {
        private const val TAG = "FocusLockWatchdog"
        private const val CHANNEL_ID = "focuslock_watchdog"
        private const val NOTIFICATION_ID = 101
        const val EXTRA_TRIGGER_ACTION = "com.focuslock.app.EXTRA_TRIGGER_ACTION"

        private const val RAPID_WRITE_WINDOW_MS = 3_000L
        private const val RAPID_WRITE_THRESHOLD = 5
        private const val RAPID_WRITE_COOLDOWN_MS = 1_000L

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enforceSignals = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var guardedTargets: Set<ComponentName> = emptySet()

    private var isForegroundInitialized = false
    private var accessibilityObserver: ContentObserver? = null
    private var userUnlockedReceiver: BroadcastReceiver? = null
    private var postBootBurstJob: Job? = null

    private var writeWindowStartMs = 0L
    private var writesInWindow = 0

    override fun onCreate() {
        super.onCreate()

        if (!startForegroundSafely()) {
            stopSelf()
            return
        }

        isForegroundInitialized = true
        _isRunning.value = true

        // Single serialized background worker: zero main-thread IPC and zero lock contention
        serviceScope.launch {
            for (signal in enforceSignals) {
                enforceAccessibilityEnabled()
            }
        }

        // Seed immediately from fast Device-Protected Storage before waiting on Flow start
        serviceScope.launch {
            val initial = WatchdogPreferences.getGuardedServicesDirectBoot(applicationContext)
            if (initial.isNotEmpty()) {
                guardedTargets = initial
                    .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
                    .toSet()
                enforceSignals.trySend(Unit)
            }

            WatchdogPreferences.guardedServicesFlow(applicationContext).collect { savedStrings ->
                guardedTargets = savedStrings
                    .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
                    .toSet()
                enforceSignals.trySend(Unit)
            }
        }

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                enforceSignals.trySend(Unit)
            }
        }
        accessibilityObserver = observer

        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            observer
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
            false,
            observer
        )

        if (!WatchdogPreferences.isUserUnlocked(applicationContext)) {
            registerUserUnlockedReceiver()
        } else {
            BootReceiver.maybeLaunchBootShield(this, "SERVICE_START_UNLOCKED")
        }
    }

    private fun registerUserUnlockedReceiver() {
        if (userUnlockedReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_USER_UNLOCKED) return
                handleUserUnlocked(triggerSource = "ACTION_USER_UNLOCKED")
            }
        }
        userUnlockedReceiver = receiver
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(Intent.ACTION_USER_UNLOCKED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Eliminate race if the user unlocked right between the check and registerReceiver
        if (WatchdogPreferences.isUserUnlocked(applicationContext)) {
            handleUserUnlocked(triggerSource = "SERVICE_START_UNLOCKED")
        }
    }

    private fun handleUserUnlocked(triggerSource: String) {
        if (userUnlockedReceiver == null) return
        unregisterUserUnlockedReceiver()
        BootReceiver.maybeLaunchBootShield(this, triggerSource)
        serviceScope.launch {
            WatchdogPreferences.migrateLegacyIfNeeded(applicationContext)
            enforceSignals.trySend(Unit)
        }
        schedulePostBootBurst()
    }

    private fun unregisterUserUnlockedReceiver() {
        userUnlockedReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
        }
        userUnlockedReceiver = null
    }

    private fun schedulePostBootBurst() {
        postBootBurstJob?.cancel()
        postBootBurstJob = serviceScope.launch {
            // Re-verify across Samsung One UI's post-unlock AccessibilityManager reconciliation window
            val delaysMs = longArrayOf(1_500L, 2_500L, 5_000L)
            for (waitMs in delaysMs) {
                delay(waitMs)
                enforceSignals.trySend(Unit)
            }
        }
    }

    private fun isServiceInstalled(target: ComponentName): Boolean {
        val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getServiceInfo(
                    target,
                    PackageManager.ComponentInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getServiceInfo(target, flags)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            true
        }
    }

    private suspend fun enforceAccessibilityEnabled() {
        val targets = guardedTargets
        if (targets.isEmpty()) return

        val activeTargets = targets.filter { isServiceInstalled(it) }
        if (activeTargets.isEmpty()) return

        try {
            val currentRaw = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()

            val existingComponents = currentRaw
                .split(":")
                .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
                .toMutableSet()

            var needsServiceUpdate = false
            for (target in activeTargets) {
                if (!existingComponents.contains(target)) {
                    existingComponents.add(target)
                    needsServiceUpdate = true
                }
            }

            val isMasterEnabled = Settings.Secure.getInt(
                contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1

            if (!needsServiceUpdate && isMasterEnabled) return

            if (needsServiceUpdate) {
                val updatedValue = existingComponents.joinToString(":") { it.flattenToString() }
                Settings.Secure.putString(
                    contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updatedValue
                )
            }

            if (needsServiceUpdate || !isMasterEnabled) {
                Settings.Secure.putInt(
                    contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
            }

            // Instant reaction for normal tampering; pause briefly after writing only if OS fights in a loop
            val now = SystemClock.elapsedRealtime()
            if (now - writeWindowStartMs > RAPID_WRITE_WINDOW_MS) {
                writeWindowStartMs = now
                writesInWindow = 0
            }
            writesInWindow++
            if (writesInWindow > RAPID_WRITE_THRESHOLD) {
                delay(RAPID_WRITE_COOLDOWN_MS)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing WRITE_SECURE_SETTINGS permission. Grant via ADB.", e)
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error enforcing accessibility settings", e)
        }
    }

    private fun startForegroundSafely(): Boolean {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "FocusLock Watchdog",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FocusLock Active")
            .setContentText("Guarding selected Accessibility services")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to enter foreground mode", e)
                false
            }
        }

        val preferSystemExempted = runCatching {
            AppSuspensionManager.isDeviceOwner(applicationContext)
        }.getOrDefault(false)

        if (preferSystemExempted) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                )
                return true
            } catch (e: Exception) {
                Log.w(TAG, "systemExempted FGS failed; falling back to specialUse", e)
            }
        }

        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter specialUse foreground mode", e)
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isForegroundInitialized) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForegroundSafely()
        enforceSignals.trySend(Unit)

        val triggerAction = intent?.getStringExtra(EXTRA_TRIGGER_ACTION)
        if (
            triggerAction == Intent.ACTION_BOOT_COMPLETED ||
            triggerAction == Intent.ACTION_MY_PACKAGE_REPLACED ||
            (triggerAction == Intent.ACTION_LOCKED_BOOT_COMPLETED &&
                WatchdogPreferences.isUserUnlocked(applicationContext))
        ) {
            schedulePostBootBurst()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        unregisterUserUnlockedReceiver()
        accessibilityObserver?.let { contentResolver.unregisterContentObserver(it) }
        accessibilityObserver = null
        postBootBurstJob?.cancel()
        postBootBurstJob = null
        enforceSignals.close()
        serviceScope.cancel()
        isForegroundInitialized = false
        _isRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
