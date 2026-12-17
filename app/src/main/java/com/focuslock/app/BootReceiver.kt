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
        private const val SHIELD_TAG = "FocusLock"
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

        val shouldEvaluateBootShield = action == Intent.ACTION_BOOT_COMPLETED
        if (!hasPermission && !shouldEvaluateBootShield) return

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                withTimeout(BOOT_WORK_TIMEOUT_MS) {
                    if (hasPermission) {
                        try {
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
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to start watchdog from $action", e)
                        }
                    }

                    if (shouldEvaluateBootShield) {
                        maybeLaunchBootShield(appContext)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "BootReceiver work timed out or failed for $action", e)
            } finally {
                pendingResult.finish()
                scope.cancel()
            }
        }
    }

    private fun maybeLaunchBootShield(appContext: Context) {
        try {
            if (!WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)) {
                Log.i(SHIELD_TAG, "BootReceiver: Boot Shield disabled; skipping launch")
                return
            }
            if (!WatchdogPreferences.isUserUnlocked(appContext)) {
                Log.w(SHIELD_TAG, "BootReceiver: user not unlocked yet; skipping Boot Shield")
                return
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                Log.w(SHIELD_TAG, "BootReceiver: not Device Owner; skipping Boot Shield")
                return
            }
            val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val lastShieldedBootCount = WatchdogPreferences.getLastShieldedBootCountDirectBoot(appContext)
            if (currentBootCount == WatchdogPreferences.BOOT_COUNT_UNSET) {
                Log.w(SHIELD_TAG, "BootReceiver: BOOT_COUNT unavailable; skipping Boot Shield")
                return
            }
            if (currentBootCount == lastShieldedBootCount) {
                Log.i(
                    SHIELD_TAG,
                    "BootReceiver: Boot Shield already ran for bootCount=$currentBootCount; skipping"
                )
                return
            }

            val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(MainActivity.EXTRA_BOOT_SHIELD_TRIGGER, true)
            }
            Log.i(
                SHIELD_TAG,
                "BootReceiver: launching MainActivity for Boot Shield (bootCount=$currentBootCount, last=$lastShieldedBootCount)"
            )
            appContext.startActivity(launchIntent)
        } catch (e: Exception) {
            Log.e(SHIELD_TAG, "BootReceiver: failed to launch Boot Shield", e)
        }
    }
}
