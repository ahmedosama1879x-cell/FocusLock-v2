package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.focuslock.app.domain.ActiveDetoxWindow
import com.focuslock.app.domain.DetoxScheduleMath
import com.focuslock.app.domain.DetoxScheduleRule
import com.focuslock.app.domain.DigitalDetoxMath
import java.time.ZoneId

data class DetoxScheduleMutationResult(
    val allowed: Boolean,
    val rules: List<DetoxScheduleRule>,
    val message: String
)

/**
 * Exact-boundary reconciler and One UI 7.0 Doze-resistant `AlarmManager.setAlarmClock()`
 * scheduler for M19B recurring weekly Digital Detox schedules.
 *
 * Enforces strict Union-of-Locks via [DigitalDetoxManager], respects emergency recovery overrides
 * for the active window instance, and leaves active manual/extended Detox sessions untouched on window end.
 */
object DetoxScheduleReconciler {

    const val TAG = "FocusLockDetoxSched"
    const val ACTION_DETOX_SCHEDULE_BOUNDARY = "com.focuslock.app.action.DETOX_SCHEDULE_BOUNDARY"

    private const val REQUEST_CODE_BOUNDARY = 11_019
    private const val REQUEST_CODE_SHOW = 11_020
    private const val WAKE_BUFFER_MS = 250L
    private const val MANUAL_EXTEND_GRACE_MS = 1_000L

    private val reconcileLock = Any()

    fun isSchedulesTimerLocked(context: Context): Boolean {
        val app = context.applicationContext
        return WatchdogPreferences.isShieldCardLockArmedDirectBoot(app, CooldownManager.LOCK_KEY_DETOX_SCHEDULES) ||
            CooldownManager.getPendingCooldown(app, CooldownManager.LOCK_KEY_DETOX_SCHEDULES) != null ||
            WatchdogPreferences.isCoreTimerArmedDirectBoot(app)
    }

    fun addSchedule(context: Context, rule: DetoxScheduleRule): DetoxScheduleMutationResult {
        val app = context.applicationContext
        synchronized(reconcileLock) {
            if (!DetoxScheduleMath.isValidRule(rule)) {
                return DetoxScheduleMutationResult(
                    false, DetoxScheduleStore.loadRules(app),
                    "Select at least 1 weekday and distinct start/end times."
                )
            }
            val updated = DetoxScheduleStore.upsertRule(app, rule)
            reconcileLocked(app, "add_schedule", System.currentTimeMillis(), ZoneId.systemDefault())
            return DetoxScheduleMutationResult(true, updated, "Added \"${DetoxScheduleMath.normalizeRule(rule).label}\".")
        }
    }

    fun toggleSchedule(context: Context, ruleId: String, enabled: Boolean): DetoxScheduleMutationResult {
        val app = context.applicationContext
        synchronized(reconcileLock) {
            if (!enabled && isSchedulesTimerLocked(app)) {
                return DetoxScheduleMutationResult(
                    false, DetoxScheduleStore.loadRules(app),
                    "Detox Schedules Timer Lock is armed — disabling schedules is blocked."
                )
            }
            val updated = DetoxScheduleStore.toggleRule(app, ruleId, enabled)
            reconcileLocked(app, "toggle_schedule", System.currentTimeMillis(), ZoneId.systemDefault())
            return DetoxScheduleMutationResult(true, updated, if (enabled) "Schedule enabled." else "Schedule paused.")
        }
    }

    fun deleteSchedule(context: Context, ruleId: String): DetoxScheduleMutationResult {
        val app = context.applicationContext
        synchronized(reconcileLock) {
            if (isSchedulesTimerLocked(app)) {
                return DetoxScheduleMutationResult(
                    false, DetoxScheduleStore.loadRules(app),
                    "Detox Schedules Timer Lock is armed — deleting schedules is blocked."
                )
            }
            val updated = DetoxScheduleStore.deleteRule(app, ruleId)
            reconcileLocked(app, "delete_schedule", System.currentTimeMillis(), ZoneId.systemDefault())
            return DetoxScheduleMutationResult(true, updated, "Schedule deleted.")
        }
    }

    fun onBoundaryAlarm(context: Context) {
        reconcile(context.applicationContext, reason = "boundary_alarm")
    }

    fun onEmergencyRecoveryTriggered(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ) {
        val app = context.applicationContext
        synchronized(reconcileLock) {
            val rules = DetoxScheduleStore.loadRules(app)
            val suppressUntil = DetoxScheduleMath.isAnyScheduleActive(rules, nowMs, zoneId)?.windowEndMs ?: 0L
            DetoxScheduleStore.saveRuntimeState(app, DetoxScheduleRuntimeState(false, 0L, suppressUntil))
            scheduleNextBoundaryAlarm(app, rules, nowMs, zoneId, "emergency_recovery")
            Log.i(TAG, "onEmergencyRecoveryTriggered: suppressedUntilMs=$suppressUntil")
        }
    }

