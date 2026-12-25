package com.focuslock.app.domain

import kotlin.math.abs
import kotlin.math.round

/**
 * Privacy mode controlling whether raw package names and domains are replaced
 * with opaque aliases before serializing a daily usage digest.
 */
enum class DigestPrivacyMode {
    /** Default for Gemini API Free Tier: replaces packages and domains with opaque aliases (`APP_01`, `DOM_01`). */
    PSEUDONYMIZED_FREE_TIER,

    /** Explicit opt-in for paid/private tiers: preserves real package names and domains. */
    PLAINTEXT_PAID_TIER
}

/**
 * Pure JVM snapshot of a single day's FocusLock usage and guard telemetry.
 */
data class DailyMetricsSnapshot(
    val dateIso: String,
    val appSummaries: List<AppUsageSummary>,
    val darkRoomTriggerCount: Int,
    val quickBlockCount: Int,
    val hourlyRiskCounts: List<Int>,
    val resetTimerStreakDays: Int,
    val topDomains: List<Pair<String, Int>>,
    val nextDnsMonthlyQueryCount: Int = 0
) {
    init {
        require(hourlyRiskCounts.size == UsageDigestMath.HOURS_PER_DAY) {
            "hourlyRiskCounts must have exactly ${UsageDigestMath.HOURS_PER_DAY} entries, got ${hourlyRiskCounts.size}"
        }
    }
}

/**
 * Rolling 7-day and 28-day usage baseline computed from prior daily snapshots.
 */
data class RollingBaseline(
    val avgActiveMs7d: Long,
    val avgActiveMs28d: Long,
    val avgDarkRoomTriggers7d: Double,
    val activeDeltaPctVs7d: Double?,
    val nextDnsQuotaWarning: Boolean
)

/**
 * Serialized daily usage digest payload paired with its reversible alias table and baseline.
 */
data class UsageDigestResult(
    val jsonPayload: String,
    val aliasMap: Map<String, String>,
    val baseline: RollingBaseline,
    val payloadBytes: Int
)

/**
 * Pure Kotlin daily usage digest builder, pseudonymizer, and rolling baseline calculator.
 *
 * Zero Android SDK or `org.json` dependencies so all digest math is deterministically
 * testable on the JVM.
 */
object UsageDigestMath {

    const val HOURS_PER_DAY = 24
    const val NEXTDNS_QUOTA_WARNING_THRESHOLD = 250_000
    const val BASELINE_WINDOW_7D = 7
    const val BASELINE_WINDOW_28D = 28

    private const val MS_PER_MINUTE = 60_000L

    /**
     * Computes rolling 7-day and 28-day baselines from [historyLast28d] (excluding [today]).
     *
     * Returns `activeDeltaPctVs7d == null` when there is no prior 7-day history or when the
     * 7-day average active time is zero, preventing division-by-zero and `NaN`/`Infinity`.
     */
    fun computeBaseline(
        today: DailyMetricsSnapshot,
        historyLast28d: List<DailyMetricsSnapshot>
    ): RollingBaseline {
        val priorHistory = historyLast28d
            .filter { it.dateIso != today.dateIso }
            .sortedByDescending { it.dateIso }

        val window28 = priorHistory.take(BASELINE_WINDOW_28D)
        val window7 = priorHistory.take(BASELINE_WINDOW_7D)

        val avgActiveMs7d = if (window7.isEmpty()) {
            0L
        } else {
            window7.sumOf { totalActiveMs(it) } / window7.size
        }

        val avgActiveMs28d = if (window28.isEmpty()) {
            0L
        } else {
            window28.sumOf { totalActiveMs(it) } / window28.size
        }

        val avgDarkRoomTriggers7d = if (window7.isEmpty()) {
            0.0
        } else {
            window7.sumOf { it.darkRoomTriggerCount.coerceAtLeast(0) }.toDouble() / window7.size
        }

        val todayActiveMs = totalActiveMs(today)
        val activeDeltaPctVs7d = if (window7.isEmpty() || avgActiveMs7d <= 0L) {
            null
        } else {
            val delta = ((todayActiveMs - avgActiveMs7d).toDouble() / avgActiveMs7d.toDouble()) * 100.0
            delta.takeIf { it.isFinite() }
        }

        return RollingBaseline(
            avgActiveMs7d = avgActiveMs7d,
            avgActiveMs28d = avgActiveMs28d,
            avgDarkRoomTriggers7d = avgDarkRoomTriggers7d,
            activeDeltaPctVs7d = activeDeltaPctVs7d,
            nextDnsQuotaWarning = today.nextDnsMonthlyQueryCount >= NEXTDNS_QUOTA_WARNING_THRESHOLD
        )
    }

