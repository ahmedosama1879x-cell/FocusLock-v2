package com.focuslock.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.UserManager
import android.util.Log
import com.focuslock.app.domain.DailyMetricsSnapshot
import com.focuslock.app.domain.RawUsageEvent
import com.focuslock.app.domain.ReconstructConfig
import com.focuslock.app.domain.UsageDigestMath
import com.focuslock.app.domain.UsageSessionReconstructor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * Optional guard & DNS counters merged into a reconstructed [DailyMetricsSnapshot].
 */
data class DailySupplementalMetrics(
    val darkRoomTriggerCount: Int = 0,
    val quickBlockCount: Int = 0,
    val hourlyRiskCounts: List<Int> = List(UsageDigestMath.HOURS_PER_DAY) { 0 },
    val resetTimerStreakDays: Int = 0,
    val topDomains: List<Pair<String, Int>> = emptyList(),
    val nextDnsMonthlyQueryCount: Int = 0
)

/**
 * Outcome of a single off-main-thread telemetry capture attempt.
 */
sealed class TelemetryCaptureResult {
    data class Captured(
        val snapshot: DailyMetricsSnapshot,
        val rawEventCount: Int,
        val sessionCount: Int,
        val usedApi35Query: Boolean
    ) : TelemetryCaptureResult()

    data class Skipped(val reason: String) : TelemetryCaptureResult()
}

/**
 * Android 15 [UsageEventsQuery]-backed telemetry reader with safe `< API 35` fallback.
 *
 * Strictly executes on [Dispatchers.IO], guards Direct Boot / locked-screen states,
 * feeds raw events into [UsageSessionReconstructor], and never logs package names or domains.
 */
object UsageTelemetryEngine {

    const val TAG = "FocusLockUsage"

    /**
     * Exact 10 event types tracked by [UsageSessionReconstructor].
     */
    val TRACKED_EVENT_TYPES: IntArray = intArrayOf(
        UsageSessionReconstructor.ACTIVITY_RESUMED,       // 1
        UsageSessionReconstructor.ACTIVITY_PAUSED,        // 2
        UsageSessionReconstructor.USER_INTERACTION,       // 7
        UsageSessionReconstructor.SCREEN_INTERACTIVE,     // 15
        UsageSessionReconstructor.SCREEN_NON_INTERACTIVE, // 16
        UsageSessionReconstructor.KEYGUARD_SHOWN,         // 17
        UsageSessionReconstructor.KEYGUARD_HIDDEN,        // 18
        UsageSessionReconstructor.ACTIVITY_STOPPED,       // 23
        UsageSessionReconstructor.DEVICE_SHUTDOWN,        // 26
        UsageSessionReconstructor.DEVICE_STARTUP          // 27
    )

    private val TRACKED_EVENT_TYPE_SET: Set<Int> = TRACKED_EVENT_TYPES.toSet()

