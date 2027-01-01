package com.focuslock.app.domain

import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleCodecTest {

    @Test
    fun roundTripEmptyList() {
        val encoded = ScheduleCodec.encode(emptyList())
        assertEquals("", encoded)
        assertTrue(ScheduleCodec.decode(encoded).isEmpty())
    }

    @Test
    fun decodeNullAndBlankReturnsEmpty() {
        assertTrue(ScheduleCodec.decode(null).isEmpty())
        assertTrue(ScheduleCodec.decode("").isEmpty())
        assertTrue(ScheduleCodec.decode("   \n\t\r\n  ").isEmpty())
    }

    @Test
    fun roundTripSingleAndMultipleRulesPreservesOrderAndFields() {
        val rules = listOf(
            ScheduleRule(
                id = "workday",
                enabled = true,
                startMinuteOfDay = 9 * 60,
                endMinuteOfDay = 17 * 60,
                daysOfWeekMask = ScheduleMath.dayBit(DayOfWeek.MONDAY) or
                    ScheduleMath.dayBit(DayOfWeek.TUESDAY) or
                    ScheduleMath.dayBit(DayOfWeek.WEDNESDAY) or
                    ScheduleMath.dayBit(DayOfWeek.THURSDAY) or
                    ScheduleMath.dayBit(DayOfWeek.FRIDAY)
            ),
            ScheduleRule(
                id = "sleep",
                enabled = false,
                startMinuteOfDay = 23 * 60,
                endMinuteOfDay = 7 * 60,
                daysOfWeekMask = ScheduleMath.ALL_DAYS_MASK
            ),
            ScheduleRule(
                id = "boundary",
                enabled = true,
                startMinuteOfDay = 0,
                endMinuteOfDay = 1439,
                daysOfWeekMask = 0
            )
        )

        val encoded = ScheduleCodec.encode(rules)
        val decoded = ScheduleCodec.decode(encoded)
        assertEquals(rules, decoded)
    }

    @Test
    fun encodeIsDeterministicAndCompact() {
        val rule = ScheduleRule(
            id = "focus",
            enabled = true,
            startMinuteOfDay = 540,
            endMinuteOfDay = 1020,
            daysOfWeekMask = 127
        )
        assertEquals("focus|1|540|1020|127", ScheduleCodec.encode(listOf(rule)))
    }

    @Test
    fun roundTripEscapesSpecialCharactersInId() {
        val rules = listOf(
            ScheduleRule(
                id = "rule|with%special\nchars\r",
                enabled = true,
                startMinuteOfDay = 60,
                endMinuteOfDay = 120,
                daysOfWeekMask = ScheduleMath.ALL_DAYS_MASK
            )
        )
        val encoded = ScheduleCodec.encode(rules)
        assertEquals(1, encoded.lines().size)
        assertEquals(rules, ScheduleCodec.decode(encoded))
    }

    @Test
    fun decodeAcceptsBooleanLiteralsAndCrlfLineEndings() {
        val raw = "r1|true|60|120|127\r\nr2|false|1380|420|1\r\n"
        val decoded = ScheduleCodec.decode(raw)
        assertEquals(
            listOf(
                ScheduleRule("r1", true, 60, 120, 127),
                ScheduleRule("r2", false, 1380, 420, 1)
            ),
            decoded
        )
    }

    @Test
    fun decodeSkipsMalformedLinesAndPreservesValidOnes() {
        val raw = listOf(
            "valid1|1|480|960|31",
            "too|few|fields",
            "too|1|2|3|4|5",
            "|1|480|960|31",
            "badBool|maybe|480|960|31",
            "badStart|1|abc|960|31",
            "badEnd|1|480|xyz|31",
            "badMask|1|480|960|nope",
            "valid2|0|1320|360|127"
        ).joinToString("\n")

        val decoded = ScheduleCodec.decode(raw)
        assertEquals(
            listOf(
                ScheduleRule("valid1", true, 480, 960, 31),
                ScheduleRule("valid2", false, 1320, 360, 127)
            ),
            decoded
        )
    }

    @Test
    fun decodeRejectsOutOfRangeMinutesAndMasks() {
        val raw = listOf(
            "negStart|1|-1|100|127",
            "highStart|1|1440|100|127",
            "negEnd|1|100|-5|127",
            "highEnd|1|100|1440|127",
            "negMask|1|100|200|-1",
            "highMask|1|100|200|128",
            "ok|1|0|1439|127"
        ).joinToString("\n")

        val decoded = ScheduleCodec.decode(raw)
        assertEquals(
            listOf(ScheduleRule("ok", true, 0, 1439, 127)),
            decoded
        )
    }

    @Test
    fun encodeSkipsBlankIdsAndClampsMaskBits() {
        val rules = listOf(
            ScheduleRule("   ", true, 60, 120, 127),
            ScheduleRule("keep", true, 60, 120, 0xFF)
        )
        val encoded = ScheduleCodec.encode(rules)
        assertEquals("keep|1|60|120|127", encoded)
        assertEquals(
            listOf(ScheduleRule("keep", true, 60, 120, 127)),
            ScheduleCodec.decode(encoded)
        )
    }
}
