package com.focuslock.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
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

        internal fun maybeLaunchBootShield(context: Context, triggerSource: String) {
            val appContext = context.applicationContext
            try {
                if (!WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)) {
                    Log.i(SHIELD_TAG, "BootShield [$triggerSource]: disabled; skipping launch")
                    return
                }
                if (!WatchdogPreferences.isUserUnlocked(appContext)) {
                    Log.w(SHIELD_TAG, "BootShield [$triggerSource]: user not unlocked yet; skipping")
                    return
                }
                if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                    Log.w(SHIELD_TAG, "BootShield [$triggerSource]: not Device Owner; skipping")
                    return
                }
                val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
                val lastShieldedBootCount = WatchdogPreferences.getLastShieldedBootCountDirectBoot(appContext)
                if (currentBootCount == WatchdogPreferences.BOOT_COUNT_UNSET) {
                    Log.w(SHIELD_TAG, "BootShield [$triggerSource]: BOOT_COUNT unavailable; skipping")
                    return
                }
                if (currentBootCount == lastShieldedBootCount) {
                    Log.i(
                        SHIELD_TAG,
                        "BootShield [$triggerSource]: already ran for bootCount=$currentBootCount; skipping"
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
                    "BootShield [$triggerSource]: launching MainActivity (bootCount=$currentBootCount, last=$lastShieldedBootCount, elapsedMs=${SystemClock.elapsedRealtime()})"
                )
                appContext.startActivity(launchIntent)
            } catch (e: Exception) {
                Log.e(SHIELD_TAG, "BootShield [$triggerSource]: failed to launch MainActivity", e)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isTimeOrZoneChange =
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        val isBootOrUpdate =
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED

        if (!isBootOrUpdate && !isTimeOrZoneChange) {
            return
        }

        val appContext = context.applicationContext
        val hasPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

        val shouldEvaluateBootShield = action == Intent.ACTION_BOOT_COMPLETED
        val isLockedBoot = action == Intent.ACTION_LOCKED_BOOT_COMPLETED

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                withTimeout(BOOT_WORK_TIMEOUT_MS) {
                    try {
                        ScheduleManager.reconcileAndScheduleNext(appContext, action)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to reconcile schedule from $action", e)
                    }

                    if (isTimeOrZoneChange) {
                        return@withTimeout
                    }

                    if (!hasPermission && !shouldEvaluateBootShield && !isLockedBoot) {
                        return@withTimeout
                    }

                    var shouldStartWatchdog = false
                    if (hasPermission) {
                        try {
                            if (
                                !isLockedBoot &&
                                WatchdogPreferences.isUserUnlocked(appContext)
                            ) {
                                WatchdogPreferences.migrateLegacyIfNeeded(appContext)
                            }
                            val guarded = WatchdogPreferences.getGuardedServicesDirectBoot(appContext)
                            if (guarded.isNotEmpty()) {
                                shouldStartWatchdog = true
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to prepare watchdog from $action", e)
                        }
                    }

                    if (!shouldStartWatchdog && isLockedBoot) {
                        val bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
                        if (bootShieldEnabled) {
                            shouldStartWatchdog = true
                            Log.i(
                                SHIELD_TAG,
                                "BootReceiver [$action]: starting AccessibilityWatchdogService to arm ACTION_USER_UNLOCKED for Boot Shield"
                            )
                        }
                    }

                    if (shouldStartWatchdog) {
                        try {
                            val serviceIntent = Intent(
                                appContext,
                                AccessibilityWatchdogService::class.java
                            ).apply {
                                putExtra(AccessibilityWatchdogService.EXTRA_TRIGGER_ACTION, action)
                            }
                            ContextCompat.startForegroundService(appContext, serviceIntent)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to start watchdog from $action", e)
                        }
                    }

                    // Keep ACTION_BOOT_COMPLETED as fallback; never call startActivity on LOCKED_BOOT_COMPLETED or MY_PACKAGE_REPLACED
                    if (shouldEvaluateBootShield) {
                        maybeLaunchBootShield(appContext, "ACTION_BOOT_COMPLETED")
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
}
