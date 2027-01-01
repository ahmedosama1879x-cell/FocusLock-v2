package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageDigestMathTest {

    private val minute = 60L * 1_000L

    private fun zeroHourlyRisk(): List<Int> = List(24) { 0 }

    private fun summary(
        pkg: String,
        activeMin: Long,
        passiveMin: Long = 0L,
        sessions: Int = 1
    ) = AppUsageSummary(
        packageName = pkg,
        activeEngagedMs = activeMin * minute,
        passiveIdleMs = passiveMin * minute,
        sessionCount = sessions,
        longestActiveMs = activeMin * minute
    )

    private fun snapshot(
        dateIso: String = "2026-12-25",
        apps: List<AppUsageSummary> = emptyList(),
        darkRoomTriggers: Int = 0,
        quickBlocks: Int = 0,
        hourlyRisk: List<Int> = zeroHourlyRisk(),
        streakDays: Int = 0,
        domains: List<Pair<String, Int>> = emptyList(),
        nextDnsQueries: Int = 0
    ) = DailyMetricsSnapshot(
        dateIso = dateIso,
        appSummaries = apps,
        darkRoomTriggerCount = darkRoomTriggers,
        quickBlockCount = quickBlocks,
        hourlyRiskCounts = hourlyRisk,
        resetTimerStreakDays = streakDays,
        topDomains = domains,
        nextDnsMonthlyQueryCount = nextDnsQueries
    )

    @Test
    fun pseudonymizedFreeTierHidesAllRawPackagesAndDomainsAndMapsDeterministically() {
        val today = snapshot(
            apps = listOf(
                summary("com.instagram.android", activeMin = 15, passiveMin = 2, sessions = 5),
                summary("com.android.chrome", activeMin = 45, passiveMin = 10, sessions = 8),
                summary("org.anki.droid", activeMin = 30, passiveMin = 40, sessions = 3)
            ),
            domains = listOf(
                "reddit.com" to 18,
                "youtube.com" to 42,
                "wikipedia.org" to 9
            )
        )

        val result1 = UsageDigestMath.buildDailyDigestJson(
            today = today,
            historyLast28d = emptyList()
        )
        val result2 = UsageDigestMath.buildDailyDigestJson(
            today = today,
            historyLast28d = emptyList(),
            privacyMode = DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER
        )

        assertEquals(result1, result2)

        val rawSecrets = listOf(
            "com.android.chrome",
            "org.anki.droid",
            "com.instagram.android",
            "youtube.com",
            "reddit.com",
            "wikipedia.org"
        )
        for (secret in rawSecrets) {
            assertFalse(
                "Raw identifier '$secret' must not leak into pseudonymized JSON",
                result1.jsonPayload.contains(secret)
            )
        }

        assertEquals(
            mapOf(
                "APP_01" to "com.android.chrome",
                "APP_02" to "org.anki.droid",
                "APP_03" to "com.instagram.android",
                "DOM_01" to "youtube.com",
                "DOM_02" to "reddit.com",
                "DOM_03" to "wikipedia.org"
            ),
            result1.aliasMap
        )
        assertTrue(result1.jsonPayload.contains("\"app\":\"APP_01\""))
        assertTrue(result1.jsonPayload.contains("\"domain\":\"DOM_01\""))
    }

    @Test
    fun plaintextPaidTierKeepsRealNamesAndLeavesAliasMapEmpty() {
        val today = snapshot(
            apps = listOf(summary("com.android.chrome", activeMin = 25, passiveMin = 5, sessions = 4)),
            domains = listOf("github.com" to 30)
        )

        val result = UsageDigestMath.buildDailyDigestJson(
            today = today,
            historyLast28d = emptyList(),
            privacyMode = DigestPrivacyMode.PLAINTEXT_PAID_TIER
        )

        assertTrue(result.aliasMap.isEmpty())
        assertTrue(result.jsonPayload.contains("\"privacy\":\"PLAINTEXT_PAID_TIER\""))
        assertTrue(result.jsonPayload.contains("\"app\":\"com.android.chrome\""))
        assertTrue(result.jsonPayload.contains("\"domain\":\"github.com\""))
    }

    @Test
    fun computeBaselineComputesExact7dAnd28dMeansAndPositiveAndNegativeDeltas() {
        // 10 days of history: last 7 days have 100 min active + 2 dark room triggers;
        // 3 older days have 200 min active + 5 triggers.
        val history = buildList {
            for (day in 15..24) {
                val activeMin = if (day >= 18) 100L else 200L
                val triggers = if (day >= 18) 2 else 5
                add(
                    snapshot(
                        dateIso = "2026-12-$day",
                        apps = listOf(summary("com.example.app", activeMin = activeMin)),
                        darkRoomTriggers = triggers
                    )
                )
            }
            // Include a duplicate of today in history to verify it is excluded from baseline.
            add(
                snapshot(
                    dateIso = "2026-12-25",
                    apps = listOf(summary("com.example.app", activeMin = 999L)),
                    darkRoomTriggers = 99
                )
            )
        }

        val todayHigher = snapshot(
            dateIso = "2026-12-25",
            apps = listOf(summary("com.example.app", activeMin = 125L))
        )
        val higherBaseline = UsageDigestMath.computeBaseline(todayHigher, history)
        assertEquals(100L * minute, higherBaseline.avgActiveMs7d)
        // (7 * 100 + 3 * 200) / 10 = 130 min
        assertEquals(130L * minute, higherBaseline.avgActiveMs28d)
        assertEquals(2.0, higherBaseline.avgDarkRoomTriggers7d, 0.0001)
        assertNotNull(higherBaseline.activeDeltaPctVs7d)
        assertEquals(25.0, higherBaseline.activeDeltaPctVs7d!!, 0.0001)

        val todayLower = snapshot(
            dateIso = "2026-12-25",
            apps = listOf(summary("com.example.app", activeMin = 70L))
        )
        val lowerBaseline = UsageDigestMath.computeBaseline(todayLower, history)
        assertNotNull(lowerBaseline.activeDeltaPctVs7d)
        assertEquals(-30.0, lowerBaseline.activeDeltaPctVs7d!!, 0.0001)
    }

    @Test
    fun computeBaselineHandlesEmptyAndZeroHistoryWithoutNanOrInfinity() {
        val today = snapshot(
            apps = listOf(summary("com.example.app", activeMin = 60L))
        )

        val emptyBaseline = UsageDigestMath.computeBaseline(today, emptyList())
        assertEquals(0L, emptyBaseline.avgActiveMs7d)
        assertEquals(0L, emptyBaseline.avgActiveMs28d)
        assertEquals(0.0, emptyBaseline.avgDarkRoomTriggers7d, 0.0001)
        assertNull(emptyBaseline.activeDeltaPctVs7d)

        val zeroHistory = listOf(
            snapshot(dateIso = "2026-12-24", apps = listOf(summary("com.example.app", activeMin = 0L))),
            snapshot(dateIso = "2026-12-23", apps = emptyList())
        )
        val zeroBaseline = UsageDigestMath.computeBaseline(today, zeroHistory)
        assertEquals(0L, zeroBaseline.avgActiveMs7d)
        assertNull(zeroBaseline.activeDeltaPctVs7d)

        val digest = UsageDigestMath.buildDailyDigestJson(today, emptyList())
        assertTrue(digest.jsonPayload.contains("\"active_delta_pct_vs_7d\":null"))
        assertFalse(digest.jsonPayload.contains("NaN"))
        assertFalse(digest.jsonPayload.contains("Infinity"))
    }

    @Test
    fun nextDnsQuotaWarningTriggersAt250000Queries() {
        val below = snapshot(nextDnsQueries = 249_999)
        val atThreshold = snapshot(nextDnsQueries = 250_000)

        val belowResult = UsageDigestMath.buildDailyDigestJson(below, emptyList())
        val atResult = UsageDigestMath.buildDailyDigestJson(atThreshold, emptyList())

        assertFalse(belowResult.baseline.nextDnsQuotaWarning)
        assertTrue(belowResult.jsonPayload.contains("\"nextdns_quota_warning\":false"))

        assertTrue(atResult.baseline.nextDnsQuotaWarning)
        assertTrue(atResult.jsonPayload.contains("\"nextdns_quota_warning\":true"))
    }

    @Test
    fun dualBucketSeparationReportsActiveMinAndPassiveIdleMinIndependently() {
        val today = snapshot(
            apps = listOf(
                summary("com.study.reader", activeMin = 12, passiveMin = 95, sessions = 2),
                summary("com.social.feed", activeMin = 40, passiveMin = 3, sessions = 9)
            )
        )

        val result = UsageDigestMath.buildDailyDigestJson(
            today = today,
            historyLast28d = emptyList(),
            privacyMode = DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER
        )

        // Totals: active = 52 min, passive = 98 min
        assertTrue(result.jsonPayload.contains("\"total_active_min\":52"))
        assertTrue(result.jsonPayload.contains("\"total_passive_idle_min\":98"))
        // APP_01 is com.social.feed (40m active, 3m passive); APP_02 is com.study.reader (12m active, 95m passive)
        assertTrue(
            result.jsonPayload.contains(
                "{\"app\":\"APP_01\",\"active_min\":40,\"passive_idle_min\":3,\"sessions\":9}"
            )
        )
        assertTrue(
            result.jsonPayload.contains(
                "{\"app\":\"APP_02\",\"active_min\":12,\"passive_idle_min\":95,\"sessions\":2}"
            )
        )
    }

    @Test
    fun jsonEscapingHandlesQuotesBackslashesAndControlCharacters() {
        val trickyDate = "2026-12-25\"\\\n\r\t\b\u000C\u0001"
        val trickyDomain = "sub\"quote\\slash\nctrl\u001F.example.com"
        val today = snapshot(
            dateIso = trickyDate,
            domains = listOf(trickyDomain to 5)
        )

        val result = UsageDigestMath.buildDailyDigestJson(
            today = today,
            historyLast28d = emptyList(),
            privacyMode = DigestPrivacyMode.PLAINTEXT_PAID_TIER
        )

        assertTrue(
            result.jsonPayload.contains(
                "\"date\":\"2026-12-25\\\"\\\\\\n\\r\\t\\b\\f\\u0001\""
            )
        )
        assertTrue(
            result.jsonPayload.contains(
                "\"domain\":\"sub\\\"quote\\\\slash\\nctrl\\u001f.example.com\""
            )
        )
        // Verify no raw unescaped newline or control character exists in JSON payload.
        assertFalse(result.jsonPayload.any { it.code < 0x20 })
    }

    @Test
    fun typicalFullDailySnapshotStaysStrictlyUnder2048Bytes() {
        val apps = (1..12).map { i ->
            summary(
                pkg = "com.example.category.application$i",
                activeMin = (60 - i * 4).toLong(),
                passiveMin = (i * 5).toLong(),
                sessions = i + 2
            )
        }
        val domains = (1..15).map { i ->
            "service$i.example-domain.org" to (100 - i * 5)
        }
        val hourlyRisk = List(24) { hour -> if (hour >= 22 || hour <= 1) 2 else 0 }
        val today = snapshot(
            dateIso = "2026-12-25",
            apps = apps,
            darkRoomTriggers = 3,
            quickBlocks = 4,
            hourlyRisk = hourlyRisk,
            streakDays = 19,
            domains = domains,
            nextDnsQueries = 185_432
        )
        val history = (1..28).map { d ->
            snapshot(
                dateIso = "2026-11-${d.toString().padStart(2, '0')}",
                apps = listOf(summary("com.example.category.application1", activeMin = 120L)),
                darkRoomTriggers = 1
            )
        }

        val result = UsageDigestMath.buildDailyDigestJson(today, history)

        assertEquals(result.jsonPayload.toByteArray(Charsets.UTF_8).size, result.payloadBytes)
        assertTrue(
            "Expected payloadBytes < 2048, got ${result.payloadBytes}",
            result.payloadBytes < 2_048
        )
        // Verify caps were applied (default maxTopApps=8, maxTopDomains=10).
        assertEquals(18, result.aliasMap.size)
        assertFalse(result.aliasMap.containsKey("APP_09"))
        assertFalse(result.aliasMap.containsKey("DOM_11"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun hourlyRiskCountsShorterThan24ThrowsIllegalArgumentException() {
        snapshot(hourlyRisk = List(23) { 0 })
    }

    @Test(expected = IllegalArgumentException::class)
    fun hourlyRiskCountsLongerThan24ThrowsIllegalArgumentException() {
        snapshot(hourlyRisk = List(25) { 0 })
    }

    @Test
    fun zeroActiveHistoryReturnsNullDeltaAndEscapeJsonPreservesSpace() {
        val today = snapshot(dateIso = "2026-12-25", apps = listOf(summary("com.example.app", activeMin = 30L)))
        val zeroHistory = listOf(
            snapshot(dateIso = "2026-12-24", apps = listOf(summary("com.example.app", activeMin = 0L))),
            snapshot(dateIso = "2026-12-23", apps = emptyList())
        )
        val baseline = UsageDigestMath.computeBaseline(today, zeroHistory)
        assertEquals(0L, baseline.avgActiveMs7d)
        assertNull(baseline.activeDeltaPctVs7d)

        // ASCII space (0x20) must remain literal and not be unicode-escaped
        assertEquals("hello world", UsageDigestMath.escapeJson("hello world"))
    }
}
