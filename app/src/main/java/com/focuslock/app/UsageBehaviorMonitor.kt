package com.focuslock.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.focuslock.app.domain.AppUsageSummary
import com.focuslock.app.domain.BingeEvent
import com.focuslock.app.domain.BingeVelocityConfig
import com.focuslock.app.domain.BingeVelocityDecision
import com.focuslock.app.domain.BingeVelocityMath
import com.focuslock.app.domain.CircadianDayWindow
import com.focuslock.app.domain.CircadianUsageEventsMath
import com.focuslock.app.domain.CircadianUsageReport
import com.focuslock.app.domain.DailyAppQuota
import com.focuslock.app.domain.EventType
import com.focuslock.app.domain.QuotaEvaluation
import com.focuslock.app.domain.RawUsageEvent
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import com.focuslock.app.domain.UsageQuotaMath
import java.time.ZonedDateTime

data class LiveAppUsageRow(
    val packageName: String,
    val appLabel: String,
    val foregroundDurationMs: Long,
    val formattedDuration: String,
    val sessionCount: Int
)

data class BehaviorUsageSnapshot(
    val hasUsageAccess: Boolean = false,
    val isBingeArmed: Boolean = false,
    val isBingeCardLockArmed: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val isBingeEffectivelyLocked: Boolean = false,
    val circadianWindow: CircadianDayWindow,
    val bingeDecision: BingeVelocityDecision,
    val totalActiveTodayMs: Long = 0L,
    val topCircadianApps: List<AppUsageSummary> = emptyList(),
    val topAppUsages: List<LiveAppUsageRow> = emptyList(),
    val activeForegroundPackage: String? = null,
    val quotaEvaluations: List<QuotaEvaluation> = emptyList()
)

data class BingeToggleResult(val success: Boolean, val isArmed: Boolean, val message: String)

/**
 * Live `PACKAGE_USAGE_STATS` monitor feeding real foreground switches & unlocks into
 * [BingeVelocityMath] and exact per-app `UsageEvents` since `04:30 AM` into [CircadianUsageEventsMath].
 */
object UsageBehaviorMonitor {

    const val TAG = "FocusLockBehavior"
    private const val UNLOCK_DEDUPE_WINDOW_MS = 2_000L
    private const val DEFAULT_MONITORED_APP_QUOTA_MS = 60L * 60L * 1_000L
    private const val FOREGROUND_RESEED_GAP_MS = 2L * 60L * 1_000L
    private const val INCREMENTAL_OVERLAP_MS = 2_000L
    private const val MAX_TOP_APPS_DISPLAYED = 6

    private val monitorLock = Any()

    @Volatile private var lastBingeActionElapsedMs: Long = 0L
    @Volatile private var lastForegroundPollWallMs: Long = 0L
    @Volatile private var lastKnownForegroundPkg: String? = null
    @Volatile private var lastSeedDayKey: String? = null

