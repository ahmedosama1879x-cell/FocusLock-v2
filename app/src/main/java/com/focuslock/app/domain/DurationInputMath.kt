package com.focuslock.app.domain

import java.util.Locale

enum class DurationValidationError {
    NONE,
    EMPTY_OR_INVALID,
    MINUTES_OUT_OF_RANGE,
    ZERO_DURATION,
    BELOW_MIN,
    ABOVE_MAX,
    NOT_UPWARD_EXTENSION
}

data class DurationInputEvaluation(
    val parsedMs: Long?,
    val clampedMs: Long?,
    val isValid: Boolean,
    val error: DurationValidationError,
    val errorMessage: String? = null
)

/**
 * Pure-JVM numeric `HH:MM` duration parsing, clamping, formatting, and upward-only validation
 * for Digital Detox manual sessions and Timer Lock bars. Zero `android.*` dependencies.
 */
object DurationInputMath {

    const val MS_PER_SECOND = 1_000L
    const val MS_PER_MINUTE = 60L * MS_PER_SECOND
    const val MS_PER_HOUR = 60L * MS_PER_MINUTE
    const val MS_PER_DAY = 24L * MS_PER_HOUR
    const val MAX_MINUTES_PART = 59L

    fun maxHourDigits(maxDurationMs: Long): Int {
        val maxHours = (maxDurationMs.coerceAtLeast(0L) / MS_PER_HOUR).coerceAtLeast(0L)
        return maxHours.toString().length.coerceIn(2, 4)
    }

    fun splitHoursAndMinutes(durationMs: Long): Pair<Int, Int> {
        val totalMinutes = durationMs.coerceAtLeast(0L) / MS_PER_MINUTE
        val hours = (totalMinutes / 60L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val minutes = (totalMinutes % 60L).toInt()
        return hours to minutes
    }

    fun formatHourPart(durationMs: Long): String {
        val hours = splitHoursAndMinutes(durationMs).first
        return String.format(Locale.US, "%02d", hours)
    }

    fun formatMinutePart(durationMs: Long): String {
        val minutes = splitHoursAndMinutes(durationMs).second
        return String.format(Locale.US, "%02d", minutes)
    }

    fun formatDurationCompact(durationMs: Long): String {
        val safeMs = durationMs.coerceAtLeast(MS_PER_SECOND)
        if (safeMs < MS_PER_MINUTE) {
            return "${safeMs / MS_PER_SECOND}s"
        }
        val totalMinutes = safeMs / MS_PER_MINUTE
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours >= 48L && hours % 24L == 0L && mins == 0L -> "${hours / 24L}d"
            hours > 0L && mins > 0L -> "${hours}h ${mins}m"
            hours > 0L -> "${hours}h"
            else -> "${mins}m"
        }
    }

    fun clampDurationMs(durationMs: Long, minDurationMs: Long, maxDurationMs: Long): Long {
        val safeMin = minDurationMs.coerceAtLeast(MS_PER_SECOND)
        val safeMax = maxDurationMs.coerceAtLeast(safeMin)
        return durationMs.coerceIn(safeMin, safeMax)
    }

    fun resolveEffectiveLockedDurationMs(
        isLocked: Boolean,
        armedDurationMs: Long?,
        preferredDurationMs: Long,
        pendingCooldownDurationMs: Long? = null
    ): Long {
        if (!isLocked) return preferredDurationMs.coerceAtLeast(MS_PER_SECOND)
        val lockedMs = maxOf(pendingCooldownDurationMs ?: 0L, armedDurationMs ?: 0L)
        return (if (lockedMs > 0L) lockedMs else preferredDurationMs).coerceAtLeast(MS_PER_SECOND)
    }

    /**
     * Parses raw `HH` and `MM` numeric strings, validates minute range (00–59), enforces
     * `[minDurationMs, maxDurationMs]` bounds with overflow-safe arithmetic, and enforces
     * strict upward-only extension when [lockedFloorMs] is non-null.
     */
    fun evaluateCustomDuration(
        hourText: String,
        minuteText: String,
        minDurationMs: Long,
        maxDurationMs: Long,
        lockedFloorMs: Long? = null
    ): DurationInputEvaluation {
        val safeMin = minDurationMs.coerceAtLeast(MS_PER_SECOND)
        val safeMax = maxDurationMs.coerceAtLeast(safeMin)
        val hRaw = hourText.trim()
        val mRaw = minuteText.trim()
        if (hRaw.isEmpty() && mRaw.isEmpty()) {
            return invalid(DurationValidationError.EMPTY_OR_INVALID, "Enter HH:MM duration")
        }
        val hours = if (hRaw.isEmpty()) 0L else hRaw.toLongOrNull()
        val minutes = if (mRaw.isEmpty()) 0L else mRaw.toLongOrNull()
        if (hours == null || minutes == null || hours < 0L || minutes < 0L) {
            return invalid(DurationValidationError.EMPTY_OR_INVALID, "Digits only (HH:MM)")
        }
        if (minutes > MAX_MINUTES_PART) {
            return invalid(DurationValidationError.MINUTES_OUT_OF_RANGE, "Minutes must be 00–59")
        }
        val rawMs = computeDurationMsSafe(hours, minutes)
        if (rawMs <= 0L) {
            return DurationInputEvaluation(
                parsedMs = 0L,
                clampedMs = safeMin,
                isValid = false,
                error = DurationValidationError.ZERO_DURATION,
                errorMessage = "Duration must be at least ${formatDurationCompact(safeMin)}"
            )
        }
        if (rawMs < safeMin) {
            return DurationInputEvaluation(
                parsedMs = rawMs,
                clampedMs = safeMin,
                isValid = false,
                error = DurationValidationError.BELOW_MIN,
                errorMessage = "Min ${formatDurationCompact(safeMin)}"
            )
        }
        if (rawMs > safeMax) {
            return DurationInputEvaluation(
                parsedMs = rawMs,
                clampedMs = safeMax,
                isValid = false,
                error = DurationValidationError.ABOVE_MAX,
                errorMessage = "Max ${formatDurationCompact(safeMax)}"
            )
        }
        if (lockedFloorMs != null && !CooldownMath.isUpwardRatchet(rawMs, lockedFloorMs)) {
            return DurationInputEvaluation(
                parsedMs = rawMs,
                clampedMs = rawMs,
                isValid = false,
                error = DurationValidationError.NOT_UPWARD_EXTENSION,
                errorMessage = "Must exceed ${formatDurationCompact(lockedFloorMs)} (upward only)"
            )
        }
        return DurationInputEvaluation(
            parsedMs = rawMs,
            clampedMs = rawMs,
            isValid = true,
            error = DurationValidationError.NONE,
            errorMessage = null
        )
    }

    private fun computeDurationMsSafe(hours: Long, minutes: Long): Long {
        val maxHoursBeforeOverflow = Long.MAX_VALUE / MS_PER_HOUR
        if (hours >= maxHoursBeforeOverflow) return Long.MAX_VALUE
        val hourMs = hours * MS_PER_HOUR
        val minMs = minutes * MS_PER_MINUTE
        return if (Long.MAX_VALUE - hourMs < minMs) Long.MAX_VALUE else hourMs + minMs
    }

    private fun invalid(error: DurationValidationError, message: String): DurationInputEvaluation =
        DurationInputEvaluation(
            parsedMs = null,
            clampedMs = null,
            isValid = false,
            error = error,
            errorMessage = message
        )
}