    /**
     * Builds a compact, safely escaped JSON daily digest for LLM or analytics ingestion.
     *
     * In [DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER], all raw package names and domain strings
     * are replaced with deterministic opaque aliases (`APP_01`, `DOM_01`, ...) and returned
     * separately in [UsageDigestResult.aliasMap].
     */
    fun buildDailyDigestJson(
        today: DailyMetricsSnapshot,
        historyLast28d: List<DailyMetricsSnapshot>,
        privacyMode: DigestPrivacyMode = DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER,
        maxTopApps: Int = 8,
        maxTopDomains: Int = 10
    ): UsageDigestResult {
        require(maxTopApps >= 0) { "maxTopApps must be >= 0, got $maxTopApps" }
        require(maxTopDomains >= 0) { "maxTopDomains must be >= 0, got $maxTopDomains" }

        val baseline = computeBaseline(today, historyLast28d)

        val sortedApps = today.appSummaries
            .sortedWith(
                compareByDescending<AppUsageSummary> { it.activeEngagedMs.coerceAtLeast(0L) }
                    .thenByDescending { it.passiveIdleMs.coerceAtLeast(0L) }
                    .thenBy { it.packageName }
            )
            .take(maxTopApps)

        val sortedDomains = today.topDomains
            .sortedWith(
                compareByDescending<Pair<String, Int>> { it.second.coerceAtLeast(0) }
                    .thenBy { it.first }
            )
            .take(maxTopDomains)

        val aliasMap = linkedMapOf<String, String>()
        val reverseAppAliases = hashMapOf<String, String>()
        val reverseDomainAliases = hashMapOf<String, String>()

        fun appLabel(packageName: String): String {
            if (privacyMode == DigestPrivacyMode.PLAINTEXT_PAID_TIER) return packageName
            return reverseAppAliases.getOrPut(packageName) {
                val alias = "APP_${(reverseAppAliases.size + 1).toString().padStart(2, '0')}"
                aliasMap[alias] = packageName
                alias
            }
        }

        fun domainLabel(domain: String): String {
            if (privacyMode == DigestPrivacyMode.PLAINTEXT_PAID_TIER) return domain
            return reverseDomainAliases.getOrPut(domain) {
                val alias = "DOM_${(reverseDomainAliases.size + 1).toString().padStart(2, '0')}"
                aliasMap[alias] = domain
                alias
            }
        }

        val totalActiveMin = msToMinutes(totalActiveMs(today))
        val totalPassiveIdleMin = msToMinutes(totalPassiveIdleMs(today))

        val sb = StringBuilder(1024)
        sb.append('{')
        sb.append("\"date\":\"").append(escapeJson(today.dateIso)).append("\",")
        sb.append("\"privacy\":\"").append(privacyMode.name).append("\",")
        sb.append("\"total_active_min\":").append(totalActiveMin).append(',')
        sb.append("\"total_passive_idle_min\":").append(totalPassiveIdleMin).append(',')
        sb.append("\"dark_room_triggers\":").append(today.darkRoomTriggerCount.coerceAtLeast(0)).append(',')
        sb.append("\"quick_blocks\":").append(today.quickBlockCount.coerceAtLeast(0)).append(',')
        sb.append("\"reset_streak_days\":").append(today.resetTimerStreakDays.coerceAtLeast(0)).append(',')
        sb.append("\"nextdns_queries_month\":").append(today.nextDnsMonthlyQueryCount.coerceAtLeast(0)).append(',')
        sb.append("\"nextdns_quota_warning\":").append(baseline.nextDnsQuotaWarning).append(',')

        sb.append("\"baseline\":{")
        sb.append("\"avg_active_min_7d\":").append(msToMinutes(baseline.avgActiveMs7d)).append(',')
        sb.append("\"avg_active_min_28d\":").append(msToMinutes(baseline.avgActiveMs28d)).append(',')
        sb.append("\"avg_dark_room_7d\":").append(formatOneDecimal(baseline.avgDarkRoomTriggers7d)).append(',')
        sb.append("\"active_delta_pct_vs_7d\":")
        if (baseline.activeDeltaPctVs7d == null) {
            sb.append("null")
        } else {
            sb.append(formatOneDecimal(baseline.activeDeltaPctVs7d))
        }
        sb.append("},")

        sb.append("\"hourly_risk\":[")
        today.hourlyRiskCounts.forEachIndexed { index, count ->
            if (index > 0) sb.append(',')
            sb.append(count.coerceAtLeast(0))
        }
        sb.append("],")

        sb.append("\"top_apps\":[")
        sortedApps.forEachIndexed { index, summary ->
            if (index > 0) sb.append(',')
            val label = appLabel(summary.packageName)
            sb.append("{\"app\":\"").append(escapeJson(label)).append("\",")
            sb.append("\"active_min\":").append(msToMinutes(summary.activeEngagedMs)).append(',')
            sb.append("\"passive_idle_min\":").append(msToMinutes(summary.passiveIdleMs)).append(',')
            sb.append("\"sessions\":").append(summary.sessionCount.coerceAtLeast(0)).append('}')
        }
        sb.append("],")

        sb.append("\"top_domains\":[")
        sortedDomains.forEachIndexed { index, (domain, hits) ->
            if (index > 0) sb.append(',')
            val label = domainLabel(domain)
            sb.append("{\"domain\":\"").append(escapeJson(label)).append("\",")
            sb.append("\"hits\":").append(hits.coerceAtLeast(0)).append('}')
        }
        sb.append("]}")

        val payload = sb.toString()
        return UsageDigestResult(
            jsonPayload = payload,
            aliasMap = aliasMap.toMap(),
            baseline = baseline,
            payloadBytes = payload.toByteArray(Charsets.UTF_8).size
        )
    }

