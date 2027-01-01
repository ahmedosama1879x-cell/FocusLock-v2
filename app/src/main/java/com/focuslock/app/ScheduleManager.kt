package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime

/**
 * Direct-Boot-safe AlarmManager schedule engine.
 *
 * Evaluates active schedule rules from Direct-Boot storage, enforces idempotent
 * package suspension via [AppSuspensionManager] without ever unsuspending
 * manually suspended (or browser-lock-held) packages, and schedules the next
 * single-shot [AlarmManager.RTC_WAKEUP] transition alarm.
 */
object ScheduleManager {

    private const val TAG = "FocusLockSchedule"
    private const val ALARM_REQUEST_CODE = 11_001
    internal const val ACTION_SCHEDULE_TRANSITION = "com.focuslock.app.action.SCHEDULE_TRANSITION"
    private const val CHROME_PACKAGE = "com.android.chrome"
    private const val GOOGLE_SEARCH_PACKAGE = "com.google.android.googlequicksearchbox"

    private val reconcileLock = Any()

    fun reconcileAndScheduleNext(context: Context, reason: String) {
        val appContext = context.applicationContext
        if (reason == Intent.ACTION_BOOT_COMPLETED || reason == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { ContentShieldManager.reconcileOnBootOrReplace(appContext) } // M20.2 captive + Play pass reconcile
        }
        synchronized(reconcileLock) {
            val now = ZonedDateTime.now()
            val rules = WatchdogPreferences.getScheduleRulesDirectBoot(appContext)
            val targetPackages = WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
            val appliedActive = WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)
            val isActive = ScheduleMath.isAnyRuleActiveAt(rules, now)
            val isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)

            Log.i(
                TAG,
                "reconcile[$reason]: rules=${rules.size}, targets=${targetPackages.size}, " +
                    "isActive=$isActive, appliedActive=$appliedActive, isDeviceOwner=$isDeviceOwner"
            )

            if (isDeviceOwner) {
                runCatching { SystemPolicyManager.reconcileInstallLockRestriction(appContext) }
                    .onFailure { Log.w(TAG, "reconcile[$reason]: install lock reconcile failed", it) }
                runCatching { AppStoreLockManager.restoreLegacyHeldPackagesIfAny(appContext) }
                    .onFailure { Log.w(TAG, "reconcile[$reason]: legacy app stores restore failed", it) }
                runCatching { BrowserDnsPolicyManager.reconcileChromeDownloadRestrictionsIfActive(appContext) }
                    .onFailure { Log.w(TAG, "reconcile[$reason]: chrome download policy reconcile failed", it) }
                runCatching { PlayStoreLockManager.reconcile(appContext) }
                    .onFailure { Log.w(TAG, "reconcile[$reason]: play store lock reconcile failed", it) }
                runCatching { BrowserSearchPuzzleManager.reconcile(appContext) }
                    .onFailure { Log.w(TAG, "reconcile[$reason]: browser/search puzzle reconcile failed", it) }
            }
            runCatching { DarkRoomEnforcementHelper.reconcileLegacyM18cSuspensions(appContext, reason) }
                .onFailure { Log.w(TAG, "reconcile[$reason]: legacy dark-room suspension cleanup failed", it) }
            runCatching { QuickBlockManager.reconcileActiveQuickBlocks(appContext) }
                .onFailure { Log.w(TAG, "reconcile[$reason]: quick-block reconcile failed", it) }
            runCatching { DigitalDetoxManager.reconcile(appContext) }
                .onFailure { Log.w(TAG, "reconcile[$reason]: digital-detox reconcile failed", it) }
            runCatching { DarkRoomGuardManager.syncLifecycle(appContext) }
                .onFailure { Log.w(TAG, "reconcile[$reason]: dark-room lifecycle sync failed", it) }

