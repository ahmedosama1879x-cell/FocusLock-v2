package com.focuslock.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Runtime enforcement helper for M18C Dark-Room Guard:
 * - High-priority heads-up 10s warning notification with explicit `"Accidental / Cancel"` action.
 * - Upward-only 1-hour Greyscale Lock enforcement (preserving any longer existing lock).
 * - Optional 15-minute distraction app suspension (`dpm.setPackagesSuspended`) with `AlarmManager`
 *   expiry scheduling, ownership-safe unsuspend, boot/startup reconciliation, and Emergency Recovery cleanup.
 */
object DarkRoomEnforcementHelper {

    const val TAG = "FocusLockDarkRoom"
    const val ACTION_DARK_ROOM_CANCEL_WARNING = "com.focuslock.app.action.DARK_ROOM_CANCEL_WARNING"
    const val ACTION_DARK_ROOM_SUSPEND_EXPIRE = "com.focuslock.app.action.DARK_ROOM_SUSPEND_EXPIRE"

    private const val WARNING_CHANNEL_ID = "focuslock_dark_room_warning_v1"
    private const val WARNING_NOTIFICATION_ID = 41_802
    private const val REQUEST_CODE_SUSPEND_EXPIRE = 11_002
    private const val REQUEST_CODE_CANCEL_WARNING = 11_003
    private const val CHROME_PACKAGE = "com.android.chrome"

    private val enforcementLock = Any()

    fun postWarningNotification(
        context: Context,
        remainingMs: Long,
        lux: Float?,
        foregroundPackage: String?,
        willSuspendApps: Boolean,
        isInitialPost: Boolean
    ) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        runCatching {
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                WARNING_CHANNEL_ID,
                "Dark-Room Guard Warnings",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "10-second heads-up warning with Accidental / Cancel action before Dark-Room enforcement."
            }
            nm.createNotificationChannel(channel)

            val sec = ((remainingMs.coerceAtLeast(1L) + 999L) / 1_000L).coerceAtLeast(1L)
            val luxText = lux?.let { String.format(Locale.US, "%.1f lx", it) } ?: "dark"
            val appLabel = foregroundPackage?.let { UsageBehaviorMonitor.resolveAppLabel(appContext, it) } ?: "distraction app"
            val actionSummary = if (willSuspendApps) "Greyscale (1h) + 15m pause" else "Greyscale Lock (1h)"

