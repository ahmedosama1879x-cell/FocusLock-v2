package com.focuslock.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "FocusLockBoot"
        private const val BOOT_WORK_TIMEOUT_MS = 7_000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val appContext = context.applicationContext
        val hasPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) return

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                withTimeout(BOOT_WORK_TIMEOUT_MS) {
                    if (
                        action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
                        WatchdogPreferences.isUserUnlocked(appContext)
                    ) {
                        WatchdogPreferences.migrateLegacyIfNeeded(appContext)
                    }
                    val guarded = WatchdogPreferences.getGuardedServicesDirectBoot(appContext)
                    if (guarded.isNotEmpty()) {
                        val serviceIntent = Intent(
                            appContext,
                            AccessibilityWatchdogService::class.java
                        ).apply {
                            putExtra(AccessibilityWatchdogService.EXTRA_TRIGGER_ACTION, action)
                        }
                        ContextCompat.startForegroundService(appContext, serviceIntent)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start watchdog from $action", e)
            } finally {
                pendingResult.finish()
                scope.cancel()
            }
        }
    }
}
