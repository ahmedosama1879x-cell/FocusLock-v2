package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.focuslock.app.domain.PlayStoreLockMath
import com.focuslock.app.domain.PlayStoreLockMath.PlayStoreEnforcementPlan
import com.focuslock.app.domain.shield.ShieldUnionGuard
import java.time.ZonedDateTime

data class PlayStoreLockUiState(
    val isLocked: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val autoUpdateWindowEnabled: Boolean = true,
    val isInAutoUpdateWindow: Boolean = false
)

/**
 * Single source of truth for OS-level Play Store & Install Lock (M20.3a).
 *
 * Invariants:
 * - Uses `dpm.setApplicationHidden` on `com.android.vending` (AOSP rejects `setPackagesSuspended`).
 * - NEVER touches `com.google.android.gms`.
 * - Always checks `isApplicationHidden` before calling `setApplicationHidden`.
 * - Never reveals or logs the hidden weekly auto-update weekday or scheduled timestamp.
 */
object PlayStoreLockManager {
    private const val TAG = "FocusLockPlayStore"

    const val ACTION_PLAY_UPDATE_WINDOW_START = "com.focuslock.app.action.PLAY_UPDATE_WINDOW_START"
    const val ACTION_PLAY_UPDATE_WINDOW_END = "com.focuslock.app.action.PLAY_UPDATE_WINDOW_END"

    private const val REQUEST_CODE_WINDOW_START = 4111
    private const val REQUEST_CODE_WINDOW_END = 4112
    private const val PLAY_PACKAGE = PlayStoreLockMath.PLAY_STORE_PACKAGE

    private val reconcileLock = Any()

    fun getUiState(context: Context): PlayStoreLockUiState {
        val c = context.applicationContext
        val locked = isLockArmed(c)
        val coreArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(c)
        val storeState = PlayUpdateWindowStore.readOrCreate(c)
        val nowMs = System.currentTimeMillis()
        val inWindow = locked && storeState.autoUpdateWindowEnabled &&
            PlayStoreLockMath.isWindowActive(nowMs, storeState.windowActiveUntilEpochMs)
        return PlayStoreLockUiState(
            isLocked = locked,
            isCoreTimerArmed = coreArmed,
            autoUpdateWindowEnabled = storeState.autoUpdateWindowEnabled,
            isInAutoUpdateWindow = inWindow
        )
    }