            val cancelIntent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
                action = ACTION_DARK_ROOM_CANCEL_WARNING
            }
            val cancelPi = PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE_CANCEL_WARNING,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(appContext, WARNING_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("Dark-Room Guard in ${sec}s")
                .setContentText("$luxText in $appLabel · $actionSummary next.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(!isInitialPost)
                .addAction(0, "Accidental / Cancel", cancelPi)
                .build()
            nm.notify(WARNING_NOTIFICATION_ID, notification)
        }.onFailure { Log.w(TAG, "Failed posting Dark-Room heads-up warning notification", it) }
    }

    fun cancelWarningNotification(context: Context) {
        runCatching {
            context.applicationContext.getSystemService(NotificationManager::class.java)
                ?.cancel(WARNING_NOTIFICATION_ID)
        }
    }

    /**
     * Enables Greyscale AND locks the Greyscale Lock card upward-only for at least 1 hour,
     * preserving any existing longer lock duration while preventing immediate toggle-off.
     */
    fun enforceGrayscaleOneHourLock(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            ZenRuleManager.setGrayscaleEnabled(appContext, enabled = true)
        }.onFailure { Log.w(TAG, "Dark-room Greyscale enable failed", it) }

        synchronized(enforcementLock) {
            val lockKey = CooldownManager.LOCK_KEY_ZEN_GRAYSCALE
            val alreadyArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, lockKey)
            val currentArmedMs = if (alreadyArmed) CooldownManager.getArmedDurationMs(appContext, lockKey) else null
            val pendingMs = CooldownManager.getPendingCooldown(appContext, lockKey)?.durationMs
            val targetMs = DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(
                existingCardLockArmed = alreadyArmed,
                existingArmedDurationMs = currentArmedMs,
                pendingCooldownDurationMs = pendingMs
            )

            if (!alreadyArmed) {
                CooldownManager.cancelCooldown(appContext, lockKey)
                CooldownManager.recordArmedDuration(appContext, lockKey, targetMs)
                WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
            } else if (targetMs > (currentArmedMs ?: 0L)) {
                val res = CooldownManager.ratchetArmedDurationUp(appContext, lockKey, targetMs)
                if (!res.success) {
                    CooldownManager.cancelCooldown(appContext, lockKey)
                    CooldownManager.recordArmedDuration(appContext, lockKey, targetMs)
                    WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
                }
            } else {
                // Already locked for >= 1h: preserve longer lock and cancel any pending unlock countdown
                CooldownManager.cancelCooldown(appContext, lockKey)
            }
            Log.i(TAG, "Enforced Greyscale Lock upward-only: target=${CooldownManager.formatDurationShort(targetMs)} (wasArmed=$alreadyArmed)")
        }
    }

    /**
     * Suspends configured distraction packages via `dpm.setPackagesSuspended(..., true)` for 15 minutes
     * when the `"Suspend distraction apps (15m)"` toggle is ON, scheduling automatic unsuspend on expiry.
     */
    fun enforceDistractionSuspension15mIfEnabled(context: Context, configuredPackages: Set<String>): Int {
        val appContext = context.applicationContext
        if (!DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext)) return 0
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            Log.w(TAG, "Dark-room 15m suspension skipped: FocusLock is not Device Owner")
            return 0
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return 0

        synchronized(enforcementLock) {
            val eligible = filterSuspendablePackages(appContext, configuredPackages)
            if (eligible.isEmpty()) {
                Log.i(TAG, "Dark-room 15m suspension skipped: no eligible distraction packages")
                return 0
            }
            val admin = AppSuspensionManager.getAdminComponent(appContext)
            val failed = runCatching {
                dpm.setPackagesSuspended(admin, eligible.toTypedArray(), true).toSet()
            }.getOrElse { err ->
                Log.w(TAG, "Dark-room dpm.setPackagesSuspended(true) failed", err)
                eligible
            }
            val suspendedNow = eligible - failed
            if (suspendedNow.isEmpty()) return 0

            val nowWall = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val prev = DarkRoomGuardStore.readSuspensionState(appContext)
            val prevActive = if (prev.isExpired(nowWall, nowElapsed, bootCount)) emptySet() else prev.suspendedPackages
            val untilWall = maxOf(prev.untilWallMs, nowWall + DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS)
            val untilElapsed = maxOf(
                if (prev.bootCount == bootCount) prev.untilElapsedMs else 0L,
                nowElapsed + DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS
            )
            DarkRoomGuardStore.writeSuspensionState(
                appContext,
                StoredDarkRoomSuspensionState(
                    suspendedPackages = prevActive + suspendedNow,
                    untilWallMs = untilWall,
                    untilElapsedMs = untilElapsed,
                    bootCount = bootCount
                )
            )
            scheduleSuspendExpiryAlarm(appContext, untilWall)
            Log.i(TAG, "Dark-room suspended ${suspendedNow.size} distraction app(s) for 15m (untilWall=$untilWall)")
            return suspendedNow.size
        }
    }

    /**
     * Reconciles active 15m Dark-Room suspensions across expiry alarms, boot, startup, and
     * Emergency Recovery without ever clobbering externally locked packages.
     */
    fun reconcileSuspensions(context: Context, reason: String, forceClear: Boolean = false): Int {
        val appContext = context.applicationContext
        synchronized(enforcementLock) {
            val stored = DarkRoomGuardStore.readSuspensionState(appContext)
            if (stored.suspendedPackages.isEmpty()) {
                cancelSuspendExpiryAlarm(appContext)
                return 0
            }
            val nowWall = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val expired = stored.isExpired(nowWall, nowElapsed, bootCount)
            if (!forceClear && !expired) {
                scheduleSuspendExpiryAlarm(appContext, stored.untilWallMs)
                return 0
            }

            val externallyHeld = collectExternallyHeldPackages(appContext)
            val toUnsuspend = stored.suspendedPackages - externallyHeld
            var unsuspendedCount = 0
            if (toUnsuspend.isNotEmpty() && AppSuspensionManager.isDeviceOwner(appContext)) {
                val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
                if (dpm != null) {
                    val admin = AppSuspensionManager.getAdminComponent(appContext)
                    val failed = runCatching {
                        dpm.setPackagesSuspended(admin, toUnsuspend.toTypedArray(), false).toSet()
                    }.getOrElse { err ->
                        Log.w(TAG, "Dark-room unsuspend[$reason] failed", err)
                        toUnsuspend
                    }
                    unsuspendedCount = (toUnsuspend - failed).size
                }
            }
            DarkRoomGuardStore.clearSuspensionState(appContext)
            cancelSuspendExpiryAlarm(appContext)
            Log.i(TAG, "Dark-room reconcile[$reason]: released=$unsuspendedCount, preservedExternal=${(stored.suspendedPackages intersect externallyHeld).size}, forceClear=$forceClear")
            return unsuspendedCount
        }
    }

    fun getActiveSuspendedPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        val stored = DarkRoomGuardStore.readSuspensionState(appContext)
        if (stored.suspendedPackages.isEmpty()) return emptySet()
        val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
        return if (stored.isExpired(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount)) {
            emptySet()
        } else {
            stored.suspendedPackages
        }
    }

    private fun filterSuspendablePackages(appContext: Context, requested: Set<String>): Set<String> {
        val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
        val extraProtected = HashSet<String>(DarkRoomGuardMath.BENIGN_ALWAYS_EXCLUDED_PACKAGES).apply {
            add(appContext.packageName)
            runCatching { addAll(AppSuspensionManager.getProtectedFromFreezePackages(appContext)) }
        }
        val (allowed, _) = QuickBlockReconcileMath.filterAllowedPackages(
            requestedPackages = requested,
            extraProtectedPackages = extraProtected,
            browserLockArmed = browserLockArmed
        )
        return allowed.filterTo(LinkedHashSet()) { !it.startsWith("com.sec.android.") }
    }

    private fun collectExternallyHeldPackages(appContext: Context): Set<String> {
        val held = HashSet<String>()
        held.addAll(WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext))
        held.addAll(WatchdogPreferences.getHiddenPackagesDirectBoot(appContext))
        val scheduleApplied = WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)
        val scheduleActive = runCatching {
            ScheduleMath.isAnyRuleActiveAt(WatchdogPreferences.getScheduleRulesDirectBoot(appContext), ZonedDateTime.now())
        }.getOrDefault(false)
        if (scheduleApplied || scheduleActive) {
            held.addAll(WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext))
        }
        if (WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)) {
            held.add(CHROME_PACKAGE)
            held.addAll(WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext))
        }
        if (WatchdogPreferences.isOemEscapeLockEnabledDirectBoot(appContext)) {
            held.addAll(WatchdogPreferences.getOemEscapeHiddenPackagesDirectBoot(appContext))
            held.addAll(WatchdogPreferences.getOemEscapeSelectedPackagesDirectBoot(appContext))
        }
        runCatching { held.addAll(QuickBlockManager.getActivePackages(appContext)) }
        return held
    }

    private fun scheduleSuspendExpiryAlarm(appContext: Context, triggerAtWallMs: Long) {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildSuspendExpiryPendingIntent(appContext)
        am.cancel(pi)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact) {
            val scheduled = runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtWallMs, pi)
            }.isSuccess
            if (scheduled) return
        }
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtWallMs, pi) }
    }

    private fun cancelSuspendExpiryAlarm(appContext: Context) {
        runCatching {
            appContext.getSystemService(AlarmManager::class.java)?.cancel(buildSuspendExpiryPendingIntent(appContext))
        }
    }

    private fun buildSuspendExpiryPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
            action = ACTION_DARK_ROOM_SUSPEND_EXPIRE
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE_SUSPEND_EXPIRE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
