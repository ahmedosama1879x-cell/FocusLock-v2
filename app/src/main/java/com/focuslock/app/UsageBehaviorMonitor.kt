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
import com.focuslock.app.domain.DailyAppQuota
import com.focuslock.app.domain.EventType
import com.focuslock.app.domain.QuotaEvaluation
import com.focuslock.app.domain.RawUsageEvent
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import com.focuslock.app.domain.UsageQuotaMath
import com.focuslock.app.domain.UsageSessionReconstructor
import java.time.ZonedDateTime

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
    val quotaEvaluations: List<QuotaEvaluation> = emptyList()
)

data class BingeToggleResult(
    val success: Boolean,
    val isArmed: Boolean,
    val message: String
)

/**
 * Live `PACKAGE_USAGE_STATS` monitor feeding real foreground switches & unlocks into
 * [BingeVelocityMath] and computing per-app daily usage since the `04:30` circadian boundary
 * via [UsageQuotaMath].
 *
 * Every `UsageStatsManager` call is safely guarded by [hasUsageAccess] + `runCatching`.
 */
object UsageBehaviorMonitor {

    const val TAG = "FocusLockBehavior"

    private const val UNLOCK_DEDUPE_WINDOW_MS = 2_000L
    private const val DEFAULT_MONITORED_APP_QUOTA_MS = 60L * 60L * 1_000L

    private val IGNORED_SWITCH_PACKAGES: Set<String> = setOf(
        "com.focuslock.app",
        "com.focus.launcher",
        "com.sec.android.app.launcher",
        "com.android.systemui",
        "android"
    )

    private val monitorLock = Any()

    @Volatile
    private var lastBingeActionElapsedMs: Long = 0L