    internal fun escapeJson(raw: String): String {
        val out = StringBuilder(raw.length + 8)
        for (ch in raw) {
            when (ch) {
                '\"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    val code = ch.code
                    if (code < 0x20) {
                        out.append("\\u00")
                        out.append(HEX_DIGITS[(code ushr 4) and 0xF])
                        out.append(HEX_DIGITS[code and 0xF])
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        return out.toString()
    }

    private fun totalActiveMs(snapshot: DailyMetricsSnapshot): Long =
        snapshot.appSummaries.sumOf { it.activeEngagedMs.coerceAtLeast(0L) }

    private fun totalPassiveIdleMs(snapshot: DailyMetricsSnapshot): Long =
        snapshot.appSummaries.sumOf { it.passiveIdleMs.coerceAtLeast(0L) }

    private fun msToMinutes(ms: Long): Long =
        ms.coerceAtLeast(0L) / MS_PER_MINUTE

    private fun formatOneDecimal(value: Double): String {
        if (!value.isFinite()) return "null"
        val scaled = round(value * 10.0).toLong()
        val negative = scaled < 0L
        val absScaled = abs(scaled)
        val whole = absScaled / 10L
        val frac = absScaled % 10L
        val sign = if (negative && absScaled > 0L) "-" else ""
        return "$sign$whole.$frac"
    }

    private const val HEX_DIGITS = "0123456789abcdef"
}
