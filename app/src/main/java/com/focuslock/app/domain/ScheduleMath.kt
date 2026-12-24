package com.focuslock.app.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class ScheduleRule(
    val id: String,
    val enabled: Boolean,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val daysOfWeekMask: Int
)

data class ScheduleTransition(
    val instant: ZonedDateTime,
    val targetActive: Boolean
)

/** Pure JVM schedule math (no android.* dependencies). */
object ScheduleMath {

    const val ALL_DAYS_MASK: Int = 0b111_1111
    private const val MIN_MINUTE_OF_DAY: Int = 0
    private const val MAX_MINUTE_OF_DAY: Int = 1439

    fun dayBit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun isRuleActiveAt(rule: ScheduleRule, now: ZonedDateTime): Boolean {
        if (!isValidEnabledRule(rule)) return false

        val zone = now.zone
        val today = now.toLocalDate()

        if (rule.startMinuteOfDay < rule.endMinuteOfDay) {
            if (!matchesDay(rule.daysOfWeekMask, today.dayOfWeek)) return false
            val start = resolveBoundary(today, rule.startMinuteOfDay, zone)
            val end = resolveBoundary(today, rule.endMinuteOfDay, zone)
            return !now.isBefore(start) && now.isBefore(end)
        }

        // Overnight window (startMinuteOfDay > endMinuteOfDay)
        if (matchesDay(rule.daysOfWeekMask, today.dayOfWeek)) {
            val startToday = resolveBoundary(today, rule.startMinuteOfDay, zone)
            val endTomorrow = resolveBoundary(today.plusDays(1), rule.endMinuteOfDay, zone)
            if (!now.isBefore(startToday) && now.isBefore(endTomorrow)) return true
        }

        val yesterday = today.minusDays(1)
        if (matchesDay(rule.daysOfWeekMask, yesterday.dayOfWeek)) {
            val startYesterday = resolveBoundary(yesterday, rule.startMinuteOfDay, zone)
            val endToday = resolveBoundary(today, rule.endMinuteOfDay, zone)
            if (!now.isBefore(startYesterday) && now.isBefore(endToday)) return true
        }

        return false
    }

    fun isAnyRuleActiveAt(rules: List<ScheduleRule>, now: ZonedDateTime): Boolean =
        rules.any { isRuleActiveAt(it, now) }

    fun nextTransitionAfter(rules: List<ScheduleRule>, now: ZonedDateTime): ScheduleTransition? {
        val validRules = rules.filter(::isValidEnabledRule)
        if (validRules.isEmpty()) return null

        val currentActive = isAnyRuleActiveAt(validRules, now)
        val zone = now.zone
        val baseDate = now.toLocalDate()

        val candidates = ArrayList<ZonedDateTime>()
        for (dayOffset in -1L..8L) {
            val date = baseDate.plusDays(dayOffset)
            for (rule in validRules) {
                if (!matchesDay(rule.daysOfWeekMask, date.dayOfWeek)) continue
                val start = resolveBoundary(date, rule.startMinuteOfDay, zone)
                val endDate = if (rule.startMinuteOfDay < rule.endMinuteOfDay) date else date.plusDays(1)
                val end = resolveBoundary(endDate, rule.endMinuteOfDay, zone)
                if (start.isAfter(now)) candidates.add(start)
                if (end.isAfter(now)) candidates.add(end)
            }
        }

        val sortedUnique = candidates
            .sortedBy { it.toInstant() }
            .distinctBy { it.toInstant() }

        for (candidate in sortedUnique) {
            val activeAtCandidate = isAnyRuleActiveAt(validRules, candidate)
            if (activeAtCandidate != currentActive) {
                return ScheduleTransition(instant = candidate, targetActive = activeAtCandidate)
            }
        }

        return null
    }

    private fun isValidEnabledRule(rule: ScheduleRule): Boolean =
        rule.enabled &&
            rule.startMinuteOfDay in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY &&
            rule.endMinuteOfDay in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY &&
            rule.startMinuteOfDay != rule.endMinuteOfDay &&
            (rule.daysOfWeekMask and ALL_DAYS_MASK) != 0

    private fun matchesDay(mask: Int, day: DayOfWeek): Boolean =
        (mask and dayBit(day)) != 0

    private fun resolveBoundary(date: LocalDate, minuteOfDay: Int, zone: ZoneId): ZonedDateTime =
        ZonedDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60), zone)
}