    /**
     * Returns true when `PACKAGE_USAGE_STATS` (`android:get_usage_stats`) is currently allowed
     * for FocusLock. Safe to call on any API level >= 26.
     */
    fun hasUsageStatsAccess(context: Context): Boolean {
        return runCatching {
            val appOps = context.applicationContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    /**
     * Reconstructs a [DailyMetricsSnapshot] for [date] strictly on [Dispatchers.IO].
     *
     * - Skips cleanly when the user is still in Direct Boot (locked credential storage).
     * - Skips live polling when the screen is non-interactive (`PowerManager.isInteractive == false`),
     *   unless reconstructing a completed past day (`date.isBefore(LocalDate.now(zoneId))`).
     * - Handles `UsageStatsManager.queryEvents(...) == null` cleanly (Android 11+ locked/Direct Boot).
     * - Optionally persists the resulting snapshot into [UsageTelemetryStore].
     */
    suspend fun captureDaySnapshot(
        context: Context,
        date: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        config: ReconstructConfig = ReconstructConfig(),
        supplemental: DailySupplementalMetrics = DailySupplementalMetrics(),
        persistToStore: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): TelemetryCaptureResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val today = LocalDate.now(zoneId)
        val isPastDay = date.isBefore(today)

        if (!isUserUnlocked(appContext)) {
            Log.i(TAG, "capture skipped: user locked (Direct Boot), date=${date}")
            return@withContext TelemetryCaptureResult.Skipped("user_locked_direct_boot")
        }

        if (!isPastDay && !isScreenInteractive(appContext)) {
            Log.i(TAG, "capture skipped: screen non-interactive for live day, date=${date}")
            return@withContext TelemetryCaptureResult.Skipped("screen_non_interactive")
        }

        val usageStatsManager =
            appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        if (usageStatsManager == null) {
            Log.w(TAG, "capture skipped: UsageStatsManager unavailable")
            return@withContext TelemetryCaptureResult.Skipped("usage_stats_service_unavailable")
        }

        val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val nextDayStartMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val windowEndMs = if (isPastDay) {
            nextDayStartMs
        } else {
            minOf(nowMs, nextDayStartMs).coerceAtLeast(dayStartMs)
        }

        if (windowEndMs <= dayStartMs) {
            Log.i(TAG, "capture skipped: empty time window, date=${date}")
            return@withContext TelemetryCaptureResult.Skipped("empty_window")
        }

        val usedApi35Query = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        val usageEvents: UsageEvents? = try {
            if (usedApi35Query) {
                val query = UsageEventsQuery.Builder(dayStartMs, windowEndMs)
                    .setEventTypes(*TRACKED_EVENT_TYPES)
                    .build()
                usageStatsManager.queryEvents(query)
            } else {
                usageStatsManager.queryEvents(dayStartMs, windowEndMs)
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "capture skipped: usage stats permission denied")
            return@withContext TelemetryCaptureResult.Skipped("permission_denied")
        } catch (t: Throwable) {
            Log.w(TAG, "capture failed: queryEvents error (${t.javaClass.simpleName})")
            return@withContext TelemetryCaptureResult.Skipped("query_error")
        }

        if (usageEvents == null) {
            // Android 11+ returns null when device is locked or Direct Boot has not unlocked.
            Log.i(TAG, "capture skipped: queryEvents returned null, date=${date}")
            return@withContext TelemetryCaptureResult.Skipped("query_events_null")
        }

        val rawEvents = drainEvents(usageEvents, filterTypes = !usedApi35Query)
        val sessions = UsageSessionReconstructor.reconstruct(
            events = rawEvents,
            windowEndMs = windowEndMs,
            config = config
        )
        val summaries = UsageSessionReconstructor.summarizeByPackage(sessions)

        val normalizedHourlyRisk = if (supplemental.hourlyRiskCounts.size == UsageDigestMath.HOURS_PER_DAY) {
            supplemental.hourlyRiskCounts
        } else {
            List(UsageDigestMath.HOURS_PER_DAY) { idx ->
                supplemental.hourlyRiskCounts.getOrElse(idx) { 0 }.coerceAtLeast(0)
            }
        }

        val snapshot = DailyMetricsSnapshot(
            dateIso = date.toString(),
            appSummaries = summaries,
            darkRoomTriggerCount = supplemental.darkRoomTriggerCount.coerceAtLeast(0),
            quickBlockCount = supplemental.quickBlockCount.coerceAtLeast(0),
            hourlyRiskCounts = normalizedHourlyRisk,
            resetTimerStreakDays = supplemental.resetTimerStreakDays.coerceAtLeast(0),
            topDomains = supplemental.topDomains,
            nextDnsMonthlyQueryCount = supplemental.nextDnsMonthlyQueryCount.coerceAtLeast(0)
        )

        if (persistToStore) {
            UsageTelemetryStore.saveSnapshot(appContext, snapshot)
        }

        Log.i(
            TAG,
            "captured date=${snapshot.dateIso} api35=$usedApi35Query " +
                "events=${rawEvents.size} sessions=${sessions.size} apps=${summaries.size}"
        )

        TelemetryCaptureResult.Captured(
            snapshot = snapshot,
            rawEventCount = rawEvents.size,
            sessionCount = sessions.size,
            usedApi35Query = usedApi35Query
        )
    }

    /**
     * Reconstructs and stores any missing completed past days within the last [daysBack] days
     * (capped at 10 days to match Android's raw `UsageEvents` retention window).
     *
     * Runs strictly on [Dispatchers.IO]. Returns the count of newly captured days.
     */
    suspend fun backfillCompletedDays(
        context: Context,
        daysBack: Int = 7,
        zoneId: ZoneId = ZoneId.systemDefault(),
        config: ReconstructConfig = ReconstructConfig()
    ): Int = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return@withContext 0

        val clampedDays = daysBack.coerceIn(1, 10)
        val existingDates = UsageTelemetryStore.loadAllSnapshots(appContext)
            .mapTo(HashSet()) { it.dateIso }
        val today = LocalDate.now(zoneId)
        var capturedCount = 0

        for (offset in 1..clampedDays) {
            val targetDate = today.minusDays(offset.toLong())
            if (targetDate.toString() in existingDates) continue
            val result = captureDaySnapshot(
                context = appContext,
                date = targetDate,
                zoneId = zoneId,
                config = config,
                persistToStore = true
            )
            if (result is TelemetryCaptureResult.Captured) {
                capturedCount++
            }
        }

        Log.i(TAG, "backfill completed: newlyCaptured=$capturedCount windowDays=$clampedDays")
        capturedCount
    }

    private fun drainEvents(
        usageEvents: UsageEvents,
        filterTypes: Boolean
    ): List<RawUsageEvent> {
        val events = ArrayList<RawUsageEvent>(256)
        val cursor = UsageEvents.Event()
        while (usageEvents.hasNextEvent()) {
            if (!usageEvents.getNextEvent(cursor)) break
            val type = cursor.eventType
            if (filterTypes && type !in TRACKED_EVENT_TYPE_SET) continue
            val pkg = cursor.packageName ?: ""
            events.add(
                RawUsageEvent(
                    timestampMs = cursor.timeStamp,
                    eventType = type,
                    packageName = pkg,
                    className = cursor.className
                )
            )
        }
        return events
    }

    private fun isUserUnlocked(context: Context): Boolean {
        return runCatching {
            val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
            userManager?.isUserUnlocked ?: true
        }.getOrDefault(false)
    }

    private fun isScreenInteractive(context: Context): Boolean {
        return runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isInteractive ?: true
        }.getOrDefault(true)
    }
}
