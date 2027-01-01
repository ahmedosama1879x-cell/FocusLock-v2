package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDigestMathTest {

    private val dayStartUtcMs = 1_700_006_400_000L // exact UTC midnight (divisible by 86_400_000L)

    private fun utcAt(hour: Int, minute: Int, second: Int = 0): Long =
        dayStartUtcMs + (hour * 3600L + minute * 60L + second) * 1_000L

    private fun hm(hour: Int, minute: Int = 0): Int = hour * 60 + minute

    private val standardConfig = DigestConfig(
        enabled = true,
        releaseSlotsMinutesOfDay = listOf(hm(12, 0), hm(18, 0), hm(9, 0)), // intentionally unsorted
        maxSnoozeCapMinutes = 240,
        bypassPackages = setOf("com.whatsapp", "com.samsung.android.messaging")
    )

    private fun event(
        pkg: String = "com.instagram.android",
        category: NotificationCategory = NotificationCategory.SOCIAL,
        isOngoing: Boolean = false,
        isGroupSummary: Boolean = false,
        postedAtMillis: Long = utcAt(10, 0),
        title: String = "New notification"
    ) = NotificationEvent(
        packageName = pkg,
        channelCategory = category,
        isOngoing = isOngoing,
        isGroupSummary = isGroupSummary,
        postedAtMillis = postedAtMillis,
        title = title
    )

    @Test
    fun alwaysBypassesOngoingGroupSummaryCriticalCategoriesFocusLockAndBypassPackages() {
        val bypassEvents = listOf(
            event(isOngoing = true),
            event(isGroupSummary = true),
            event(category = NotificationCategory.CALL),
            event(category = NotificationCategory.ALARM),
            event(category = NotificationCategory.EMERGENCY),
            event(category = NotificationCategory.NAVIGATION),
            event(pkg = "com.focuslock.app"),
            event(pkg = "com.whatsapp"),
            event(pkg = "  com.samsung.android.messaging  ")
        )

        for (ev in bypassEvents) {
            val decision = NotificationDigestMath.evaluate(ev, standardConfig)
            assertEquals(
                "Expected ALLOW_IMMEDIATELY for $ev",
                NotificationDigestMath.Action.ALLOW_IMMEDIATELY,
                decision.action
            )
            assertEquals(0L, decision.snoozeDurationMillis)
            assertNull(decision.nextReleaseSlotMinuteOfDay)
        }
    }

    @Test
    fun allowsImmediatelyWhenDigestDisabledOrNoValidReleaseSlotsExist() {
        val disabled = NotificationDigestMath.evaluate(
            event(),
            standardConfig.copy(enabled = false)
        )
        assertEquals(NotificationDigestMath.Action.ALLOW_IMMEDIATELY, disabled.action)
        assertEquals(0L, disabled.snoozeDurationMillis)

        val noSlots = NotificationDigestMath.evaluate(
            event(),
            standardConfig.copy(releaseSlotsMinutesOfDay = emptyList())
        )
        assertEquals(NotificationDigestMath.Action.ALLOW_IMMEDIATELY, noSlots.action)
        assertEquals(0L, noSlots.snoozeDurationMillis)

        val invalidSlotsOnly = NotificationDigestMath.evaluate(
            event(),
            standardConfig.copy(releaseSlotsMinutesOfDay = listOf(-10, 1440, 2000))
        )
        assertEquals(NotificationDigestMath.Action.ALLOW_IMMEDIATELY, invalidSlotsOnly.action)
        assertEquals(0L, invalidSlotsOnly.snoozeDurationMillis)
    }

    @Test
    fun computesExactSnoozeToNextReleaseSlotWithinDay() {
        // Posted at 10:00 -> next sorted slot is 12:00 (2 hours = 7_200_000 ms)
        val decision = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(10, 0)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, decision.action)
        assertEquals(2L * 60L * 60L * 1_000L, decision.snoozeDurationMillis)
        assertEquals(hm(12, 0), decision.nextReleaseSlotMinuteOfDay)

        // Posted at 15:30 -> next slot is 18:00 (2h 30m = 9_000_000 ms)
        val afternoon = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(15, 30)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, afternoon.action)
        assertEquals(150L * 60L * 1_000L, afternoon.snoozeDurationMillis)
        assertEquals(hm(18, 0), afternoon.nextReleaseSlotMinuteOfDay)
    }

    @Test
    fun wrapsToTomorrowsFirstSlotWhenPastTodaysLastSlotAndClampsToMaxSnoozeCap() {
        // Posted at 20:00, slots [09:00, 12:00, 18:00] -> next slot is tomorrow 09:00 (13h)
        // Clamped to maxSnoozeCapMinutes = 240 (4h = 14_400_000 ms)
        val lateNight = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(20, 0)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, lateNight.action)
        assertEquals(240L * 60L * 1_000L, lateNight.snoozeDurationMillis)
        assertEquals(hm(9, 0), lateNight.nextReleaseSlotMinuteOfDay)

        // Posted at 23:00 with first slot 01:00 -> 2h (120m < 240m cap, so unclamped exact 2h)
        val midnightWrapUnclamped = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(23, 0)),
            DigestConfig(
                enabled = true,
                releaseSlotsMinutesOfDay = listOf(hm(1, 0), hm(13, 0)),
                maxSnoozeCapMinutes = 240
            )
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, midnightWrapUnclamped.action)
        assertEquals(2L * 60L * 60L * 1_000L, midnightWrapUnclamped.snoozeDurationMillis)
        assertEquals(hm(1, 0), midnightWrapUnclamped.nextReleaseSlotMinuteOfDay)
    }

    @Test
    fun clampsShortSnoozeToMinSnoozeMillis60000L() {
        // Posted at 11:59:30 -> 30s before 12:00 slot -> clamped up to 60_000L
        val decision = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(11, 59, 30)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, decision.action)
        assertEquals(NotificationDigestMath.MIN_SNOOZE_MILLIS, decision.snoozeDurationMillis)
        assertEquals(60_000L, decision.snoozeDurationMillis)
        assertEquals(hm(12, 0), decision.nextReleaseSlotMinuteOfDay)
    }

    @Test
    fun postedAtExactReleaseSlotTargetsSubsequentSlot() {
        // Posted at exact 12:00:00 -> targets 18:00 (6h), clamped to 240 min cap
        val decision = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(12, 0, 0)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, decision.action)
        assertEquals(240L * 60L * 1_000L, decision.snoozeDurationMillis)
        assertEquals(hm(18, 0), decision.nextReleaseSlotMinuteOfDay)

        // Posted at exact 09:00:00 -> targets 12:00 (3h < 4h cap)
        val morningExact = NotificationDigestMath.evaluate(
            event(postedAtMillis = utcAt(9, 0, 0)),
            standardConfig
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, morningExact.action)
        assertEquals(3L * 60L * 60L * 1_000L, morningExact.snoozeDurationMillis)
        assertEquals(hm(12, 0), morningExact.nextReleaseSlotMinuteOfDay)
    }

    @Test
    fun respectsExplicitTimezoneOffsetMinutesDeterministically() {
        // UTC 08:00 with +120 min (Cairo UTC+2) is local 10:00 -> next slot 12:00 (2h)
        val cairoDecision = NotificationDigestMath.evaluate(
            event = event(postedAtMillis = utcAt(8, 0)),
            config = standardConfig,
            zoneOffsetMinutes = 120
        )
        assertEquals(NotificationDigestMath.Action.SNOOZE_UNTIL_SLOT, cairoDecision.action)
        assertEquals(2L * 60L * 60L * 1_000L, cairoDecision.snoozeDurationMillis)
        assertEquals(hm(12, 0), cairoDecision.nextReleaseSlotMinuteOfDay)
    }

    @Test
    fun summarizeHeldNotificationsGroupsSortsByCountDescThenPackageAscAndCapsPreviewTitles() {
        val heldEvents = listOf(
            event(pkg = "com.zeta.app", postedAtMillis = utcAt(10, 1), title = "Zeta 1"),
            event(pkg = "com.zeta.app", postedAtMillis = utcAt(10, 2), title = "Zeta 2"),
            event(pkg = "com.alpha.app", postedAtMillis = utcAt(10, 5), title = "Alpha 2"),
            event(pkg = "com.alpha.app", postedAtMillis = utcAt(10, 3), title = "Alpha 1"),
            event(pkg = "com.mid.app", postedAtMillis = utcAt(10, 1), title = "Mid 1"),
            event(pkg = "com.mid.app", postedAtMillis = utcAt(10, 2), title = "Mid 2"),
            event(pkg = "com.mid.app", postedAtMillis = utcAt(10, 4), title = "Mid 4"),
            event(pkg = "com.mid.app", postedAtMillis = utcAt(10, 3), title = "Mid 3"),
            event(pkg = "com.mid.app", postedAtMillis = utcAt(10, 5), title = "   ") // blank title ignored in previews
        )

        val summaries = NotificationDigestMath.summarizeHeldNotifications(
            events = heldEvents,
            maxPreviewTitlesPerPackage = 3
        )

        assertEquals(3, summaries.size)

        // First: com.mid.app (count = 5)
        assertEquals("com.mid.app", summaries[0].packageName)
        assertEquals(5, summaries[0].count)
        assertEquals(listOf("Mid 4", "Mid 3", "Mid 2"), summaries[0].previewTitles)
        assertEquals(2, summaries[0].truncatedCount)
        assertEquals(utcAt(10, 5), summaries[0].latestPostedAtMillis)

        // Tie on count = 2: com.alpha.app before com.zeta.app alphabetically
        assertEquals("com.alpha.app", summaries[1].packageName)
        assertEquals(2, summaries[1].count)
        assertEquals(listOf("Alpha 2", "Alpha 1"), summaries[1].previewTitles)
        assertEquals(0, summaries[1].truncatedCount)
        assertEquals(utcAt(10, 5), summaries[1].latestPostedAtMillis)

        assertEquals("com.zeta.app", summaries[2].packageName)
        assertEquals(2, summaries[2].count)
        assertEquals(listOf("Zeta 2", "Zeta 1"), summaries[2].previewTitles)
        assertEquals(0, summaries[2].truncatedCount)
        assertEquals(utcAt(10, 2), summaries[2].latestPostedAtMillis)
    }

    @Test
    fun summarizeHeldNotificationsHandlesEmptyInputAndZeroPreviewCap() {
        assertTrue(NotificationDigestMath.summarizeHeldNotifications(emptyList()).isEmpty())

        val cappedZero = NotificationDigestMath.summarizeHeldNotifications(
            events = listOf(
                event(pkg = "com.example.a", postedAtMillis = utcAt(10, 0), title = "Hello"),
                event(pkg = "   ", postedAtMillis = utcAt(10, 1), title = "Ignored blank pkg")
            ),
            maxPreviewTitlesPerPackage = 0
        )
        assertEquals(1, cappedZero.size)
        assertEquals("com.example.a", cappedZero[0].packageName)
        assertEquals(1, cappedZero[0].count)
        assertTrue(cappedZero[0].previewTitles.isEmpty())
        assertEquals(1, cappedZero[0].truncatedCount)
    }
}
