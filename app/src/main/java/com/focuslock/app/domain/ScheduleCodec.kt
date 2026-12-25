package com.focuslock.app.domain

/**
 * Pure JVM deterministic serializer/deserializer for [ScheduleRule] lists.
 *
 * Wire format: newline-delimited records of `id|enabled|startMin|endMin|daysMask`,
 * where `enabled` is `1` or `0`, `startMin`/`endMin` are in `0..1439`, and
 * `daysMask` is a 7-bit bitmask in `0..ScheduleMath.ALL_DAYS_MASK`.
 */
object ScheduleCodec {

    private const val FIELD_SEPARATOR = "|"
    private const val RECORD_SEPARATOR = "\n"
    private const val MIN_MINUTE_OF_DAY = 0
    private const val MAX_MINUTE_OF_DAY = 1439

    fun encode(rules: List<ScheduleRule>): String {
        if (rules.isEmpty()) return ""
        return rules
            .asSequence()
            .filter { it.id.isNotBlank() }
            .joinToString(separator = RECORD_SEPARATOR) { rule ->
                val safeId = escapeId(rule.id)
                val enabledFlag = if (rule.enabled) "1" else "0"
                val clampedMask = rule.daysOfWeekMask and ScheduleMath.ALL_DAYS_MASK
                "$safeId$FIELD_SEPARATOR$enabledFlag$FIELD_SEPARATOR${rule.startMinuteOfDay}$FIELD_SEPARATOR${rule.endMinuteOfDay}$FIELD_SEPARATOR$clampedMask"
            }
    }

    fun decode(raw: String?): List<ScheduleRule> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<ScheduleRule>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            parseLine(trimmed)?.let(result::add)
        }
        return result
    }

    private fun parseLine(line: String): ScheduleRule? {
        val parts = line.split(FIELD_SEPARATOR)
        if (parts.size != 5) return null

        val id = unescapeId(parts[0])
        if (id.isBlank()) return null

        val enabled = when (parts[1].trim().lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> return null
        }

        val startMin = parts[2].trim().toIntOrNull() ?: return null
        val endMin = parts[3].trim().toIntOrNull() ?: return null
        val daysMask = parts[4].trim().toIntOrNull() ?: return null

        if (startMin !in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY) return null
        if (endMin !in MIN_MINUTE_OF_DAY..MAX_MINUTE_OF_DAY) return null
        if (daysMask !in 0..ScheduleMath.ALL_DAYS_MASK) return null

        return ScheduleRule(
            id = id,
            enabled = enabled,
            startMinuteOfDay = startMin,
            endMinuteOfDay = endMin,
            daysOfWeekMask = daysMask
        )
    }

    private fun escapeId(id: String): String =
        id.replace("%", "%25")
            .replace("|", "%7C")
            .replace("\n", "%0A")
            .replace("\r", "%0D")

    private fun unescapeId(raw: String): String =
        raw.replace("%0D", "\r")
            .replace("%0A", "\n")
            .replace("%7C", "|")
            .replace("%25", "%")
}
