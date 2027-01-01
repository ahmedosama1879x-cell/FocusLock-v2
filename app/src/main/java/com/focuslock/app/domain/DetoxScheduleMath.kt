package com.focuslock.app.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Immutable recurring weekly Digital Detox schedule rule (same-day or overnight). */
data class DetoxScheduleRule(
    val id: String,
    val label: String,
    val daysMask: Int,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val enabled: Boolean = true
) {
    val isOvernight: Boolean get() = startMinuteOfDay > endMinuteOfDay
}

/** Active recurring Digital Detox window(s) at an evaluation instant; overlapping rules take max end time. */
data class ActiveDetoxWindow(
    val activeRules: List<DetoxScheduleRule>,
    val windowStartMs: Long,
    val windowEndMs: Long
)

/**
 * Pure-JVM recurring weekly Digital Detox schedule evaluator and codec (zero `android.*` deps).
 * Weekday bitmask matches [ScheduleMath.dayBit]: Mon=bit0 .. Sun=bit6 (`ALL_DAYS_MASK = 0b111_1111`).
 */
object DetoxScheduleMath {

    const val ALL_DAYS_MASK: Int = 0b111_1111
    const val MIN_MINUTE_OF_DAY: Int = 0
    const val MAX_MINUTE_OF_DAY: Int = 1439
    const val MAX_RULES: Int = 24
    const val MAX_LABEL_LENGTH: Int = 40

    private const val CODEC_PREFIX = "ds1"
    private const val FIELD_SEP = "|"
    private const val LOOKAHEAD_DAYS = 8L

    val UI_DAYS_ORDER: List<DayOfWeek> = listOf(
        DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY
    )

    val SUN_TO_THU_MASK: Int = dayBit(DayOfWeek.SUNDAY) or dayBit(DayOfWeek.MONDAY) or
        dayBit(DayOfWeek.TUESDAY) or dayBit(DayOfWeek.WEDNESDAY) or dayBit(DayOfWeek.THURSDAY)

    val MON_WED_MASK: Int = dayBit(DayOfWeek.MONDAY) or dayBit(DayOfWeek.WEDNESDAY)

    fun dayBit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun matchesDay(daysMask: Int, day: DayOfWeek): Boolean = (daysMask and dayBit(day)) != 0

    fun toggleDayBit(daysMask: Int, day: DayOfWeek): Int = (daysMask xor dayBit(day)) and ALL_DAYS_MASK

    fun dayShortLabel(day: DayOfWeek): String = when (day) {
        DayOfWeek.SUNDAY -> "Su"
        DayOfWeek.MONDAY -> "Mo"
        DayOfWeek.TUESDAY -> "Tu"
        DayOfWeek.WEDNESDAY -> "We"
        DayOfWeek.THURSDAY -> "Th"
        DayOfWeek.FRIDAY -> "Fr"
        DayOfWeek.SATURDAY -> "Sa"
    }

    fun isValidRule(rule: DetoxScheduleRule): Boolean =
        sanitizeId(rule.id).isNotEmpty() &&
            rule.startMinuteOfDay in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY &&
            rule.endMinuteOfDay in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY &&
            rule.startMinuteOfDay != rule.endMinuteOfDay &&
            (rule.daysMask and ALL_DAYS_MASK) != 0

    fun isValidEnabledRule(rule: DetoxScheduleRule): Boolean = rule.enabled && isValidRule(rule)

    fun normalizeRule(rule: DetoxScheduleRule): DetoxScheduleRule = rule.copy(
        id = sanitizeId(rule.id).ifEmpty { "detox_${rule.startMinuteOfDay}_${rule.endMinuteOfDay}" },
        label = sanitizeLabel(rule.label).ifEmpty { "Detox Schedule" },
        daysMask = rule.daysMask and ALL_DAYS_MASK
    )