    fun hasUsageAccess(context: Context): Boolean = runCatching {
        val appContext = context.applicationContext
        val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), appContext.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), appContext.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun setBingeVelocityArmed(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): BingeToggleResult {
        val appContext = context.applicationContext
        synchronized(monitorLock) {
            val currentlyArmed = WatchdogPreferences.isBingeVelocityEnabledDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_BINGE_VELOCITY)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            if (ShieldCardLockMath.evaluateToggle(currentlyArmed, enabled, cardLockArmed, coreTimerArmed, forceEmergencyClear) == ShieldMutationDecision.REJECT_LOCKED) {
                return BingeToggleResult(false, true, "Binge Velocity is LOCKED ON (${ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)}).")
            }
            WatchdogPreferences.setBingeVelocityEnabledDirectBoot(appContext, enabled)
            if (!enabled) lastBingeActionElapsedMs = 0L
            Log.i(TAG, "setBingeVelocityArmed($enabled, emergency=$forceEmergencyClear)")
            return BingeToggleResult(
                true, enabled,
                if (enabled) "Binge Velocity armed (4 unlocks / 3 switches in 10m -> 15m cooldown + Greyscale)." else "Binge Velocity disarmed."
            )
        }
    }

    fun evaluateLiveSnapshot(
        context: Context,
        nowWallMs: Long = System.currentTimeMillis(),
        config: BingeVelocityConfig = BingeVelocityConfig(),
        enforceIfTriggered: Boolean = true
    ): BehaviorUsageSnapshot {
        val appContext = context.applicationContext
        val zoneOffsetMinutes = runCatching { ZonedDateTime.now().offset.totalSeconds / 60 }.getOrDefault(0)
        val circadianWindow = UsageQuotaMath.circadianDayWindow(nowWallMs, zoneOffsetMinutes, UsageQuotaMath.DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY)
        val isBingeArmed = WatchdogPreferences.isBingeVelocityEnabledDirectBoot(appContext)
        val isBingeCardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_BINGE_VELOCITY)
        val isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val isBingeEffectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(isBingeCardLockArmed, isCoreTimerArmed)
        val hasAccess = hasUsageAccess(appContext)
        val emptyBinge = BingeVelocityMath.evaluate(emptyList(), nowWallMs, config)

        if (!hasAccess || !isUserUnlocked(appContext)) {
            return BehaviorUsageSnapshot(hasAccess, isBingeArmed, isBingeCardLockArmed, isCoreTimerArmed, isBingeEffectivelyLocked, circadianWindow, emptyBinge)
        }
        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return BehaviorUsageSnapshot(true, isBingeArmed, isBingeCardLockArmed, isCoreTimerArmed, isBingeEffectivelyLocked, circadianWindow, emptyBinge)

        val blockedTargets = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext) +
            WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
        val bingeEvents = queryBingeEventsSafe(usm, (nowWallMs - config.windowMs).coerceAtLeast(0L), nowWallMs, blockedTargets)
        val bingeDecision = BingeVelocityMath.evaluate(bingeEvents, nowWallMs, config)
        if (enforceIfTriggered && isBingeArmed && bingeDecision.triggered && bingeDecision.suggestGrayscale) {
            maybeEnforceBingeCooldown(appContext, bingeDecision)
        }

        val report = queryCircadianUsageReportSafe(usm, circadianWindow.windowStartWallMs, nowWallMs)
        synchronized(monitorLock) {
            lastKnownForegroundPkg = report.activeForegroundPackage
            lastForegroundPollWallMs = nowWallMs
            lastSeedDayKey = circadianWindow.logicalDayKey
        }

        val topRows = report.topApps.take(MAX_TOP_APPS_DISPLAYED).map { item ->
            LiveAppUsageRow(
                packageName = item.packageName,
                appLabel = resolveAppLabel(appContext, item.packageName),
                foregroundDurationMs = item.foregroundDurationMs,
                formattedDuration = CircadianUsageEventsMath.formatHoursMinutes(item.foregroundDurationMs),
                sessionCount = item.sessionCount
            )
        }
        val topSummaries = report.topApps.take(3).map { item ->
            AppUsageSummary(item.packageName, item.foregroundDurationMs, 0L, item.sessionCount, item.foregroundDurationMs)
        }
        val quotaEvals = topSummaries.map { s -> UsageQuotaMath.evaluate(DailyAppQuota(s.packageName, DEFAULT_MONITORED_APP_QUOTA_MS), s) }

        return BehaviorUsageSnapshot(
            hasUsageAccess = true, isBingeArmed = isBingeArmed, isBingeCardLockArmed = isBingeCardLockArmed,
            isCoreTimerArmed = isCoreTimerArmed, isBingeEffectivelyLocked = isBingeEffectivelyLocked,
            circadianWindow = circadianWindow, bingeDecision = bingeDecision,
            totalActiveTodayMs = report.totalDistractionMs, topCircadianApps = topSummaries,
            topAppUsages = topRows, activeForegroundPackage = report.activeForegroundPackage, quotaEvaluations = quotaEvals
        )
    }

    /** Resolves live foreground package via `UsageEvents` with incremental caching; returns `null` if Usage Access is not granted. */
    fun queryLiveForegroundPackage(context: Context, nowWallMs: Long = System.currentTimeMillis()): String? {
        val appContext = context.applicationContext
        if (!hasUsageAccess(appContext) || !isUserUnlocked(appContext)) return null
        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val zoneOffsetMinutes = runCatching { ZonedDateTime.now().offset.totalSeconds / 60 }.getOrDefault(0)
        val circadianWindow = UsageQuotaMath.circadianDayWindow(nowWallMs, zoneOffsetMinutes, UsageQuotaMath.DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY)

        synchronized(monitorLock) {
            val needFullSeed = lastForegroundPollWallMs <= 0L || nowWallMs < lastForegroundPollWallMs ||
                (nowWallMs - lastForegroundPollWallMs) > FOREGROUND_RESEED_GAP_MS || lastSeedDayKey != circadianWindow.logicalDayKey
            if (needFullSeed) {
                val report = queryCircadianUsageReportSafe(usm, circadianWindow.windowStartWallMs, nowWallMs)
                lastKnownForegroundPkg = report.activeForegroundPackage
                lastForegroundPollWallMs = nowWallMs
                lastSeedDayKey = circadianWindow.logicalDayKey
                return lastKnownForegroundPkg
            }
            val scanStart = (lastForegroundPollWallMs - INCREMENTAL_OVERLAP_MS).coerceAtLeast(circadianWindow.windowStartWallMs)
            val recentEvents = readRawUsageEventsSafe(usm, scanStart, nowWallMs)
            lastKnownForegroundPkg = CircadianUsageEventsMath.advanceForegroundPackage(lastKnownForegroundPkg, recentEvents, scanStart, nowWallMs)
            lastForegroundPollWallMs = nowWallMs
            return lastKnownForegroundPkg
        }
    }

    internal fun resolveAppLabel(context: Context, packageName: String): String {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return "Unknown"
        return runCatching {
            val pm = context.applicationContext.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(trimmed, 0))?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: trimmed.substringAfterLast('.')
    }

    private fun maybeEnforceBingeCooldown(appContext: Context, decision: BingeVelocityDecision) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val cooldownMs = decision.recommendedCooldownMs.coerceAtLeast(BingeVelocityMath.MIN_COOLDOWN_MS)
        synchronized(monitorLock) {
            if (lastBingeActionElapsedMs > 0L && (nowElapsed - lastBingeActionElapsedMs) < cooldownMs) return
            lastBingeActionElapsedMs = nowElapsed
        }
        Log.i(TAG, "Binge Velocity triggered (${decision.triggerReason}); enabling Greyscale friction")
        runCatching { ZenRuleManager.setGrayscaleEnabled(appContext, enabled = true) }
            .onFailure { Log.w(TAG, "Binge Velocity Greyscale trigger failed", it) }
    }

    private fun queryBingeEventsSafe(
        usm: UsageStatsManager,
        startWallMs: Long,
        endWallMs: Long,
        blockedTargets: Set<String>
    ): List<BingeEvent> = runCatching {
        if (endWallMs <= startWallMs) return emptyList()
        val usageEvents = usm.queryEvents(startWallMs, endWallMs) ?: return emptyList()
        val out = ArrayList<BingeEvent>(32)
        val cursor = UsageEvents.Event()
        var lastUnlockMs = -1L
        var lastForegroundPkg: String? = null
        while (usageEvents.hasNextEvent()) {
            if (!usageEvents.getNextEvent(cursor)) break
            val ts = cursor.timeStamp
            val pkg = cursor.packageName.orEmpty()
            when (cursor.eventType) {
                CircadianUsageEventsMath.KEYGUARD_HIDDEN,
                CircadianUsageEventsMath.SCREEN_INTERACTIVE -> {
                    if (lastUnlockMs < 0L || (ts - lastUnlockMs) >= UNLOCK_DEDUPE_WINDOW_MS) {
                        out.add(BingeEvent(EventType.UNLOCK, ts)); lastUnlockMs = ts
                    }
                }
                CircadianUsageEventsMath.ACTIVITY_RESUMED -> {
                    if (pkg.isNotEmpty() && pkg !in CircadianUsageEventsMath.DEFAULT_EXCLUDED_PACKAGES) {
                        if (blockedTargets.contains(pkg)) out.add(BingeEvent(EventType.RED_ATTEMPT, ts))
                        else if (lastForegroundPkg != null && lastForegroundPkg != pkg) out.add(BingeEvent(EventType.YELLOW_SWITCH, ts))
                        lastForegroundPkg = pkg
                    }
                }
            }
        }
        out
    }.getOrDefault(emptyList())

    private fun queryCircadianUsageReportSafe(usm: UsageStatsManager, windowStartWallMs: Long, nowWallMs: Long): CircadianUsageReport =
        CircadianUsageEventsMath.reconstructSinceBoundary(
            events = readRawUsageEventsSafe(usm, windowStartWallMs, nowWallMs),
            logicalDayStartMs = windowStartWallMs,
            nowMs = nowWallMs
        )

    private fun readRawUsageEventsSafe(usm: UsageStatsManager, startWallMs: Long, endWallMs: Long): List<RawUsageEvent> = runCatching {
        if (endWallMs <= startWallMs) return emptyList()
        val usageEvents = usm.queryEvents(startWallMs, endWallMs) ?: return emptyList()
        val out = ArrayList<RawUsageEvent>(128)
        val cursor = UsageEvents.Event()
        while (usageEvents.hasNextEvent()) {
            if (!usageEvents.getNextEvent(cursor)) break
            out.add(RawUsageEvent(cursor.timeStamp, cursor.eventType, cursor.packageName.orEmpty(), cursor.className))
        }
        out
    }.getOrDefault(emptyList())

    private fun isUserUnlocked(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked ?: true
    }.getOrDefault(false)
}
