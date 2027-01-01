package com.focuslock.app.domain.shield

import com.focuslock.app.domain.UrlBlocklistMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BrowserSearchPuzzleTest {

    private val now = 1_700_000_000_000L

    @Test
    fun composerAllEightPieceCombinationsPreserveIsolationAndPriority() {
        val activeQb = mapOf("reddit.com" to now + 60_000L, "expired.org" to now - 1_000L)
        val expiredQb = mapOf("expired.org" to now - 1_000L, "atnow.org" to now)
        val perm = listOf("example.com", "reddit.com") // overlaps with QB to verify dedup + priority

        // 1. P1=OFF, Perm=OFF, QB=expired -> completely cleared
        val c1 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(false, false, false, perm, expiredQb, now)
        )
        assertTrue(c1.policies.isEmpty())
        assertTrue(c1.urlBlocklistEntries.isEmpty())
        assertNull(c1.urlBlocklistJson)
        assertFalse(c1.hasAnyRestrictions)

        // 2. P1=OFF, Perm=OFF, QB=active -> only active QB in URLBlocklist, zero Piece-1 policies
        val c2 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(false, false, false, perm, activeQb, now)
        )
        assertEquals(setOf("URLBlocklist"), c2.policies.keys)
        assertEquals(listOf("reddit.com"), c2.urlBlocklistEntries)
        assertEquals("[\"reddit.com\"]", c2.urlBlocklistJson)

        // 3. P1=OFF, Perm=ON (with hubs), QB=expired -> permanent + hubs only
        val c3 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(false, true, true, perm, expiredQb, now)
        )
        assertEquals(setOf("URLBlocklist"), c3.policies.keys)
        assertTrue("itch.io" in c3.urlBlocklistEntries)
        assertTrue("example.com" in c3.urlBlocklistEntries)
        assertFalse("myactivity.google.com" in c3.urlBlocklistEntries)
        assertFalse("expired.org" in c3.urlBlocklistEntries)

        // 4. P1=OFF, Perm=ON, QB=active -> active QB before permanent, deduped
        val c4 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(false, true, false, perm, activeQb, now)
        )
        assertEquals(listOf("reddit.com", "example.com"), c4.urlBlocklistEntries)

        // 5. P1=ON, Perm=OFF, QB=expired -> 15 verified policies + core bypass URLs only
        val c5 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(true, false, true, perm, expiredQb, now)
        )
        assertVerifiedPiece1Policies(c5.policies)
        assertEquals(ChromeRestrictionsComposer.CORE_BYPASS_URLS, c5.urlBlocklistEntries)
        assertTrue("myactivity.google.com" in c5.urlBlocklistEntries)
        assertTrue("chrome://history" in c5.urlBlocklistEntries)
        assertTrue("play.google.com" in c5.urlBlocklistEntries)

        // 6. P1=ON, Perm=OFF, QB=active -> bypass URLs then active QB
        val c6 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(true, false, false, perm, activeQb, now)
        )
        assertVerifiedPiece1Policies(c6.policies)
        val bypassCount = ChromeRestrictionsComposer.CORE_BYPASS_URLS.size
        assertEquals("reddit.com", c6.urlBlocklistEntries[bypassCount])
        assertFalse("example.com" in c6.urlBlocklistEntries)

        // 7. P1=ON, Perm=ON, QB=expired -> bypass URLs then permanent (+ hubs)
        val c7 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(true, true, true, perm, expiredQb, now)
        )
        assertVerifiedPiece1Policies(c7.policies)
        assertEquals("myactivity.google.com", c7.urlBlocklistEntries.first())
        assertTrue("itch.io" in c7.urlBlocklistEntries)
        assertTrue("example.com" in c7.urlBlocklistEntries)
        assertFalse("expired.org" in c7.urlBlocklistEntries)

        // 8. P1=ON, Perm=ON, QB=active -> priority order: bypass -> active QB -> custom permanent -> presets (deduped)
        val c8 = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(true, true, true, perm, activeQb, now)
        )
        assertVerifiedPiece1Policies(c8.policies)
        val idxBypass = c8.urlBlocklistEntries.indexOf("myactivity.google.com")
        val idxQb = c8.urlBlocklistEntries.indexOf("reddit.com")
        val idxPerm = c8.urlBlocklistEntries.indexOf("example.com")
        val idxHub = c8.urlBlocklistEntries.indexOf(UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.first())
        assertTrue(idxBypass in 0 until idxQb)
        assertTrue(idxQb < idxPerm && idxPerm < idxHub)
        assertEquals(1, c8.urlBlocklistEntries.count { it == "reddit.com" })
    }

    @Test
    fun composerEnforcesMax1000CapAndZeroDeadPolicies() {
        val hugePermanent = (1..1_250).map { "site$it.example.com" }
        val activeQb = mapOf("urgent-block.org" to now + 30_000L)
        val composed = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(
                chromePoliciesArmed = true,
                permanentBlocksEnabled = true,
                adultGameHubsEnabled = true,
                permanentDomains = hugePermanent,
                quickBlockEntries = activeQb,
                nowMs = now,
                proxyTranslateBypassEnabled = true,
                aiAdultHubsEnabled = true
            )
        )
        assertEquals(ChromeRestrictionsComposer.MAX_BLOCKLIST_ENTRIES, composed.urlBlocklistEntries.size)
        val parsed = ChromeRestrictionsComposer.parseJsonStringArray(composed.urlBlocklistJson)
        assertEquals(ChromeRestrictionsComposer.MAX_BLOCKLIST_ENTRIES, parsed.size)
        assertTrue("myactivity.google.com" in parsed)
        assertTrue("chrome://history" in parsed)
        assertTrue("play.google.com" in parsed)
        assertTrue("urgent-block.org" in parsed)
        assertTrue(composed.policies.keys.none { it in ChromeRestrictionsComposer.FORBIDDEN_KEYS })
    }

    @Test
    fun presetPacksUnionUnderCapAndNeverBlockDeveloperOrStudyDomains() {
        val composed = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(
                chromePoliciesArmed = true,
                permanentBlocksEnabled = true,
                adultGameHubsEnabled = true,
                permanentDomains = listOf("custom-block.example"),
                quickBlockEntries = mapOf("qb-block.org" to now + 60_000L),
                nowMs = now,
                proxyTranslateBypassEnabled = true,
                aiAdultHubsEnabled = true
            )
        )
        assertTrue(composed.urlBlocklistEntries.size <= ChromeRestrictionsComposer.MAX_BLOCKLIST_ENTRIES)
        assertEquals(false, composed.policies["BuiltInDnsClientEnabled"])
        assertEquals(false, ChromeManagedPolicySpec.toMap(null)["BuiltInDnsClientEnabled"])

        val entries = composed.urlBlocklistEntries
        assertTrue("translate.goog" in entries)
        assertTrue("croxyproxy.com" in entries)
        assertTrue("spicychat.ai" in entries)
        assertTrue(entries.indexOf("custom-block.example") < entries.indexOf("translate.goog"))
        assertTrue(entries.indexOf("qb-block.org") < entries.indexOf("custom-block.example"))

        val allPresetDomains = (
            ShieldPresetPacks.PROXY_TRANSLATE_BYPASS_DOMAINS +
                ShieldPresetPacks.AI_ADULT_HUB_DOMAINS
            ).map { it.lowercase() }.toSet()
        for (safe in ShieldPresetPacks.DEVELOPER_SAFE_EXCLUSIONS) {
            assertFalse("Preset packs must never block $safe", safe in allPresetDomains)
            assertFalse("Composed blocklist must never block $safe", safe in entries)
        }
    }

    @Test
    fun captivePortalLeaseRemovedAndUnlimitedDotPresetsPresent() {
        fun locate(rel: String): File = listOf(File("app/$rel"), File(rel)).first { it.isFile }
        val dnsCardSrc = locate("src/main/java/com/focuslock/app/ui/PrivateDnsCard.kt").readText(Charsets.UTF_8)
        assertFalse(dnsCardSrc.contains("CAPTIVE PORTAL LEASE"))
        assertFalse(dnsCardSrc.contains("startCaptivePortalLease"))
        assertTrue(dnsCardSrc.contains("family-filter-dns.cleanbrowsing.org"))
        assertTrue(dnsCardSrc.contains("family.freedns.controld.com"))
        assertTrue(dnsCardSrc.contains("CleanBrowsing Family"))
        assertTrue(dnsCardSrc.contains("AdGuard Family"))
        assertTrue(dnsCardSrc.contains("Control D Family"))

        val shieldMgrSrc = locate("src/main/java/com/focuslock/app/ContentShieldManager.kt").readText(Charsets.UTF_8)
        assertFalse(shieldMgrSrc.contains("startCaptivePortalLease"))
        assertFalse(shieldMgrSrc.contains("CaptiveLeaseStore"))
    }

    @Test
    fun siteQuickBlockIndependentTimersAdditiveExtendAndAutoExpiry() {
        // Add domain A for 30s and domain B for 1h independently
        val addA = SiteQuickBlockMath.addOrExtend(emptyMap(), "https://www.alpha.com/news", 30_000L, now)
        assertTrue(addA.success)
        assertEquals("alpha.com", addA.normalizedDomain)
        assertEquals(now + 30_000L, addA.newEndEpochMs)

        val addB = SiteQuickBlockMath.addOrExtend(addA.updatedEntries, "beta.org", 3_600_000L, now)
        assertTrue(addB.success)
        assertEquals(now + 3_600_000L, addB.newEndEpochMs)
        assertEquals(2, addB.updatedEntries.size)
        assertEquals(now + 30_000L, SiteQuickBlockMath.nextExpiryEpochMs(addB.updatedEntries, now))

        // Truly additive extend on active domain A at now + 10s: max(now + 30s, now + 10s) + 60m
        val extA = SiteQuickBlockMath.addOrExtend(addB.updatedEntries, "alpha.com", 3_600_000L, now + 10_000L)
        assertTrue(extA.success)
        assertEquals(now + 30_000L + 3_600_000L, extA.newEndEpochMs)
        // Domain B untouched
        assertEquals(now + 3_600_000L, extA.updatedEntries["beta.org"])

        // Expiry auto-unblock: at now + 3_600_000L, beta.org expires while alpha.com still has 30s left
        val afterBetaExpiry = now + 3_600_000L
        assertEquals(listOf("alpha.com"), SiteQuickBlockMath.activeDomains(extA.updatedEntries, afterBetaExpiry))
        assertEquals(now + 3_630_000L, SiteQuickBlockMath.nextExpiryEpochMs(extA.updatedEntries, afterBetaExpiry))

        // Extending an already-expired domain uses max(expiredEnd, nowMs) + addedMs = nowMs + addedMs
        val reAddBeta = SiteQuickBlockMath.addOrExtend(extA.updatedEntries, "beta.org", 30_000L, afterBetaExpiry + 5_000L)
        assertTrue(reAddBeta.success)
        assertEquals(afterBetaExpiry + 5_000L + 30_000L, reAddBeta.newEndEpochMs)

        // Codec round-trip
        val decoded = SiteQuickBlockMath.decode(SiteQuickBlockMath.encode(reAddBeta.updatedEntries))
        assertEquals(reAddBeta.updatedEntries, decoded)
    }

    @Test
    fun siteQuickBlockRejectsProtectedSafetyDomainsAndOutOfBoundsDuration() {
        val protectedRes = SiteQuickBlockMath.addOrExtend(emptyMap(), "https://accounts.google.com/signin", 30_000L, now)
        assertFalse(protectedRes.success)
        val geminiRes = SiteQuickBlockMath.addOrExtend(emptyMap(), "https://gemini.google.com/app", 30_000L, now)
        assertFalse(geminiRes.success)
        val tooShort = SiteQuickBlockMath.addOrExtend(emptyMap(), "example.com", 5_000L, now)
        assertFalse(tooShort.success)
    }

    @Test
    fun extractRootDomainHandlesSchemesWwwPortsPathsAndInvalidInputs() {
        assertEquals("example.com", ChromeRestrictionsComposer.extractRootDomain("https://www.example.com/path?q=1"))
        assertEquals("example.com", ChromeRestrictionsComposer.extractRootDomain("http://WWW.Example.COM:8080/a/b#top"))
        assertEquals("sub.example.co.uk", ChromeRestrictionsComposer.extractRootDomain("https://sub.example.co.uk:443/x"))
        assertEquals("example.co.uk", ChromeRestrictionsComposer.extractRootDomain("  www.example.co.uk/foo  "))
        assertEquals("www.com", ChromeRestrictionsComposer.extractRootDomain("https://www.com/test"))

        listOf(
            "",
            "   ",
            "not a domain",
            "localhost",
            "chrome://history",
            "javascript:alert(1)",
            "file:///etc/hosts",
            "user@example.com",
            "https://example.com:99999/path",
            "https://example.com:abc/path",
            "*.example.com",
            "https://..bad..com"
        ).forEach { invalid ->
            assertNull("Expected null for '$invalid'", ChromeRestrictionsComposer.extractRootDomain(invalid))
        }
    }

    @Test
    fun allThreeNewLockKeysMapCleanlyInWatchdogPreferences() {
        val candidates = listOf(
            File("app/src/main/java/com/focuslock/app/WatchdogPreferences.kt"),
            File("src/main/java/com/focuslock/app/WatchdogPreferences.kt")
        )
        val prefsFile = candidates.firstOrNull { it.isFile }
        assertNotNull("WatchdogPreferences.kt must exist for lock-key mapping contract test", prefsFile)
        val src = prefsFile!!.readText(Charsets.UTF_8)
        val fnIdx = src.indexOf("private fun shieldCardLockPrefKey(")
        assertTrue("shieldCardLockPrefKey must exist", fnIdx >= 0)
        val fnSlice = src.substring(fnIdx, minOf(src.length, fnIdx + 1_200))

        val requiredMappings = listOf(
            "CooldownManager.LOCK_KEY_CHROME_POLICIES -> DE_KEY_CHROME_POLICIES_LOCK_ARMED",
            "CooldownManager.LOCK_KEY_WEBSITE_BLOCKS -> DE_KEY_WEBSITE_BLOCKS_LOCK_ARMED",
            "CooldownManager.LOCK_KEY_EXPLICIT_SEARCH -> DE_KEY_EXPLICIT_SEARCH_LOCK_ARMED"
        )
        for (mapping in requiredMappings) {
            assertTrue("Missing shieldCardLockPrefKey mapping: $mapping", fnSlice.contains(mapping))
        }
    }

    private fun assertVerifiedPiece1Policies(policies: Map<String, Any>) {
        assertEquals(1, policies["IncognitoModeAvailability"])
        assertEquals(2, policies["BrowserSignin"])
        assertEquals(4, policies["DownloadRestrictions"])
        assertEquals(true, policies["ForceGoogleSafeSearch"])
        assertEquals(2, policies["ForceYouTubeRestrict"])
        assertEquals(2, policies["DeveloperToolsAvailability"])
        assertEquals("off", policies["DnsOverHttpsMode"])
        assertEquals(false, policies["BuiltInDnsClientEnabled"])
        assertEquals("{\"ProxyMode\":\"direct\"}", policies["ProxySettings"])
        assertEquals(true, policies["DefaultSearchProviderEnabled"])
        assertEquals(1, policies["SafeSitesFilterBehavior"])
        assertEquals(1, policies["SafeBrowsingProtectionLevel"])
        assertEquals(false, policies["NTPContentSuggestionsEnabled"])
        assertEquals(false, policies["SearchSuggestEnabled"])
        assertEquals(false, policies["TranslateEnabled"])
        assertTrue(policies.keys.none { it in ChromeRestrictionsComposer.FORBIDDEN_KEYS })
    }
}