            if (isDeviceOwner && targetPackages.isNotEmpty()) {
                val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
                if (isActive) {
                    var suspendedCount = 0
                    var skippedOrFailedCount = 0
                    for (pkg in targetPackages) {
                        if (pkg == GOOGLE_SEARCH_PACKAGE || (browserLockArmed && pkg == CHROME_PACKAGE)) {
                            skippedOrFailedCount++
                            Log.w(TAG, "reconcile[$reason]: skipping protected/owned package $pkg")
                            continue
                        }
                        val result = AppSuspensionManager.setPackageSuspended(
                            context = appContext,
                            packageName = pkg,
                            suspend = true
                        )
                        if (result.isSuccess) {
                            suspendedCount++
                        } else {
                            skippedOrFailedCount++
                            Log.w(
                                TAG,
                                "reconcile[$reason]: could not suspend $pkg: ${result.exceptionOrNull()?.message}"
                            )
                        }
                    }
                    WatchdogPreferences.setScheduleAppliedActiveDirectBoot(appContext, true)
                    Log.i(
                        TAG,
                        "reconcile[$reason]: enforced active schedule (suspended=$suspendedCount, skippedOrFailed=$skippedOrFailedCount)"
                    )
                } else if (appliedActive) {
                    val manualSuspendedPackages =
                        WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
                    val browserLockHeldPackages = if (browserLockArmed) {
                        WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
                    } else {
                        emptySet()
                    }
                    val quickBlockHeldPackages = QuickBlockManager.getActivePackages(appContext)
                    val detoxHeldPackages = DigitalDetoxManager.getActiveOwnedPackages(appContext)
                    val protectedFromUnsuspend =
                        manualSuspendedPackages + browserLockHeldPackages + quickBlockHeldPackages + detoxHeldPackages
                    val toUnsuspend = targetPackages - protectedFromUnsuspend

                    var unsuspendedCount = 0
                    var failedCount = 0
                    for (pkg in toUnsuspend) {
                        val result = AppSuspensionManager.setPackageSuspended(
                            context = appContext,
                            packageName = pkg,
                            suspend = false
                        )
                        if (result.isSuccess) {
                            unsuspendedCount++
                        } else {
                            failedCount++
                            Log.w(
                                TAG,
                                "reconcile[$reason]: could not unsuspend $pkg: ${result.exceptionOrNull()?.message}"
                            )
                        }
                    }
                    WatchdogPreferences.setScheduleAppliedActiveDirectBoot(appContext, false)
                    Log.i(
                        TAG,
                        "reconcile[$reason]: ended schedule (unsuspended=$unsuspendedCount, " +
                            "preservedManual=${(targetPackages intersect manualSuspendedPackages).size}, failed=$failedCount)"
                    )
                }
            } else if (!isActive && appliedActive && targetPackages.isEmpty()) {
                WatchdogPreferences.setScheduleAppliedActiveDirectBoot(appContext, false)
            }

            scheduleNextAlarm(appContext, rules, now, reason)
        }
    }

    private fun scheduleNextAlarm(
        appContext: Context,
        rules: List<com.focuslock.app.domain.ScheduleRule>,
        now: ZonedDateTime,
        reason: String
    ) {
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        if (alarmManager == null) {
            Log.e(TAG, "reconcile[$reason]: AlarmManager unavailable")
            return
        }

        val pendingIntent = buildAlarmPendingIntent(appContext)
        alarmManager.cancel(pendingIntent)

        val next = ScheduleMath.nextTransitionAfter(rules, now)
        if (next == null) {
            Log.i(TAG, "reconcile[$reason]: no upcoming schedule transition; alarm cleared")
            return
        }

        val triggerAtMillis = next.instant.toInstant().toEpochMilli()
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()

        if (canExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                Log.i(
                    TAG,
                    "reconcile[$reason]: scheduled exact alarm at ${next.instant} (targetActive=${next.targetActive})"
                )
                return
            } catch (e: SecurityException) {
                Log.w(
                    TAG,
                    "reconcile[$reason]: exact alarm SecurityException, falling back to inexact",
                    e
                )
            }
        }

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            pendingIntent
        )
        Log.i(
            TAG,
            "reconcile[$reason]: scheduled inexact fallback alarm at ${next.instant} (targetActive=${next.targetActive})"
        )
    }

    private fun buildAlarmPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
            action = ACTION_SCHEDULE_TRANSITION
        }
        return PendingIntent.getBroadcast(
            appContext,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
