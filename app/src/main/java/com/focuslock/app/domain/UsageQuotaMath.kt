package com.focuslock.app.domain

import java.time.LocalDate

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

    const val DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY: Int = 270
    const val MIN_RESET_MINUTE_OF_DAY: Int = 0
    const val MAX_RESET_MINUTE_OF_DAY: Int = 1439
    const val MILLIS_PER_MINUTE: Long = 60_000L
    const val MILLIS_PER_DAY: Long = 86_400_000L
    const val MIN_ZONE_OFFSET_MINUTES: Int = -18 * 60
    const val MAX_ZONE_OFFSET_MINUTES: Int = 18 * 60

    /**
     * Computes the circadian daily quota window for [nowWallMs] in a deterministic fixed
     * [zoneOffsetMinutes] using [resetMinuteOfDay] (default `270` = `04:30`, clamped to `0..1439`).
     *
     * Timestamps between `00:00` and the circadian reset hour remain on the previous logical day
     * so waiting past midnight never grants a premature fresh quota.
     */
    fun circadianDayWindow(
        nowWallMs: Long,
        zoneOffsetMinutes: Int = 0,
        resetMinuteOfDay: Int = DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY
    ): CircadianDayWindow {
        require(nowWallMs >= 0L) { "nowWallMs must be >= 0" }
        val clampedResetMinute = resetMinuteOfDay.coerceIn(
            MIN_RESET_MINUTE_OF_DAY,
            MAX_RESET_MINUTE_OF_DAY
        )
        val clampedOffsetMinutes = zoneOffsetMinutes.coerceIn(
            MIN_ZONE_OFFSET_MINUTES,
            MAX_ZONE_OFFSET_MINUTES
        )
        val offsetMs = clampedOffsetMinutes.toLong() * MILLIS_PER_MINUTE
        val resetOffsetMs = clampedResetMinute.toLong() * MILLIS_PER_MINUTE
        val shiftedLocalMs = nowWallMs + offsetMs - resetOffsetMs
        val logicalEpochDay = Math.floorDiv(shiftedLocalMs, MILLIS_PER_DAY)
        val elapsedInLogicalDayMs = Math.floorMod(shiftedLocalMs, MILLIS_PER_DAY)
        val windowStartWallMs = nowWallMs - elapsedInLogicalDayMs
        val remainingUntilResetMs = MILLIS_PER_DAY - elapsedInLogicalDayMs
        val nextResetWallMs = windowStartWallMs + MILLIS_PER_DAY

        return CircadianDayWindow(
            logicalDayKey = LocalDate.ofEpochDay(logicalEpochDay).toString(),
            windowStartWallMs = windowStartWallMs,
            nextResetWallMs = nextResetWallMs,
            remainingUntilResetMs = remainingUntilResetMs,
            effectiveResetMinuteOfDay = clampedResetMinute
        )
    }

    fun circadianQuotaDayKey(
        nowWallMs: Long,
        zoneOffsetMinutes: Int = 0,
        resetMinuteOfDay: Int = DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY
    ): String = circadianDayWindow(
        nowWallMs = nowWallMs,
        zoneOffsetMinutes = zoneOffsetMinutes,
        resetMinuteOfDay = resetMinuteOfDay
    ).logicalDayKey

    fun remainingMsUntilCircadianReset(
        nowWallMs: Long,
        zoneOffsetMinutes: Int = 0,
        resetMinuteOfDay: Int = DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY
    ): Long = circadianDayWindow(
        nowWallMs = nowWallMs,
        zoneOffsetMinutes = zoneOffsetMinutes,
        resetMinuteOfDay = resetMinuteOfDay
    ).remainingUntilResetMs
}

/**
 * Logical circadian quota day bounds and countdown to the next circadian reset.
 */
data class CircadianDayWindow(
    val logicalDayKey: String,
    val windowStartWallMs: Long,
    val nextResetWallMs: Long,
    val remainingUntilResetMs: Long,
    val effectiveResetMinuteOfDay: Int
)
