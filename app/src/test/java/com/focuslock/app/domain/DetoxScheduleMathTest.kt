package com.focuslock.app.domain

import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetoxScheduleMathTest {

    private val utc: ZoneId = ZoneId.of("UTC")

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: ZoneId = utc): Long =
        ZonedDateTime.of(LocalDate.of(year, month, day), LocalTime.of(hour, minute), zone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun sameDayWindowEvaluatesHalfOpenBoundariesAndWeekdayMask() {
        val studyRule = DetoxScheduleRule(
            id = "study",
            label = "Deep Study",
            daysMask = DetoxScheduleMath.MON_WED_MASK,
            startMinuteOfDay = 14 * 60,
            endMinuteOfDay = 17 * 60,
            enabled = true
        )
        // 2027-01-04 is Monday, 2027-01-05 is Tuesday, 2027-01-06 is Wednesday.
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(studyRule), epochMs(2027, 1, 4, 13, 59), utc))

        val atStart = DetoxScheduleMath.isAnyScheduleActive(listOf(studyRule), epochMs(2027, 1, 4, 14, 0), utc)
        assertNotNull(atStart)
        assertEquals(1, atStart!!.activeRules.size)
        assertEquals(epochMs(2027, 1, 4, 17, 0), atStart.windowEndMs)

        val midWindow = DetoxScheduleMath.isAnyScheduleActive(listOf(studyRule), epochMs(2027, 1, 6, 15, 30), utc)
        assertNotNull(midWindow)
        assertEquals(epochMs(2027, 1, 6, 17, 0), midWindow!!.windowEndMs)

        // End boundary is exclusive; Tuesday is not in MON_WED_MASK.
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(studyRule), epochMs(2027, 1, 4, 17, 0), utc))
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(studyRule), epochMs(2027, 1, 5, 15, 0), utc))
    }

    @Test
    fun midnightCrossingWindowEvaluatesEveningAndNextMorningWithStartWeekdayAttribution() {
        val bedtimeRule = DetoxScheduleRule(
            id = "bedtime",
            label = "Bedtime Detox",
            daysMask = DetoxScheduleMath.SUN_TO_THU_MASK,
            startMinuteOfDay = 22 * 60 + 30,
            endMinuteOfDay = 6 * 60 + 30,
            enabled = true
        )
        // 2027-01-03 is Sunday; 2027-01-04 is Monday; 2027-01-08 is Friday; 2027-01-09 is Saturday.
        val sun2300 = DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 3, 23, 0), utc)
        assertNotNull("Sunday 23:00 must be inside Sunday Bedtime window", sun2300)
        assertEquals(epochMs(2027, 1, 4, 6, 30), sun2300!!.windowEndMs)

        val mon0300 = DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 4, 3, 0), utc)
        assertNotNull("Monday 03:00 must still be inside Sunday Bedtime window", mon0300)
        assertEquals(epochMs(2027, 1, 4, 6, 30), mon0300!!.windowEndMs)

        assertNull("Monday 06:30 is exclusive end boundary", DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 4, 6, 30), utc))

        // Thursday night (2027-01-07) carries into Friday morning 03:00 (2027-01-08).
        val fri0300 = DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 8, 3, 0), utc)
        assertNotNull("Friday 03:00 belongs to Thursday night start", fri0300)
        assertEquals(epochMs(2027, 1, 8, 6, 30), fri0300!!.windowEndMs)

        // Friday night is NOT in SUN_TO_THU_MASK, so Fri 23:00 and Sat 03:00 must be inactive.
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 8, 23, 0), utc))
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(bedtimeRule), epochMs(2027, 1, 9, 3, 0), utc))
    }

    @Test
    fun overlappingSchedulesTakeMaximumWindowEndTime() {
        val early = DetoxScheduleRule("early", "Wind Down", DetoxScheduleMath.ALL_DAYS_MASK, 21 * 60, 1 * 60, true)
        val late = DetoxScheduleRule("late", "Bedtime", DetoxScheduleMath.ALL_DAYS_MASK, 22 * 60 + 30, 6 * 60 + 30, true)

        val active = DetoxScheduleMath.isAnyScheduleActive(listOf(early, late), epochMs(2027, 1, 4, 23, 15), utc)
        assertNotNull(active)
        assertEquals(2, active!!.activeRules.size)
        assertEquals(epochMs(2027, 1, 4, 21, 0), active.windowStartMs)
        assertEquals(epochMs(2027, 1, 5, 6, 30), active.windowEndMs)
    }

    @Test
    fun nextBoundaryMsTransitionsAcrossOvernightAndWeekBoundaries() {
        val mondayOnly = DetoxScheduleRule(
            id = "mon_overnight",
            label = "Monday Night",
            daysMask = DetoxScheduleMath.dayBit(DayOfWeek.MONDAY),
            startMinuteOfDay = 22 * 60 + 30,
            endMinuteOfDay = 6 * 60 + 30,
            enabled = true
        )
        // Sunday 2027-01-03 20:00 -> next boundary is Monday 2027-01-04 22:30.
        assertEquals(
            epochMs(2027, 1, 4, 22, 30),
            DetoxScheduleMath.nextBoundaryMs(listOf(mondayOnly), epochMs(2027, 1, 3, 20, 0), utc)
        )
        // Monday 2027-01-04 23:00 (inside window) -> next boundary is Tuesday 2027-01-05 06:30.
        assertEquals(
            epochMs(2027, 1, 5, 6, 30),
            DetoxScheduleMath.nextBoundaryMs(listOf(mondayOnly), epochMs(2027, 1, 4, 23, 0), utc)
        )
        // Tuesday 2027-01-05 06:30 (just ended) -> wraps across full week to Monday 2027-01-11 22:30.
        assertEquals(
            epochMs(2027, 1, 11, 22, 30),
            DetoxScheduleMath.nextBoundaryMs(listOf(mondayOnly), epochMs(2027, 1, 5, 6, 30), utc)
        )
    }

    @Test
    fun nextBoundaryMsHandlesDstSpringForwardSafely() {
        val nyZone = ZoneId.of("America/New_York")
        val overnight = DetoxScheduleRule(
            id = "dst_bedtime",
            label = "DST Bedtime",
            daysMask = DetoxScheduleMath.dayBit(DayOfWeek.SATURDAY),
            startMinuteOfDay = 22 * 60 + 30,
            endMinuteOfDay = 6 * 60 + 30,
            enabled = true
        )
        // 2027-03-13 is Saturday; US DST springs forward on Sunday 2027-03-14 at 02:00.
        val sat2300 = epochMs(2027, 3, 13, 23, 0, nyZone)
        val expectedEnd = epochMs(2027, 3, 14, 6, 30, nyZone)
        val active = DetoxScheduleMath.isAnyScheduleActive(listOf(overnight), sat2300, nyZone)
        assertNotNull(active)
        assertEquals(expectedEnd, active!!.windowEndMs)
        assertEquals(expectedEnd, DetoxScheduleMath.nextBoundaryMs(listOf(overnight), sat2300, nyZone))
    }

    @Test
    fun disabledRulesAreIgnoredByEvaluatorAndNextBoundary() {
        val disabled = DetoxScheduleRule(
            id = "off",
            label = "Paused Bedtime",
            daysMask = DetoxScheduleMath.ALL_DAYS_MASK,
            startMinuteOfDay = 22 * 60,
            endMinuteOfDay = 6 * 60,
            enabled = false
        )
        assertNull(DetoxScheduleMath.isAnyScheduleActive(listOf(disabled), epochMs(2027, 1, 4, 23, 0), utc))
        assertNull(DetoxScheduleMath.nextBoundaryMs(listOf(disabled), epochMs(2027, 1, 4, 20, 0), utc))
    }

    @Test
    fun codecRoundTripAndCorruptLineResilience() {
        val rules = listOf(
            DetoxScheduleRule("bed_1", "Bedtime | 100% Deep", DetoxScheduleMath.SUN_TO_THU_MASK, 22 * 60 + 30, 6 * 60 + 30, true),
            DetoxScheduleRule("study_2", "Deep Study", DetoxScheduleMath.MON_WED_MASK, 14 * 60, 17 * 60, false)
        )
        val encoded = DetoxScheduleMath.encode(rules)
        val decoded = DetoxScheduleMath.decode(encoded)
        assertEquals(rules, decoded)

        val corrupted = buildString {
            appendLine("garbage-header-line")
            appendLine("ds1|bad_fields|1")
            appendLine("ds1|zero_days|1|0|600|700|No Days")
            appendLine("ds1|same_time|1|127|600|600|Zero Length")
            appendLine("ds1|bad_min|1|127|1500|700|Out of Range")
            appendLine(encoded)
            appendLine("ds1|bed_1|0|127|100|200|Duplicate ID Should Be Ignored")
        }
        val recovered = DetoxScheduleMath.decode(corrupted)
        assertEquals(rules, recovered)
    }

    @Test
    fun detoxSchedulesLockKeyIsRegisteredAndMappedInWatchdogPreferences() {
        val prefsFile = listOf(
            File("app/src/main/java/com/focuslock/app/WatchdogPreferences.kt"),
            File("src/main/java/com/focuslock/app/WatchdogPreferences.kt")
        ).firstOrNull { it.isFile }
        assertNotNull("WatchdogPreferences.kt must exist", prefsFile)
        val prefsSrc = prefsFile!!.readText(Charsets.UTF_8)
        assertTrue(
            "DE_KEY_DETOX_SCHEDULES_LOCK_ARMED constant must exist",
            prefsSrc.contains("DE_KEY_DETOX_SCHEDULES_LOCK_ARMED = \"detox_schedules_lock_armed\"")
        )
        val fnIdx = prefsSrc.indexOf("private fun shieldCardLockPrefKey(")
        assertTrue("shieldCardLockPrefKey must exist", fnIdx >= 0)
        val fnSlice = prefsSrc.substring(fnIdx, minOf(prefsSrc.length, fnIdx + 1_400))
        assertTrue(
            "shieldCardLockPrefKey must map LOCK_KEY_DETOX_SCHEDULES",
            fnSlice.contains("CooldownManager.LOCK_KEY_DETOX_SCHEDULES -> DE_KEY_DETOX_SCHEDULES_LOCK_ARMED")
        )

        val cmFile = listOf(
            File("app/src/main/java/com/focuslock/app/CooldownManager.kt"),
            File("src/main/java/com/focuslock/app/CooldownManager.kt")
        ).firstOrNull { it.isFile }
        assertNotNull("CooldownManager.kt must exist", cmFile)
        val cmSrc = cmFile!!.readText(Charsets.UTF_8)
        assertTrue(
            "LOCK_KEY_DETOX_SCHEDULES constant must exist",
            cmSrc.contains("const val LOCK_KEY_DETOX_SCHEDULES = \"detox_schedules_lock\"")
        )
        val setIdx = cmSrc.indexOf("val SHIELD_CARD_LOCK_KEYS: Set<String>")
        assertTrue("SHIELD_CARD_LOCK_KEYS must exist", setIdx >= 0)
        val setSlice = cmSrc.substring(setIdx, minOf(cmSrc.length, setIdx + 700))
        assertTrue(
            "LOCK_KEY_DETOX_SCHEDULES must be registered in SHIELD_CARD_LOCK_KEYS",
            setSlice.contains("LOCK_KEY_DETOX_SCHEDULES")
        )
    }
}