    fun reconcile(
        context: Context,
        reason: String = "reconcile",
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ) = synchronized(reconcileLock) {
        reconcileLocked(context.applicationContext, reason, nowMs, zoneId)
    }

    private fun reconcileLocked(app: Context, reason: String, nowMs: Long, zoneId: ZoneId) {
        val rules = DetoxScheduleStore.loadRules(app)
        val runtime = DetoxScheduleStore.loadRuntimeState(app)
        val activeWindow = DetoxScheduleMath.isAnyScheduleActive(rules, nowMs, zoneId)
        if (activeWindow != null) reconcileActiveWindow(app, activeWindow, runtime, reason, nowMs)
        else reconcileInactiveWindow(app, runtime, reason, nowMs)
        scheduleNextBoundaryAlarm(app, rules, nowMs, zoneId, reason)
    }

    private fun reconcileActiveWindow(
        app: Context,
        activeWindow: ActiveDetoxWindow,
        runtime: DetoxScheduleRuntimeState,
        reason: String,
        nowMs: Long
    ) {
        if (runtime.suppressedUntilMs > nowMs && activeWindow.windowEndMs <= runtime.suppressedUntilMs) {
            Log.i(TAG, "reconcile[$reason]: active window suppressed by emergency recovery until ${runtime.suppressedUntilMs}")
            return
        }
        val res = DigitalDetoxManager.ensureScheduledDetoxActive(app, activeWindow.windowEndMs, nowMs)
        val nextRuntime = DetoxScheduleRuntimeState(
            scheduledActive = res.applied,
            scheduledWindowEndMs = if (res.applied) activeWindow.windowEndMs else runtime.scheduledWindowEndMs,
            suppressedUntilMs = 0L
        )
        if (nextRuntime != runtime) DetoxScheduleStore.saveRuntimeState(app, nextRuntime)
        Log.i(TAG, "reconcile[$reason]: activeRules=${activeWindow.activeRules.size}, endMs=${activeWindow.windowEndMs}, applied=${res.applied}")
    }

    private fun reconcileInactiveWindow(app: Context, runtime: DetoxScheduleRuntimeState, reason: String, nowMs: Long) {
        val nextSuppressed = if (runtime.suppressedUntilMs > nowMs) runtime.suppressedUntilMs else 0L
        if (runtime.scheduledActive) {
            val session = DigitalDetoxManager.getSessionState(app)
            val hasManualExtension = DigitalDetoxMath.isActiveAt(session, nowMs) &&
                session.endTimeMs > runtime.scheduledWindowEndMs + MANUAL_EXTEND_GRACE_MS
            if (!hasManualExtension) DigitalDetoxManager.endScheduledDetoxNow(app, nowMs)
            else Log.i(TAG, "reconcile[$reason]: manual/extended Detox outlives schedule until ${session.endTimeMs}")
            DetoxScheduleStore.saveRuntimeState(app, DetoxScheduleRuntimeState(false, 0L, nextSuppressed))
        } else if (nextSuppressed != runtime.suppressedUntilMs) {
            DetoxScheduleStore.saveRuntimeState(app, runtime.copy(suppressedUntilMs = nextSuppressed))
        }
    }

    private fun scheduleNextBoundaryAlarm(
        app: Context,
        rules: List<DetoxScheduleRule>,
        nowMs: Long,
        zoneId: ZoneId,
        reason: String
    ) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val opIntent = buildBoundaryPendingIntent(app)
        am.cancel(opIntent)
        val nextMs = DetoxScheduleMath.nextBoundaryMs(rules, nowMs, zoneId)
        if (nextMs == null) {
            Log.i(TAG, "reconcile[$reason]: no enabled detox schedules; boundary alarm cleared")
            return
        }
        val triggerAtMs = if (Long.MAX_VALUE - nextMs < WAKE_BUFFER_MS) Long.MAX_VALUE else nextMs + WAKE_BUFFER_MS
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact && runCatching {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, buildShowPendingIntent(app)), opIntent)
            }.isSuccess
        ) {
            Log.i(TAG, "reconcile[$reason]: scheduled setAlarmClock boundary at wall=$triggerAtMs")
            return
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, opIntent)
            Log.i(TAG, "reconcile[$reason]: scheduled fallback boundary alarm at wall=$triggerAtMs")
        }.onFailure { Log.w(TAG, "reconcile[$reason]: failed scheduling detox schedule boundary alarm", it) }
    }

    private fun buildBoundaryPendingIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(
        app, REQUEST_CODE_BOUNDARY,
        Intent(app, ScheduleAlarmReceiver::class.java).setAction(ACTION_DETOX_SCHEDULE_BOUNDARY),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildShowPendingIntent(app: Context): PendingIntent = PendingIntent.getActivity(
        app, REQUEST_CODE_SHOW,
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
