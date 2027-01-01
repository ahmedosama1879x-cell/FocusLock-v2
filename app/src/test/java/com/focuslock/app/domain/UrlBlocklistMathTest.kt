package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlBlocklistMathTest {

    @Test
    fun adultGameHubDomainsContainsCuratedList() {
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
    }

    @Test
    fun normalizeAndValidateAcceptsValidDomainsWildcardsAndPathPatterns() {
        val plain = UrlBlocklistMath.normalizeAndValidateEntry("  HTTPS://ITCH.IO/  ")
        assertTrue(plain.valid)
        assertEquals("itch.io", plain.normalized)
        assertNull(plain.errorMessage)

        val httpDomain = UrlBlocklistMath.normalizeAndValidateEntry("http://F95Zone.To///")
        assertTrue(httpDomain.valid)
        assertEquals("f95zone.to", httpDomain.normalized)

        val wildcardSubdomain = UrlBlocklistMath.normalizeAndValidateEntry("*.Example.COM")
        assertTrue(wildcardSubdomain.valid)
        assertEquals("*.example.com", wildcardSubdomain.normalized)

        val pathPattern = UrlBlocklistMath.normalizeAndValidateEntry("https://Google.com/search*summertime*")
        assertTrue(pathPattern.valid)
        assertEquals("google.com/search*summertime*", pathPattern.normalized)

        val queryPattern = UrlBlocklistMath.normalizeAndValidateEntry("example.org/path?q=test")
        assertTrue(queryPattern.valid)
        assertEquals("example.org/path?q=test", queryPattern.normalized)
    }

    @Test
    fun normalizeAndValidateRejectsBlankWildcardAllAndProtectedSafetyOrigins() {
        val blank = UrlBlocklistMath.normalizeAndValidateEntry("   ")
        assertFalse(blank.valid)
        assertNotNull(blank.errorMessage)

        val wildcardAll = UrlBlocklistMath.normalizeAndValidateEntry("*")
        assertFalse(wildcardAll.valid)

        val wildcardScheme = UrlBlocklistMath.normalizeAndValidateEntry("https://*/")
        assertFalse(wildcardScheme.valid)

        val accounts = UrlBlocklistMath.normalizeAndValidateEntry("https://accounts.google.com/")
        assertFalse(accounts.valid)

        val securityPath = UrlBlocklistMath.normalizeAndValidateEntry("myaccount.google.com/security")
        assertFalse(securityPath.valid)

        val securitySubpath = UrlBlocklistMath.normalizeAndValidateEntry("https://myaccount.google.com/security/checkup/")
        assertFalse(securitySubpath.valid)

        val gemini = UrlBlocklistMath.normalizeAndValidateEntry("GEMINI.GOOGLE.COM")
        assertFalse(gemini.valid)

        val geminiSubpath = UrlBlocklistMath.normalizeAndValidateEntry("https://gemini.google.com/app")
        assertFalse(geminiSubpath.valid)

        val bareGoogle = UrlBlocklistMath.normalizeAndValidateEntry("google.com")
        assertFalse(bareGoogle.valid)

        val wildcardGoogle = UrlBlocklistMath.normalizeAndValidateEntry("*.google.com")
        assertFalse(wildcardGoogle.valid)

        val badSpace = UrlBlocklistMath.normalizeAndValidateEntry("itch.io /games")
        assertFalse(badSpace.valid)

        val badScheme = UrlBlocklistMath.normalizeAndValidateEntry("javascript://alert")
        assertFalse(badScheme.valid)
    }

    @Test
    fun coreTimerLockEnforcesUpwardOnlyPresetToggleAndRemoveGating() {
        // Core Timer disarmed: freely toggle preset ON/OFF and remove entries
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = false, targetEnabled = true, coreTimerArmed = false))
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = false, coreTimerArmed = false))
        assertTrue(UrlBlocklistMath.canRemoveEntry(coreTimerArmed = false))

        // Core Timer armed: turning preset ON (tighten) is allowed, turning OFF is rejected, removing is rejected
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = false, targetEnabled = true, coreTimerArmed = true))
        assertFalse(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = false, coreTimerArmed = true))
        assertFalse(UrlBlocklistMath.canRemoveEntry(coreTimerArmed = true))

        // Emergency Recovery force-clear overrides Core Timer lock
        assertTrue(UrlBlocklistMath.canTogglePreset(currentEnabled = true, targetEnabled = false, coreTimerArmed = true, forceEmergencyClear = true))
        assertTrue(UrlBlocklistMath.canRemoveEntry(coreTimerArmed = true, forceEmergencyClear = true))
    }

    @Test
    fun mergeEffectiveUrlBlocklistPreservesHistoryDeduplicatesAndCapsMaxEntries() {
        val history = listOf(
            "myactivity.google.com",
            "activitycontrols.google.com",
            "chrome://history"
        )
        val custom = listOf(
            "https://ITCH.IO/",
            "google.com/search*summertime*",
            "myactivity.google.com",
            "accounts.google.com",
            "*"
        )

        val merged = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = history,
            presetEnabled = true,
            customEntries = custom,
            maxEntries = 500
        )

        // All history entries preserved first and never overwritten
        assertEquals(history, merged.take(history.size))
        // Adult-Game Hubs preset domains included once
        assertTrue(merged.contains("itch.io"))
        assertTrue(merged.contains("f95zone.to"))
        assertTrue(merged.contains("dikgames.com"))
        // Custom pattern included
        assertTrue(merged.contains("google.com/search*summertime*"))
        // Protected and wildcard-all custom entries excluded
        assertFalse(merged.contains("accounts.google.com"))
        assertFalse(merged.contains("*"))
        // Deduplicated: itch.io and myactivity.google.com appear only once
        assertEquals(1, merged.count { it.equals("itch.io", ignoreCase = true) })
        assertEquals(1, merged.count { it.equals("myactivity.google.com", ignoreCase = true) })

        // Cap enforcement preserves history first
        val capped = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = history,
            presetEnabled = true,
            customEntries = custom,
            maxEntries = 4
        )
        assertEquals(4, capped.size)
        assertEquals(history, capped.take(3))
        assertEquals("itch.io", capped[3])
    }
}