    fun isLockArmed(context: Context): Boolean =
        WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            context.applicationContext,
            CooldownManager.LOCK_KEY_PLAY_STORE
        )

    fun setAutoUpdateWindowEnabled(context: Context, enabled: Boolean): String {
        val c = context.applicationContext
        PlayUpdateWindowStore.setAutoUpdateWindowEnabled(c, enabled)
        reconcile(c)
        return if (enabled) {
            "Weekly auto-update window enabled."
        } else {
            "Weekly auto-update window disabled."
        }
    }

    fun onUpdateWindowStartAlarm(context: Context) {
        reconcileInternal(context.applicationContext, triggeredByStartAlarm = true)
    }

    fun onUpdateWindowEndAlarm(context: Context) {
        val c = context.applicationContext
        PlayUpdateWindowStore.clearActiveWindow(c)
        reconcileInternal(c, triggeredByStartAlarm = false)
    }

    fun reconcile(context: Context): String =
        reconcileInternal(context.applicationContext, triggeredByStartAlarm = false)

    fun emergencyClearAll(context: Context) = synchronized(reconcileLock) {
        val c = context.applicationContext
        clearLegacyInstallLockFlags(c)
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_PLAY_STORE, false)
        PlayUpdateWindowStore.clearActiveWindow(c)
        cancelAlarm(c, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START)
        cancelAlarm(c, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END)
        applyPlan(c, PlayStoreLockMath.enforcementPlan(lockArmed = false, inAutoUpdateWindow = false))
    }

    private fun reconcileInternal(context: Context, triggeredByStartAlarm: Boolean): String =
        synchronized(reconcileLock) {
            migrateAndClearLegacyInstallLock(context)
            val locked = isLockArmed(context)
            if (!locked) {
                PlayUpdateWindowStore.clearActiveWindow(context)
                cancelAlarm(context, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START)
                cancelAlarm(context, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END)
                val plan = PlayStoreLockMath.enforcementPlan(lockArmed = false, inAutoUpdateWindow = false)
                applyPlan(context, plan)
                return "Play Store & Install Lock OFF."
            }

            val current = PlayUpdateWindowStore.readOrCreate(context)
            val now = ZonedDateTime.now()
            val online = isValidatedInternetConnected(context)
            val eval = PlayStoreLockMath.evaluateWindow(current, now, online, triggeredByStartAlarm)
            if (eval.stateChanged) {
                PlayUpdateWindowStore.write(context, eval.updatedState)
            }

            syncAlarm(context, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START, eval.nextStartAlarmEpochMs)
            syncAlarm(context, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END, eval.nextEndAlarmEpochMs)

            val nowMs = now.toInstant().toEpochMilli()
            val inWindow = eval.updatedState.autoUpdateWindowEnabled &&
                PlayStoreLockMath.isWindowActive(nowMs, eval.updatedState.windowActiveUntilEpochMs)
            val plan = PlayStoreLockMath.enforcementPlan(lockArmed = true, inAutoUpdateWindow = inWindow)
            applyPlan(context, plan)

            return if (inWindow) {
                "Play Store auto-update window active (sideloading remains blocked)."
            } else {
                "Play Store & Install Lock enforced."
            }
        }

    private fun migrateAndClearLegacyInstallLock(context: Context) {
        val legacyPref = WatchdogPreferences.isInstallLockEnabledDirectBoot(context)
        val legacyCard = WatchdogPreferences.isShieldCardLockArmedDirectBoot(context, CooldownManager.LOCK_KEY_INSTALL)
        if (!legacyPref && !legacyCard) return
        if (!isLockArmed(context)) {
            WatchdogPreferences.setShieldCardLockArmedDirectBoot(context, CooldownManager.LOCK_KEY_PLAY_STORE, true)
        }
        clearLegacyInstallLockFlags(context)
    }

    private fun clearLegacyInstallLockFlags(context: Context) {
        WatchdogPreferences.setInstallLockEnabledDirectBoot(context, false)
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(context, CooldownManager.LOCK_KEY_INSTALL, false)
    }

    private fun applyPlan(context: Context, plan: PlayStoreEnforcementPlan) {
        if (!AppSuspensionManager.isDeviceOwner(context)) return
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
        val admin = AppSuspensionManager.getAdminComponent(context)

        applyPlayStoreHiddenState(dpm, admin, plan.hidePlayStore)
        applyInstallRestrictions(context, dpm, admin, plan)
    }

    private fun applyPlayStoreHiddenState(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        shouldHide: Boolean
    ) {
        runCatching {
            val currentlyHidden = runCatching {
                dpm.isApplicationHidden(admin, PLAY_PACKAGE)
            }.getOrDefault(!shouldHide)
            if (currentlyHidden == shouldHide) return
            val applied = dpm.setApplicationHidden(admin, PLAY_PACKAGE, shouldHide)
            if (!applied) {
                Log.w(TAG, "setApplicationHidden(hidden=$shouldHide) returned false")
            }
        }.onFailure { err ->
            Log.w(TAG, "Play Store hidden state update failed", err)
        }
    }

    private fun applyInstallRestrictions(
        context: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        plan: PlayStoreEnforcementPlan
    ) {
        val unknownSourcesLock = WatchdogPreferences.isUnknownSourcesLockEnabledDirectBoot(context) ||
            WatchdogPreferences.isShieldCardLockArmedDirectBoot(context, CooldownManager.LOCK_KEY_UNKNOWN_SOURCES)

        runCatching {
            if (plan.disallowInstallApps) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            }

            if (plan.disallowUnknownSources) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
                }
            } else if (ShieldUnionGuard.canClear(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false, false, unknownSourcesLock)) {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Install restriction update failed", err)
        }
    }

    private fun isValidatedInternetConnected(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun syncAlarm(context: Context, action: String, requestCode: Int, triggerAtEpochMs: Long?) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildPendingIntent(context, action, requestCode)
        am.cancel(pi)
        if (triggerAtEpochMs == null || triggerAtEpochMs <= 0L) return

        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact && runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pi)
            }.isSuccess
        ) {
            Log.i(TAG, "Play update window alarm synced")
            return
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pi)
            Log.i(TAG, "Play update window fallback alarm synced")
        }.onFailure {
            Log.w(TAG, "Play update window alarm sync failed", it)
        }
    }

    private fun cancelAlarm(context: Context, action: String, requestCode: Int) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(buildPendingIntent(context, action, requestCode))
    }

    private fun buildPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