    /** Evaluates active enabled rule(s) at [nowMs]; overlapping rules take earliest start and max [ActiveDetoxWindow.windowEndMs]. */
    fun isAnyScheduleActive(
        rules: List<DetoxScheduleRule>,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ActiveDetoxWindow? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val matched = ArrayList<DetoxScheduleRule>()
        var minStartMs = Long.MAX_VALUE
        var maxEndMs = Long.MIN_VALUE
        for (rule in rules) {
            if (!isValidEnabledRule(rule)) continue
            val bounds = activeBoundsForRule(rule, today, nowMs, zoneId) ?: continue
            matched.add(rule)
            if (bounds.first < minStartMs) minStartMs = bounds.first
            if (bounds.second > maxEndMs) maxEndMs = bounds.second
        }
        return if (matched.isEmpty()) null else ActiveDetoxWindow(matched, minStartMs, maxEndMs)
    }

    fun activeEndMsForRule(rule: DetoxScheduleRule, nowMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long? {
        if (!isValidEnabledRule(rule)) return null
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        return activeBoundsForRule(rule, today, nowMs, zoneId)?.second
    }

    /** Exact next start or end boundary epoch ms strictly after [nowMs] across the next 8 days (DST-safe). */
    fun nextBoundaryMs(
        rules: List<DetoxScheduleRule>,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long? {
        val validRules = rules.filter(::isValidEnabledRule)
        if (validRules.isEmpty()) return null
        val baseDate = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        var earliest: Long? = null
        for (dayOffset in -1L..LOOKAHEAD_DAYS) {
            val startDate = baseDate.plusDays(dayOffset)
            for (rule in validRules) {
                if (!matchesDay(rule.daysMask, startDate.dayOfWeek)) continue
                val startMs = resolveBoundaryMs(startDate, rule.startMinuteOfDay, zoneId)
                val endDate = if (rule.isOvernight) startDate.plusDays(1) else startDate
                val endMs = resolveBoundaryMs(endDate, rule.endMinuteOfDay, zoneId)
                if (endMs <= startMs) continue
                if (startMs > nowMs && (earliest == null || startMs < earliest)) earliest = startMs
                if (endMs > nowMs && (earliest == null || endMs < earliest)) earliest = endMs
            }
        }
        return earliest
    }

    fun nextStartForRule(rule: DetoxScheduleRule, nowMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): ZonedDateTime? {
        if (!isValidEnabledRule(rule)) return null
        val baseDate = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        for (dayOffset in 0L..LOOKAHEAD_DAYS) {
            val startDate = baseDate.plusDays(dayOffset)
            if (!matchesDay(rule.daysMask, startDate.dayOfWeek)) continue
            val startZdt = resolveBoundaryZdt(startDate, rule.startMinuteOfDay, zoneId)
            if (startZdt.toInstant().toEpochMilli() > nowMs) return startZdt
        }
        return null
    }

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val clamped = minuteOfDay.coerceIn(MIN_MINUTE_OF_DAY, MAX_MINUTE_OF_DAY)
        return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
    }

    fun formatTimeRange(rule: DetoxScheduleRule): String =
        formatMinuteOfDay(rule.startMinuteOfDay) + "–" + formatMinuteOfDay(rule.endMinuteOfDay) +
            if (rule.isOvernight) " (+1d)" else ""

    fun formatEpochHhMm(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val zdt = Instant.ofEpochMilli(epochMs).atZone(zoneId)
        return String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute)
    }

    fun formatNextStartBadge(zdt: ZonedDateTime): String =
        "Next: ${dayShortLabel(zdt.dayOfWeek)} ${String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute)}"

    /** Deterministic line codec (`ds1|id|enabled|daysMask|startMin|endMin|escapedLabel`). */
    fun encode(rules: List<DetoxScheduleRule>): String {
        val seenIds = LinkedHashSet<String>()
        val lines = ArrayList<String>(rules.size)
        for (raw in rules) {
            if (!isValidRule(raw)) continue
            val rule = normalizeRule(raw)
            if (!seenIds.add(rule.id)) continue
            if (lines.size >= MAX_RULES) break
            lines.add(
                "$CODEC_PREFIX$FIELD_SEP${rule.id}$FIELD_SEP${if (rule.enabled) "1" else "0"}" +
                    "$FIELD_SEP${rule.daysMask}$FIELD_SEP${rule.startMinuteOfDay}" +
                    "$FIELD_SEP${rule.endMinuteOfDay}$FIELD_SEP${escapeLabel(rule.label)}"
            )
        }
        return lines.joinToString("\n")
    }

