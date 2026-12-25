package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlBlocklistMathTest {

    @Test
    fun adultGameHubPresetContainsAllRequiredDomains() {
        val expected = listOf(
            "itch.io",
            "f95zone.to",
            "f95zone.com",
            "summertimesaga.com",
            "nutaku.net",
            "vndb.org",
            "lewdcorner.com",
            "adultgameson.com",
            "erogedownload.com",
            "kimochi.info",
            "gamesofdesire.com",
            "porngameshub.com",
            "dikgames.com"
        )
        assertEquals(expected, UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS)
        for (domain in expected) {
            val validated = UrlBlocklistMath.normalizeAndValidateEntry(domain)
            assertTrue("Preset domain $domain must validate", validated.isValid)
            assertEquals(domain, validated.normalized)
        }
    }

    @Test
    fun normalizeAndValidateAcceptsDomainsWildcardsAndPathPatterns() {
        val plain = UrlBlocklistMath.normalizeAndValidateEntry("  HTTPS://ITCH.IO/  ")
        assertTrue(plain.isValid)
        assertEquals("itch.io", plain.normalized)

        val httpStrip = UrlBlocklistMath.normalizeAndValidateEntry("http://F95Zone.TO///")
        assertTrue(httpStrip.isValid)
        assertEquals("f95zone.to", httpStrip.normalized)

        val wildcardSubdomain = UrlBlocklistMath.normalizeAndValidateEntry("  *.Example.COM/ ")
        assertTrue(wildcardSubdomain.isValid)
        assertEquals("*.example.com", wildcardSubdomain.normalized)

        val pathPattern = UrlBlocklistMath.normalizeAndValidateEntry("https://Google.COM/search*summertime*")
        assertTrue(pathPattern.isValid)
        assertEquals("google.com/search*summertime*", pathPattern.normalized)

        val queryPattern = UrlBlocklistMath.normalizeAndValidateEntry("example.com/path?q=test*")
        assertTrue(queryPattern.isValid)
        assertEquals("example.com/path?q=test*", queryPattern.normalized)
    }

    @Test
    fun normalizeAndValidateRejectsBlankWildcardAllAndMalformed() {
        val invalidInputs = listOf(
            "",
            "   ",
            "*",
            "http://*",
            "https://*/",
            "*://*",
            "notadomain",
            "http://",
            "itch .io",
            "*.com",
            "chrome://settings",
            "javascript:*"
        )
        for (input in invalidInputs) {
            val res = UrlBlocklistMath.normalizeAndValidateEntry(input)
            assertFalse("Expected '$input' to be rejected", res.isValid)
            assertNull(res.normalized)
            assertTrue(!res.errorMessage.isNullOrBlank())
        }
    }

    @Test
    fun normalizeAndValidateRejectsProtectedSafetyOrigins() {
        val protectedInputs = listOf(
            "accounts.google.com",
            "https://ACCOUNTS.GOOGLE.COM/",
            "accounts.google.com/signin",
            "*.accounts.google.com",
            "myaccount.google.com/security",
            "https://myaccount.google.com/security/signinoptions",
            "myaccount.google.com",
            "gemini.google.com",
            "https://gemini.google.com/app",
            "*.google.com"
        )
        for (input in protectedInputs) {
            val res = UrlBlocklistMath.normalizeAndValidateEntry(input)
            assertFalse("Expected protected origin '$input' to be rejected", res.isValid)
            assertNull(res.normalized)
            assertTrue(!res.errorMessage.isNullOrBlank())
        }

        // Non-security myaccount paths (like activitycontrols) and search patterns remain allowed.
        val activityPath = UrlBlocklistMath.normalizeAndValidateEntry("myaccount.google.com/activitycontrols")
        assertTrue(activityPath.isValid)
        assertEquals("myaccount.google.com/activitycontrols", activityPath.normalized)
    }

    @Test
    fun coreTimerGatingEnforcesUpwardOnlyRemoveAndPresetToggle() {
        // Removing custom entries: allowed only when Core Timer is disarmed.
        assertTrue(UrlBlocklistMath.canRemoveEntry(coreTimerArmed = false))
        assertFalse(UrlBlocklistMath.canRemoveEntry(coreTimerArmed = true))

        // Preset toggle when Core Timer is disarmed: free in both directions.
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = false, targetEnabled = true, coreTimerArmed = false))
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = false, coreTimerArmed = false))

        // Preset toggle when Core Timer is armed: upward-only tighten allowed, disable rejected.
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = false, targetEnabled = true, coreTimerArmed = true))
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = true, coreTimerArmed = true))
        assertFalse(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = false, coreTimerArmed = true))
    }

    @Test
    fun mergeEffectiveUrlBlocklistPreservesHistoryDeduplicatesAndRespectsCap() {
        val history = listOf(
            "myactivity.google.com",
            "activitycontrols.google.com",
            "chrome://history",
            "chrome://settings/clearBrowserData"
        )
        val custom = listOf(
            "https://ITCH.IO/",
            "google.com/search*summertime*",
            "accounts.google.com",
            "gemini.google.com",
            "*",
            "myactivity.google.com",
            "customsite.org/"
        )

        val mergedWithPreset = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = history,
            presetEnabled = true,
            customEntries = custom,
            maxEntries = 500
        )

        // All history entries preserved at front without alteration.
        assertEquals(history, mergedWithPreset.take(history.size))
        // Preset domains included once (itch.io not duplicated by custom entry).
        assertTrue(mergedWithPreset.containsAll(UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS))
        assertEquals(1, mergedWithPreset.count { it.equals("itch.io", ignoreCase = true) })
        // Valid custom entries included; invalid/protected entries filtered out.
        assertTrue("google.com/search*summertime*" in mergedWithPreset)
        assertTrue("customsite.org" in mergedWithPreset)
        assertFalse("accounts.google.com" in mergedWithPreset)
        assertFalse("gemini.google.com" in mergedWithPreset)
        assertFalse("*" in mergedWithPreset)

        // Preset disabled omits preset domains while keeping history + custom entries.
        val mergedWithoutPreset = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = history,
            presetEnabled = false,
            customEntries = listOf("customsite.org"),
            maxEntries = 500
        )
        assertEquals(history + "customsite.org", mergedWithoutPreset)

        // Cap respected without dropping history entries.
        val capped = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = history,
            presetEnabled = true,
            customEntries = custom,
            maxEntries = 6
        )
        assertEquals(6, capped.size)
        assertEquals(history, capped.take(4))
    }
}
