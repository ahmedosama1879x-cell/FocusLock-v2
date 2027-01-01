package com.focuslock.app

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.focuslock.app.domain.DigitalDetoxMath
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Custom Notification Mute listener for Digital Detox Mode.
 *
 * - Acts ONLY when [DigitalDetoxManager] has an active session (`endTimeMs > nowMs`) AND
 *   `muteNotificationsEnabled == true`.
 * - Always exempts `com.focuslock.app`, Dialer/Telecom/InCallUI/Phone, Clock/Alarms, and
 *   ongoing critical system calls/alarms.
 * - Cancels notifications from all other non-allowlisted packages and increments the session's
 *   `mutedNotificationCount`. Stops immediately at `00:00` with zero manual action.
 */
class DetoxNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "FocusLockDetoxNotif"
        private const val SETTINGS_KEY_ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"

        private val reconcileInFlight = AtomicBoolean(false)
        private val backgroundExecutor = Executors.newSingleThreadExecutor()

        fun componentName(context: Context): ComponentName =
            ComponentName(
                context.applicationContext.packageName,
                DetoxNotificationListenerService::class.java.name
            )

        /**
         * Checks whether FocusLock's [DetoxNotificationListenerService] has Notification Access granted.
         * Uses `NotificationManager.isNotificationListenerAccessGranted` (API 27+) with
         * `Settings.Secure` (`enabled_notification_listeners`) verification fallback.
         */
        fun isNotificationListenerEnabled(context: Context): Boolean {
            val appContext = context.applicationContext
            val target = componentName(appContext)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val nmGranted = runCatching {
                    appContext.getSystemService(NotificationManager::class.java)
                        ?.isNotificationListenerAccessGranted(target) == true
                }.getOrDefault(false)
                if (nmGranted) return true
            }
            return runCatching {
                val raw = Settings.Secure.getString(
                    appContext.contentResolver,
                    SETTINGS_KEY_ENABLED_NOTIFICATION_LISTENERS
                ).orEmpty()
                raw.split(":").any { entry ->
                    ComponentName.unflattenFromString(entry.trim()) == target
                }
            }.getOrDefault(false)
        }

        fun buildNotificationAccessSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }

    @Volatile
    private var cachedDynamicExemptPackages: Set<String> = DigitalDetoxMath.ALWAYS_EXEMPT_NOTIFICATION_PACKAGES

    override fun onListenerConnected() {
        super.onListenerConnected()
        refreshDynamicExemptPackages()
        Log.i(TAG, "DetoxNotificationListenerService connected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val appContext = applicationContext
        val nowMs = System.currentTimeMillis()
        val state = DigitalDetoxManager.getSessionState(appContext)
        if (!state.active) return

        if (state.endTimeMs <= nowMs) {
            triggerExpiredReconcileAsync(appContext)
            return
        }
        if (!state.muteNotificationsEnabled) return

        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return

        val category = sbn.notification?.category
        val isCriticalCategory = category == Notification.CATEGORY_CALL || category == Notification.CATEGORY_ALARM
        val isCriticalOngoing = isCriticalCategory || (
            sbn.isOngoing && (
                pkg == "android" ||
                    pkg == "com.android.systemui" ||
                    pkg in cachedDynamicExemptPackages ||
                    category == Notification.CATEGORY_NAVIGATION ||
                    category == Notification.CATEGORY_SYSTEM
                )
            )

        val shouldMute = DigitalDetoxMath.shouldMuteNotification(
            detoxActive = true,
            muteEnabled = true,
            pkg = pkg,
            allowedNotificationPackages = state.allowedNotificationPackages,
            alwaysExemptPackages = cachedDynamicExemptPackages,
            isCriticalOngoing = isCriticalOngoing
        )
        if (!shouldMute) return

        val key = sbn.key ?: return
        runCatching {
            cancelNotification(key)
            DigitalDetoxManager.recordMutedNotification(appContext, nowMs)
        }.onFailure { err ->
            Log.w(TAG, "Failed muting notification from $pkg", err)
        }
    }

    private fun refreshDynamicExemptPackages() {
        val dynamic = runCatching {
            DigitalDetoxMath.ALWAYS_EXEMPT_NOTIFICATION_PACKAGES +
                DigitalDetoxStore.collectDynamicCallAndAlarmPackages(applicationContext)
        }.getOrDefault(DigitalDetoxMath.ALWAYS_EXEMPT_NOTIFICATION_PACKAGES)
        cachedDynamicExemptPackages = dynamic
    }

    private fun triggerExpiredReconcileAsync(appContext: Context) {
        if (!reconcileInFlight.compareAndSet(false, true)) return
        runCatching {
            backgroundExecutor.execute {
                try {
                    DigitalDetoxManager.reconcile(appContext)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed reconciling expired Detox session from NotificationListener", e)
                } finally {
                    reconcileInFlight.set(false)
                }
            }
        }.onFailure { reconcileInFlight.set(false) }
    }
}
