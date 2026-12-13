package com.focuslock.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AccessibilityWatchdogService : Service() {

    companion object {
        private const val TAG = "FocusLockWatchdog"
        private const val CHANNEL_ID = "focuslock_watchdog"
        private const val NOTIFICATION_ID = 101

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enforceLock = Any()

    @Volatile
    private var guardedTargets: Set<ComponentName> = emptySet()

    @Volatile
    private var isEnforcing = false

    private var accessibilityObserver: ContentObserver? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundSafely()
        _isRunning.value = true

        // Collect selected services from DataStore and enforce immediately on changes
        serviceScope.launch {
            WatchdogPreferences.guardedServicesFlow(applicationContext).collect { savedStrings ->
                guardedTargets = savedStrings
                    .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
                    .toSet()
                enforceAccessibilityEnabled()
            }
        }

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (!isEnforcing) {
                    enforceAccessibilityEnabled()
                }
            }
        }
        accessibilityObserver = observer

        // Watch BOTH the enabled service list AND the master accessibility switch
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
    }

    private fun enforceAccessibilityEnabled() {
        val targets = guardedTargets
        if (targets.isEmpty()) return

        synchronized(enforceLock) {
            isEnforcing = true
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
                for (target in targets) {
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
            } catch (e: SecurityException) {
                Log.e(TAG, "Missing WRITE_SECURE_SETTINGS permission. Grant via ADB.", e)
            } finally {
                isEnforcing = false
            }
        }
    }

    private fun startForegroundSafely() {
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
            .build()

        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        accessibilityObserver?.let { contentResolver.unregisterContentObserver(it) }
        accessibilityObserver = null
        serviceScope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
