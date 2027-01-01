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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Runtime enforcement helper for M18D Dark-Room Guard:
 * - High-priority heads-up 10s warning notification instructing light-to-cancel (NO free cancel action).
 * - Upward-only 1-hour Greyscale Timer Lock enforcement (preserving any longer existing lock).
 * - Optional 15-minute distraction app blocking routed directly through [QuickBlockManager].
 * - Legacy M18C standalone suspension cleanup on startup/upgrade/boot/emergency so no app is stuck suspended.
 */
object DarkRoomEnforcementHelper {

    const val TAG = "FocusLockDarkRoom"
    const val ACTION_DARK_ROOM_SUSPEND_EXPIRE = "com.focuslock.app.action.DARK_ROOM_SUSPEND_EXPIRE"

    private const val WARNING_CHANNEL_ID = "focuslock_dark_room_warning_v1"
    private const val WARNING_NOTIFICATION_ID = 41_802
    private const val REQUEST_CODE_LEGACY_SUSPEND_EXPIRE = 11_002
    private const val CHROME_PACKAGE = "com.android.chrome"

    private val enforcementLock = Any()

    fun postWarningNotification(
        context: Context,
        remainingMs: Long,
        exitLux: Float,
        foregroundPackage: String?,
        willQuickBlockApps: Boolean,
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
                description = "10-second heads-up warning before Dark-Room enforcement (turn on light to cancel)."
            }
            nm.createNotificationChannel(channel)

            val sec = ((remainingMs.coerceAtLeast(1L) + 999L) / 1_000L).coerceAtLeast(1L)
            val exitLuxText = String.format(Locale.US, "%.1f lx", exitLux)
            val appLabel = foregroundPackage?.let { UsageBehaviorMonitor.resolveAppLabel(appContext, it) } ?: "distraction app"
            val actionSummary = if (willQuickBlockApps) "1h Greyscale + 15m QuickBlock" else "1h Greyscale Timer Lock"
            val body = "Dark-Room trigger in ${sec}s — uncover sensor / turn on light (≥ $exitLuxText) to cancel ($appLabel · $actionSummary)"

            val notification = NotificationCompat.Builder(appContext, WARNING_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("Dark-Room trigger in ${sec}s")
                .setContentText("Uncover sensor / turn on light (≥ $exitLuxText) to cancel")
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(!isInitialPost)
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
     * preserving any existing longer Timer Lock duration while preventing immediate toggle-off.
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
                WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
                CooldownManager.recordArmedDuration(appContext, lockKey, targetMs)
            } else if (targetMs > (currentArmedMs ?: 0L)) {
                val res = CooldownManager.ratchetArmedDurationUp(appContext, lockKey, targetMs)
                if (!res.success) {
                    CooldownManager.cancelCooldown(appContext, lockKey)
                    WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
                    CooldownManager.recordArmedDuration(appContext, lockKey, targetMs)
                }
            } else {
                CooldownManager.cancelCooldown(appContext, lockKey)
            }
            CooldownManager.notifyLockStateChanged()
            Log.i(TAG, "Enforced Greyscale Timer Lock upward-only: target=${CooldownManager.formatDurationShort(targetMs)} (wasArmed=$alreadyArmed)")
        }
    }

    /**
     * Routes Dark-Room 15-minute distraction app blocking directly into [QuickBlockManager]
     * using upward-only expiry merge `max(existingQuickBlockExpiryMs, nowMs + 15m)`.
     */
    fun enforceDistractionQuickBlock15mIfEnabled(context: Context, configuredPackages: Set<String>): QuickBlockResult? {
        val appContext = context.applicationContext
        if (!DarkRoomGuardStore.isSuspendDistractionAppsEnabled(appContext)) return null
        if (configuredPackages.isEmpty()) return null
        val result = QuickBlockManager.activateExternalQuickBlock(
            context = appContext,
            packages = configuredPackages,
            durationMs = DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS,
            source = "DARK_ROOM"
        )
        Log.i(TAG, "Dark-room routed 15m QuickBlock: applied=${result.applied}, allowed=${result.allowedPackages.size}, rejected=${result.rejectedPackages.size}")
        return result
    }

    /**
     * M18C -> M18D upgrade safety reconciliation: cleanly releases any legacy M18C standalone
     * `DarkRoomGuardStore` suspended packages (unless held by QuickBlock or another active lock)
     * and cancels any legacy M18C expiry alarm so no app is ever left stuck suspended.
     */
    fun reconcileLegacyM18cSuspensions(context: Context, reason: String): Int {
        val appContext = context.applicationContext
        synchronized(enforcementLock) {
            val stored = DarkRoomGuardStore.readSuspensionState(appContext)
            cancelLegacySuspendExpiryAlarm(appContext)
            if (stored.suspendedPackages.isEmpty()) return 0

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
                        Log.w(TAG, "Legacy M18C Dark-room unsuspend[$reason] failed", err)
                        toUnsuspend
                    }
                    unsuspendedCount = (toUnsuspend - failed).size
                }
            }
            DarkRoomGuardStore.clearSuspensionState(appContext)
            Log.i(TAG, "Legacy M18C Dark-room cleanup[$reason]: released=$unsuspendedCount, preservedExternal=${(stored.suspendedPackages intersect externallyHeld).size}")
            return unsuspendedCount
        }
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

    private fun cancelLegacySuspendExpiryAlarm(appContext: Context) {
        runCatching {
            val intent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
                action = ACTION_DARK_ROOM_SUSPEND_EXPIRE
            }
            val pi = PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE_LEGACY_SUSPEND_EXPIRE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            appContext.getSystemService(AlarmManager::class.java)?.cancel(pi)
        }
    }
}
