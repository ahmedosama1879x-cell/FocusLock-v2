package com.focuslock.app.domain

/**
 * Daily active-engagement quota configuration for a single package.
 */
data class DailyAppQuota(
    val packageName: String,
    val limitActiveMs: Long,
    val warnAtPercent: Int = 80
)

enum class QuotaStatus {
    OK,
    WARNING,
    EXCEEDED
}

/**
 * Result of evaluating a [DailyAppQuota] against an [AppUsageSummary].
 */
data class QuotaEvaluation(
    val packageName: String,
    val usedActiveMs: Long,
    val passiveIdleMs: Long,
    val limitActiveMs: Long,
    val remainingActiveMs: Long,
    val percentUsed: Int,
    val status: QuotaStatus
)

/**
 * Pure Kotlin quota evaluator that measures usage strictly against [AppUsageSummary.activeEngagedMs]
 * so passive standby/reading time does not falsely burn daily app quotas.
 */
object UsageQuotaMath {

    fun evaluate(quota: DailyAppQuota, summary: AppUsageSummary?): QuotaEvaluation {
        val matchingSummary = summary?.takeIf { it.packageName == quota.packageName }
        val usedActiveMs = (matchingSummary?.activeEngagedMs ?: 0L).coerceAtLeast(0L)
        val passiveIdleMs = (matchingSummary?.passiveIdleMs ?: 0L).coerceAtLeast(0L)

        if (quota.limitActiveMs <= 0L) {
            return QuotaEvaluation(
                packageName = quota.packageName,
                usedActiveMs = usedActiveMs,
                passiveIdleMs = passiveIdleMs,
                limitActiveMs = 0L,
                remainingActiveMs = 0L,
                percentUsed = 100,
                status = QuotaStatus.EXCEEDED
            )
        }

        val limitMs = quota.limitActiveMs
        val remainingActiveMs = (limitMs - usedActiveMs).coerceAtLeast(0L)
        val percentUsed = computePercentUsed(usedActiveMs, limitMs)
        val warnThreshold = quota.warnAtPercent.coerceIn(0, 100)

        val status = when {
            usedActiveMs >= limitMs -> QuotaStatus.EXCEEDED
            percentUsed >= warnThreshold -> QuotaStatus.WARNING
            else -> QuotaStatus.OK
        }

        return QuotaEvaluation(
            packageName = quota.packageName,
            usedActiveMs = usedActiveMs,
            passiveIdleMs = passiveIdleMs,
            limitActiveMs = limitMs,
            remainingActiveMs = remainingActiveMs,
            percentUsed = percentUsed,
            status = status
        )
    }

    private fun computePercentUsed(usedMs: Long, limitMs: Long): Int {
        if (usedMs <= 0L) return 0
        val rawPercent = if (usedMs <= Long.MAX_VALUE / 100L) {
            (usedMs * 100L) / limitMs
        } else {
            ((usedMs.toDouble() / limitMs.toDouble()) * 100.0).toLong()
        }
        return rawPercent.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}