    fun hasUsageAccess(context: Context): Boolean = runCatching {
        val appContext = context.applicationContext
        val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName
            )
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun setBingeVelocityArmed(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): BingeToggleResult {
        val appContext = context.applicationContext
        synchronized(monitorLock) {
            val currentlyArmed = WatchdogPreferences.isBingeVelocityEnabledDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
                appContext,
                CooldownManager.LOCK_KEY_BINGE_VELOCITY
            )
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val decision = ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = currentlyArmed,
                requestedEnabled = enabled,
                cardCooldownLockArmed = cardLockArmed,
                coreTimerArmed = coreTimerArmed,
                forceEmergencyClear = forceEmergencyClear
            )
            if (decision == ShieldMutationDecision.REJECT_LOCKED) {
                val reason = ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)
                return BingeToggleResult(
                    success = false,
                    isArmed = true,
                    message = "Binge Velocity is LOCKED ON ($reason)."
                )
            }
            WatchdogPreferences.setBingeVelocityEnabledDirectBoot(appContext, enabled)
            if (!enabled) {
                lastBingeActionElapsedMs = 0L
            }
            Log.i(TAG, "setBingeVelocityArmed($enabled, emergency=$forceEmergencyClear)")
            return BingeToggleResult(
                success = true,
                isArmed = enabled,
                message = if (enabled) {
                    "Binge Velocity armed (4 unlocks / 3 switches in 10m -> 15m cooldown + Greyscale)."
                } else {
                    "Binge Velocity disarmed."
                }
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
        val circadianWindow = UsageQuotaMath.circadianDayWindow(
            nowWallMs = nowWallMs,
            zoneOffsetMinutes = zoneOffsetMinutes,
            resetMinuteOfDay = UsageQuotaMath.DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY
        )
        val isBingeArmed = WatchdogPreferences.isBingeVelocityEnabledDirectBoot(appContext)
        val isBingeCardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            appContext,
            CooldownManager.LOCK_KEY_BINGE_VELOCITY
        )
        val isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val isBingeEffectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(isBingeCardLockArmed, isCoreTimerArmed)
        val hasAccess = hasUsageAccess(appContext)

        if (!hasAccess || !isUserUnlocked(appContext)) {
            return BehaviorUsageSnapshot(
                hasUsageAccess = hasAccess,
                isBingeArmed = isBingeArmed,
                isBingeCardLockArmed = isBingeCardLockArmed,
                isCoreTimerArmed = isCoreTimerArmed,
                isBingeEffectivelyLocked = isBingeEffectivelyLocked,
                circadianWindow = circadianWindow,
                bingeDecision = BingeVelocityMath.evaluate(emptyList(), nowWallMs, config)
            )
        }

        val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        if (usm == null) {
            return BehaviorUsageSnapshot(
                hasUsageAccess = true,
                isBingeArmed = isBingeArmed,
                isBingeCardLockArmed = isBingeCardLockArmed,
                isCoreTimerArmed = isCoreTimerArmed,
                isBingeEffectivelyLocked = isBingeEffectivelyLocked,
                circadianWindow = circadianWindow,
                bingeDecision = BingeVelocityMath.evaluate(emptyList(), nowWallMs, config)
            )
        }

        val blockedTargets = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext) +
            WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)

        val bingeWindowStart = (nowWallMs - config.windowMs).coerceAtLeast(0L)
        val bingeEvents = queryBingeEventsSafe(usm, bingeWindowStart, nowWallMs, blockedTargets)
        val bingeDecision = BingeVelocityMath.evaluate(bingeEvents, nowWallMs, config)

        if (enforceIfTriggered && isBingeArmed && bingeDecision.triggered && bingeDecision.suggestGrayscale) {
            maybeEnforceBingeCooldown(appContext, bingeDecision)
        }

        val summaries = queryCircadianUsageSummariesSafe(usm, circadianWindow.windowStartWallMs, nowWallMs)
        val totalActiveMs = summaries.sumOf { it.activeEngagedMs }
        val topApps = summaries.take(3)
        val quotaEvals = topApps.map { summary ->
            UsageQuotaMath.evaluate(
                quota = DailyAppQuota(
                    packageName = summary.packageName,
                    limitActiveMs = DEFAULT_MONITORED_APP_QUOTA_MS
                ),
                summary = summary
            )
        }

        return BehaviorUsageSnapshot(
            hasUsageAccess = true,
            isBingeArmed = isBingeArmed,
            isBingeCardLockArmed = isBingeCardLockArmed,
            isCoreTimerArmed = isCoreTimerArmed,
            isBingeEffectivelyLocked = isBingeEffectivelyLocked,
            circadianWindow = circadianWindow,
            bingeDecision = bingeDecision,
            totalActiveTodayMs = totalActiveMs,
            topCircadianApps = topApps,
            quotaEvaluations = quotaEvals
        )
    }

    private fun maybeEnforceBingeCooldown(appContext: Context, decision: BingeVelocityDecision) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val cooldownMs = decision.recommendedCooldownMs.coerceAtLeast(BingeVelocityMath.MIN_COOLDOWN_MS)
        synchronized(monitorLock) {
            if (lastBingeActionElapsedMs > 0L && (nowElapsed - lastBingeActionElapsedMs) < cooldownMs) {
                return
            }
            lastBingeActionElapsedMs = nowElapsed
        }
        Log.i(TAG, "Binge Velocity triggered (${decision.triggerReason}); enabling Greyscale friction")
        runCatching {
            ZenRuleManager.setGrayscaleEnabled(appContext, enabled = true)
        }.onFailure { err ->
            Log.w(TAG, "Binge Velocity Greyscale trigger failed", err)
        }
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
                UsageSessionReconstructor.KEYGUARD_HIDDEN,
                UsageSessionReconstructor.SCREEN_INTERACTIVE -> {
                    if (lastUnlockMs < 0L || (ts - lastUnlockMs) >= UNLOCK_DEDUPE_WINDOW_MS) {
                        out.add(BingeEvent(EventType.UNLOCK, ts))
                        lastUnlockMs = ts
                    }
                }

                UsageSessionReconstructor.ACTIVITY_RESUMED -> {
                    if (pkg.isNotEmpty() && !IGNORED_SWITCH_PACKAGES.contains(pkg)) {
                        if (blockedTargets.contains(pkg)) {
                            out.add(BingeEvent(EventType.RED_ATTEMPT, ts))
                        } else if (lastForegroundPkg != null && lastForegroundPkg != pkg) {
                            out.add(BingeEvent(EventType.YELLOW_SWITCH, ts))
                        }
                        lastForegroundPkg = pkg
                    }
                }
            }
        }
        out
    }.getOrDefault(emptyList())

    private fun queryCircadianUsageSummariesSafe(
        usm: UsageStatsManager,
        windowStartWallMs: Long,
        nowWallMs: Long
    ): List<AppUsageSummary> = runCatching {
        if (nowWallMs <= windowStartWallMs) return emptyList()
        val usageEvents = usm.queryEvents(windowStartWallMs, nowWallMs)
        val rawEvents = ArrayList<RawUsageEvent>(128)
        if (usageEvents != null) {
            val cursor = UsageEvents.Event()
            while (usageEvents.hasNextEvent()) {
                if (!usageEvents.getNextEvent(cursor)) break
                rawEvents.add(
                    RawUsageEvent(
                        timestampMs = cursor.timeStamp,
                        eventType = cursor.eventType,
                        packageName = cursor.packageName.orEmpty(),
                        className = cursor.className
                    )
                )
            }
        }
        if (rawEvents.isNotEmpty()) {
            val sessions = UsageSessionReconstructor.reconstruct(rawEvents, windowEndMs = nowWallMs)
            val reconstructed = UsageSessionReconstructor.summarizeByPackage(sessions)
                .filter { !IGNORED_SWITCH_PACKAGES.contains(it.packageName) && it.activeEngagedMs > 0L }
            if (reconstructed.isNotEmpty()) return reconstructed
        }
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, windowStartWallMs, nowWallMs)
            .orEmpty()
        stats
            .filter { !IGNORED_SWITCH_PACKAGES.contains(it.packageName) && it.totalTimeInForeground > 0L }
            .groupBy { it.packageName }
            .map { (pkg, entries) ->
                val fgMs = entries.sumOf { it.totalTimeInForeground }
                val longestMs = entries.maxOfOrNull { it.totalTimeInForeground } ?: fgMs
                AppUsageSummary(
                    packageName = pkg,
                    activeEngagedMs = fgMs,
                    passiveIdleMs = 0L,
                    sessionCount = entries.size,
                    longestActiveMs = longestMs
                )
            }
            .sortedByDescending { it.activeEngagedMs }
    }.getOrDefault(emptyList())

    private fun isUserUnlocked(context: Context): Boolean = runCatching {
        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
        um?.isUserUnlocked ?: true
    }.getOrDefault(false)
}
