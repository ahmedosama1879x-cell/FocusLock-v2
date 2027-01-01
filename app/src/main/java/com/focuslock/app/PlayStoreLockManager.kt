package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.focuslock.app.domain.PlayStoreLockMath
import com.focuslock.app.domain.PlayStoreLockMath.PlayStoreEnforcementPlan
import java.net.NetworkInterface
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
        reconcileInternal(context.applicationContext, triggeredByStartAlarm = false).message

    fun reconcileDetailed(context: Context): PlayStoreLockMath.PlayStoreApplyResult =
        reconcileInternal(context.applicationContext, triggeredByStartAlarm = false)

    fun emergencyClearAll(context: Context) = synchronized(reconcileLock) {
        val c = context.applicationContext
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_PLAY_STORE, false)
        PlayUpdateWindowStore.clearActiveWindow(c)
        cancelAlarm(c, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START)
        cancelAlarm(c, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END)
        val globalInstallArmed = WatchdogPreferences.isInstallLockEnabledDirectBoot(c)
        applyPlan(
            c,
            PlayStoreLockMath.enforcementPlan(
                lockArmed = false,
                inAutoUpdateWindow = false,
                globalInstallLockArmed = globalInstallArmed
            ),
            lockArmed = false
        )
    }

    private fun reconcileInternal(
        context: Context,
        triggeredByStartAlarm: Boolean
    ): PlayStoreLockMath.PlayStoreApplyResult = synchronized(reconcileLock) {
        val locked = isLockArmed(context)
        val globalInstallArmed = WatchdogPreferences.isInstallLockEnabledDirectBoot(context)
        if (!locked) {
            PlayUpdateWindowStore.clearActiveWindow(context)
            cancelAlarm(context, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START)
            cancelAlarm(context, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END)
            val plan = PlayStoreLockMath.enforcementPlan(
                lockArmed = false,
                inAutoUpdateWindow = false,
                globalInstallLockArmed = globalInstallArmed
            )
            return applyPlan(context, plan, lockArmed = false)
        }

        val current = PlayUpdateWindowStore.readOrCreate(context)
        val now = ZonedDateTime.now()
        val online = if (triggeredByStartAlarm) isLikelyOnlineZeroPerm(context) else false
        val eval = PlayStoreLockMath.evaluateWindow(current, now, online, triggeredByStartAlarm)
        if (eval.stateChanged) {
            PlayUpdateWindowStore.write(context, eval.updatedState)
        }

        syncAlarm(context, ACTION_PLAY_UPDATE_WINDOW_START, REQUEST_CODE_WINDOW_START, eval.nextStartAlarmEpochMs)
        syncAlarm(context, ACTION_PLAY_UPDATE_WINDOW_END, REQUEST_CODE_WINDOW_END, eval.nextEndAlarmEpochMs)

        val nowMs = now.toInstant().toEpochMilli()
        val inWindow = eval.updatedState.autoUpdateWindowEnabled &&
            PlayStoreLockMath.isWindowActive(nowMs, eval.updatedState.windowActiveUntilEpochMs)
        val plan = PlayStoreLockMath.enforcementPlan(
            lockArmed = true,
            inAutoUpdateWindow = inWindow,
            globalInstallLockArmed = globalInstallArmed
        )
        return applyPlan(context, plan, lockArmed = true)
    }

    private fun applyPlan(
        context: Context,
        plan: PlayStoreEnforcementPlan,
        lockArmed: Boolean
    ): PlayStoreLockMath.PlayStoreApplyResult {
        if (!AppSuspensionManager.isDeviceOwner(context)) {
            return PlayStoreLockMath.buildApplyResult(
                lockArmed = lockArmed,
                inAutoUpdateWindow = plan.inAutoUpdateWindow,
                applied = false,
                hiddenNow = false,
                errorDetail = "Not Device Owner; cannot update Play Store hidden state."
            )
        }
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
            ?: return PlayStoreLockMath.buildApplyResult(
                lockArmed = lockArmed,
                inAutoUpdateWindow = plan.inAutoUpdateWindow,
                applied = false,
                hiddenNow = false,
                errorDetail = "DevicePolicyManager unavailable."
            )
        val admin = AppSuspensionManager.getAdminComponent(context)

        if (!plan.protectPlayStoreUserControl) {
            syncPlayStoreUserControlLock(context, dpm, admin, protect = false)
        }
        val result = applyPlayStoreHiddenState(dpm, admin, plan.hidePlayStore, lockArmed, plan.inAutoUpdateWindow)
        if (plan.protectPlayStoreUserControl) {
            syncPlayStoreUserControlLock(context, dpm, admin, protect = true)
        }
        applyTemporaryInstallAppsWindow(dpm, admin, plan)
        return result
    }

    private fun syncPlayStoreUserControlLock(
        context: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        protect: Boolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val current = dpm.getUserControlDisabledPackages(admin).orEmpty()
            val updated = PlayStoreLockMath.computeUserControlDisabledPackages(
                existing = current,
                selfPackage = context.packageName,
                protectPlayStore = protect
            )
            if (updated.toSet() != current.toSet()) {
                dpm.setUserControlDisabledPackages(admin, updated)
            }
        }.onFailure { err ->
            Log.w(TAG, "User-control lock sync failed (protect=$protect)", err)
        }
    }

    private fun applyPlayStoreHiddenState(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        shouldHide: Boolean,
        lockArmed: Boolean,
        inAutoUpdateWindow: Boolean
    ): PlayStoreLockMath.PlayStoreApplyResult {
        val currentlyHidden = runCatching {
            dpm.isApplicationHidden(admin, PLAY_PACKAGE)
        }.getOrDefault(false)
        if (currentlyHidden == shouldHide) {
            return PlayStoreLockMath.buildApplyResult(
                lockArmed = lockArmed,
                inAutoUpdateWindow = inAutoUpdateWindow,
                applied = true,
                hiddenNow = currentlyHidden
            )
        }
        return try {
            val ok = dpm.setApplicationHidden(admin, PLAY_PACKAGE, shouldHide)
            val afterHidden = runCatching { dpm.isApplicationHidden(admin, PLAY_PACKAGE) }.getOrDefault(ok && shouldHide)
            if (!ok) {
                Log.w(TAG, "setApplicationHidden(hidden=$shouldHide) returned false")
                PlayStoreLockMath.buildApplyResult(
                    lockArmed = lockArmed,
                    inAutoUpdateWindow = inAutoUpdateWindow,
                    applied = false,
                    hiddenNow = afterHidden,
                    errorDetail = "setApplicationHidden($PLAY_PACKAGE, $shouldHide) returned false."
                )
            } else {
                PlayStoreLockMath.buildApplyResult(
                    lockArmed = lockArmed,
                    inAutoUpdateWindow = inAutoUpdateWindow,
                    applied = true,
                    hiddenNow = afterHidden
                )
            }
        } catch (err: Throwable) {
            Log.w(TAG, "Play Store hidden state update failed", err)
            val detail = "${err.javaClass.simpleName}: ${err.localizedMessage ?: "setApplicationHidden failed"}"
            PlayStoreLockMath.buildApplyResult(
                lockArmed = lockArmed,
                inAutoUpdateWindow = inAutoUpdateWindow,
                applied = false,
                hiddenNow = currentlyHidden,
                errorDetail = detail
            )
        }
    }

    private fun applyTemporaryInstallAppsWindow(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        plan: PlayStoreEnforcementPlan
    ) {
        runCatching {
            when {
                plan.temporarilyLiftInstallApps ->
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
                plan.restoreInstallApps ->
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            }
        }.onFailure { err ->
            Log.w(TAG, "Temporary install-apps window update failed", err)
        }
    }

    private fun isLikelyOnlineZeroPerm(context: Context): Boolean {
        val cr = context.contentResolver
        val airplaneOn = runCatching {
            Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)
        if (airplaneOn) return false

        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
            var upWithAddr = false
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isLoopback && iface.isUp && iface.inetAddresses.hasMoreElements()) {
                    upWithAddr = true
                    break
                }
            }
            upWithAddr
        }.getOrElse {
            runCatching {
                Settings.Global.getInt(cr, Settings.Global.WIFI_ON, 1) != 0
            }.getOrDefault(true)
        }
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