    /** Corrupt-line tolerant decoder; silently skips malformed, out-of-range, or duplicate-ID lines. */
    fun decode(raw: String?): List<DetoxScheduleRule> {
        if (raw.isNullOrBlank()) return emptyList()
        val seenIds = LinkedHashSet<String>()
        val out = ArrayList<DetoxScheduleRule>()
        for (line in raw.lineSequence()) {
            val parsed = parseLine(line.trim()) ?: continue
            if (!seenIds.add(parsed.id)) continue
            out.add(parsed)
            if (out.size >= MAX_RULES) break
        }
        return out
    }

    private fun parseLine(line: String): DetoxScheduleRule? {
        if (line.isEmpty()) return null
        val parts = line.split(FIELD_SEP)
        if (parts.size != 7 || parts[0] != CODEC_PREFIX) return null
        val enabled = when (parts[2]) { "1" -> true; "0" -> false; else -> return null }
        val daysMask = parts[3].toIntOrNull() ?: return null
        val startMin = parts[4].toIntOrNull() ?: return null
        val endMin = parts[5].toIntOrNull() ?: return null
        val label = sanitizeLabel(unescapeLabel(parts[6])).ifEmpty { "Detox Schedule" }
        return DetoxScheduleRule(sanitizeId(parts[1]), label, daysMask and ALL_DAYS_MASK, startMin, endMin, enabled)
            .takeIf(::isValidRule)
    }

    private fun activeBoundsForRule(
        rule: DetoxScheduleRule,
        today: LocalDate,
        nowMs: Long,
        zoneId: ZoneId
    ): Pair<Long, Long>? {
        if (!rule.isOvernight) {
            if (!matchesDay(rule.daysMask, today.dayOfWeek)) return null
            val startMs = resolveBoundaryMs(today, rule.startMinuteOfDay, zoneId)
            val endMs = resolveBoundaryMs(today, rule.endMinuteOfDay, zoneId)
            return if (endMs > startMs && nowMs in startMs until endMs) startMs to endMs else null
        }
        if (matchesDay(rule.daysMask, today.dayOfWeek)) {
            val startMs = resolveBoundaryMs(today, rule.startMinuteOfDay, zoneId)
            val endMs = resolveBoundaryMs(today.plusDays(1), rule.endMinuteOfDay, zoneId)
            if (endMs > startMs && nowMs in startMs until endMs) return startMs to endMs
        }
        val yesterday = today.minusDays(1)
        if (matchesDay(rule.daysMask, yesterday.dayOfWeek)) {
            val startMs = resolveBoundaryMs(yesterday, rule.startMinuteOfDay, zoneId)
            val endMs = resolveBoundaryMs(today, rule.endMinuteOfDay, zoneId)
            if (endMs > startMs && nowMs in startMs until endMs) return startMs to endMs
        }
        return null
    }

    private fun resolveBoundaryZdt(date: LocalDate, minuteOfDay: Int, zoneId: ZoneId): ZonedDateTime =
        ZonedDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60), zoneId)

    private fun resolveBoundaryMs(date: LocalDate, minuteOfDay: Int, zoneId: ZoneId): Long =
        resolveBoundaryZdt(date, minuteOfDay, zoneId).toInstant().toEpochMilli()

    private fun sanitizeId(raw: String): String =
        raw.trim().filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }.take(48)

    private fun sanitizeLabel(raw: String): String =
        raw.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_LABEL_LENGTH)

    private fun escapeLabel(label: String): String =
        label.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A").replace("\r", "%0D")

    private fun unescapeLabel(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val decoded = when (raw.substring(i, i + 3).uppercase(Locale.US)) {
                    "%25" -> '%'; "%7C" -> '|'; "%0A", "%0D" -> ' '; else -> null
                }
                if (decoded != null) { sb.append(decoded); i += 3; continue }
            }
            sb.append(raw[i++])
        }
        return sb.toString()
    }
}
