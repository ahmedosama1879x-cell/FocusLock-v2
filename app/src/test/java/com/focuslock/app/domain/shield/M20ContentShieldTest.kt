package com.focuslock.app.domain.shield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M20ContentShieldTest {
    @Test fun chromeBlocklistHasNoWildcardsAndExactTokens() {
        val list = ChromeManagedPolicySpec.URL_BLOCKLIST
        assertTrue(list.none { it.contains('*') })
        assertTrue("google.com/search?udm=2" in list && "google.com/search?tbm=isch" in list)
        assertTrue("spicychat.ai" in list && "nutaku.net" in list)
        val m = ChromeManagedPolicySpec.toMap("[\"example.com\"]")
        assertEquals(true, m["ForceGoogleSafeSearch"]); assertEquals(2, m["ForceYouTubeRestrict"])
        assertEquals(1, m["IncognitoModeAvailability"]); assertEquals("off", m["DnsOverHttpsMode"])
        assertTrue((m["URLBlocklist"] as String).startsWith("[\"example.com\",\"google.com/search?udm=2\""))
    }

    @Test fun captivePassExpiresAndRevertsToStrict() {
        val now = 1_000_000L
        val until = PrivateDnsGuardPolicy.passExpiry(now)
        assertEquals(now + 300_000L, until) // M20.2: 5-minute lease
        assertFalse(PrivateDnsGuardPolicy.plan(now, 0L).passActive)
        assertTrue(PrivateDnsGuardPolicy.plan(now, 0L).disallowConfigPrivateDns)
        assertTrue(PrivateDnsGuardPolicy.plan(now + 1, until).passActive)
        assertTrue(PrivateDnsGuardPolicy.plan(now + 1, until).disallowConfigPrivateDns) // M20.2: never unlocked
        assertTrue(PrivateDnsGuardPolicy.plan(now + 1, until).opportunistic)
        val after = PrivateDnsGuardPolicy.plan(until, until)
        assertTrue(after.disallowConfigPrivateDns && !after.passActive)
        assertEquals("adult-filter-dns.cleanbrowsing.org", after.host)
        assertFalse(PrivateDnsGuardPolicy.isPassActive(now, now + 700_000L))
    }

    @Test fun playUpdateWindowExpires() {
        val now = 5_000L
        val until = GoogleSearchAndPlayGuard.updateWindowExpiry(now)
        assertEquals(now + 900_000L, until)
        assertTrue(GoogleSearchAndPlayGuard.playRestrictionsActive(true, now, 0L))
        assertFalse(GoogleSearchAndPlayGuard.playRestrictionsActive(true, now + 1, until))
        assertTrue(GoogleSearchAndPlayGuard.playRestrictionsActive(true, until, until))
        assertFalse(GoogleSearchAndPlayGuard.playRestrictionsActive(false, now, 0L))
        val p = GoogleSearchAndPlayGuard.PLAY_PACKAGE
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, GoogleSearchAndPlayGuard.classify(p, "MainActivity", true, now, 0L)) // M20.2: surgical Activity map
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, GoogleSearchAndPlayGuard.classify(p, "MainActivity", true, now + 1, until))
    }

    @Test fun whatsAppBlocksStatusChannelsMetaAiOnly() {
        val b = WhatsAppSurfaceGuard.Action.BACK
        val n = WhatsAppSurfaceGuard.Action.NONE
        assertEquals(b, WhatsAppSurfaceGuard.classify("com.whatsapp", listOf("com.whatsapp:id/updates_list"), null))
        assertEquals(b, WhatsAppSurfaceGuard.classify("com.whatsapp", listOf("status_list"), null))
        assertEquals(b, WhatsAppSurfaceGuard.classify("com.whatsapp", emptyList(), "Meta AI"))
        assertEquals(n, WhatsAppSurfaceGuard.classify("com.whatsapp", listOf("com.whatsapp:id/conversations_row"), "Ahmed"))
        assertEquals(n, WhatsAppSurfaceGuard.classify("com.whatsapp", emptyList(), "Family Group"))
        assertEquals(n, WhatsAppSurfaceGuard.classify("com.other", listOf("updates_list"), "Meta AI"))
    }

    @Test fun arabicRasmPositives() {
        listOf("شعر فاحش", "شعر فاخش", "غزل فاحش", "عزل فاخش", "she3r fa7esh").forEach {
            assertTrue(it, ArabicRasmMatcher.matches(it))
        }
    }

    @Test fun arabicRasmZeroFalsePositives() {
        listOf("شعر", "غزل", "شعر المتنبي", "غزل عفيف", "el sa3a 3").forEach {
            assertFalse(it, ArabicRasmMatcher.matches(it))
        }
    }

    @Test fun googleSearchBouncedGeminiAndNotebookLmUntouched() {
        val g = GoogleSearchAndPlayGuard.GSA_PACKAGE
        fun c(pkg: String, cls: String) = GoogleSearchAndPlayGuard.classify(pkg, cls, false, 0L, 0L)
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, c(g, "com.google.android.apps.search.googleapp.SearchActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, c(g, "com.google.android.apps.lens.LensActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, c(g, "com.google.android.googlequicksearchbox.DiscoverActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, c(g, "com.google.android.apps.search.assistant.robin.RobinActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, c(g, "com.google.android.apps.gemini.GeminiSearchActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, c("com.google.android.apps.bard", "SearchActivity"))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, c("com.google.android.apps.notebooklm", "SearchActivity"))
    }

    @Test fun appsScriptDomainsBlockedInChrome() {
        val list = ChromeManagedPolicySpec.URL_BLOCKLIST
        assertTrue("script.google.com" in list && "script.googleusercontent.com" in list)
        val json = ChromeManagedPolicySpec.toMap(null)["URLBlocklist"] as String
        assertTrue(json.contains("\"script.google.com\"") && json.contains("\"script.googleusercontent.com\""))
    }

    @Test fun unionOfLocksNeverWeakensDnsOrInstallLocks() {
        assertFalse(ShieldUnionGuard.canClear(ShieldUnionGuard.DNS, true, false, false))
        assertTrue(ShieldUnionGuard.canClear(ShieldUnionGuard.DNS, false, true, true))
        assertFalse(ShieldUnionGuard.canClear(ShieldUnionGuard.INSTALL_APPS, false, true, false))
        assertTrue(ShieldUnionGuard.canClear(ShieldUnionGuard.INSTALL_APPS, true, false, true))
        assertFalse(ShieldUnionGuard.canClear(ShieldUnionGuard.UNKNOWN_SOURCES, false, true, false))
        assertFalse(ShieldUnionGuard.canClear(ShieldUnionGuard.UNKNOWN_SOURCES, false, false, true))
        assertTrue(ShieldUnionGuard.canClear(ShieldUnionGuard.UNKNOWN_SOURCES, true, false, false))
    }

    // ---- M20.2 ----
    @Test fun chromePolicySpecHasNoDeadKeysAndStrictValues() {
        val m = ChromeManagedPolicySpec.toMap(null)
        assertTrue(m.keys.none { it in ChromeManagedPolicySpec.FORBIDDEN_KEYS })
        assertEquals(2, m["ForceYouTubeRestrict"]); assertEquals(2, m["DeveloperToolsAvailability"])
        val json = m["URLBlocklist"] as String
        listOf("script.google.com", "script.googleusercontent.com", "chrome://history",
            "chrome://settings/clearBrowserData", "view-source:*").forEach { assertTrue(it, json.contains("\"$it\"")) }
    }

    @Test fun chromeBlocklistCapKeepsRequiredEntries() {
        val big = (1..1500).joinToString(",", "[", "]") { "\"u$it.example\"" }
        val merged = ChromeManagedPolicySpec.parseJsonStringArray(ChromeManagedPolicySpec.mergeBlocklistJson(big))
        assertEquals(ChromeManagedPolicySpec.MAX_BLOCKLIST_ENTRIES, merged.size)
        assertTrue("view-source:*" in merged && "script.google.com" in merged && "chrome://history" in merged)
    }

    @Test fun rasmMatchesFahishVariantsAndEvasion() {
        listOf("شعر فاحش", "قصيدة فاحشة", "شعر فـاحـش", "شَعر فاحِشٌ", "قصيدة فا\u200Bحشة", "شعر والفاحشه",
            "شعر ڡاحش", "شعر فاحش\u200F").forEach { assertTrue(it, ArabicRasmMatcher.matches(it)) }
        assertTrue("persian/urdu mix", ArabicRasmMatcher.matches("قصیدہ فاحشہ")) // ی ہ lookalikes
        assertTrue(ArabicRasmMatcher.matches("شعر فاحش", rasm = false)) // pass 1 is always on
    }

    @Test fun rasmZeroFalsePositivesOnShortBenignWords() {
        listOf("بيت", "بين", "خبر", "جبر", "ثبت", "نبي", "بيت الشعر", "خبر جبر بين بيت").forEach {
            assertFalse(it, ArabicRasmMatcher.matches(it))
        }
    }

    @Test fun rasmPassIsGated() {
        // 5+ char keyword dotted-confusable only reachable via rasm pass: فاحشه with ق for ف (no evasion signal needed at len 5)
        assertTrue(ArabicRasmMatcher.matches("قاحشة"))
        assertFalse(ArabicRasmMatcher.matches("قاحشة", rasm = false))
        // 4-char needs evasion signal: plain قاحش is NOT matched
        assertFalse(ArabicRasmMatcher.matches("قاحش"))
    }

    @Test fun extractGoogleSearchQueryDecodesArabic() {
        assertEquals("شعر فاحش", GoogleSearchAndPlayGuard.extractGoogleSearchQuery(
            "www.google.com/search?q=%D8%B4%D8%B9%D8%B1+%D9%81%D8%A7%D8%AD%D8%B4&hl=ar"))
        assertEquals("a b", GoogleSearchAndPlayGuard.extractGoogleSearchQuery("https://google.com/search?hl=en&q=a%20b#x"))
        assertEquals(null, GoogleSearchAndPlayGuard.extractGoogleSearchQuery("example.com/search?q=x"))
        assertEquals(null, GoogleSearchAndPlayGuard.extractGoogleSearchQuery("google.com/search?q=%E0%A4%A"))
    }

    @Test fun playStoreSurgicalActivityMap() {
        val p = GoogleSearchAndPlayGuard.PLAY_PACKAGE
        fun c(cls: String) = GoogleSearchAndPlayGuard.classify(p, cls, true, 0L, 0L)
        listOf("com.google.android.finsky.activities.AssetBrowserActivity", "com.android.vending.MainActivity").forEach {
            assertEquals(it, GoogleSearchAndPlayGuard.Action.BACK, c(it))
        }
        listOf("android.app.AlertDialog", "android.widget.FrameLayout", "com.google.android.finsky.BlockingUpdateFlowActivity",
            "com.google.android.finsky.PlayProtectDialogsActivity").forEach {
            assertEquals(it, GoogleSearchAndPlayGuard.Action.NONE, c(it))
        }
        assertEquals(22, GoogleSearchAndPlayGuard.PLAY_BOUNCE_ACTIVITIES.size)
    }

    @Test fun googleSearchBoxM202Map() {
        val g = GoogleSearchAndPlayGuard.GSA_PACKAGE
        fun c(cls: String) = GoogleSearchAndPlayGuard.classify(g, cls, false, 0L, 0L)
        listOf("x.SearchActivity", "x.GoogleAppActivity", "x.QueryEntryActivity", "x.lens.MainActivity", "x.LensExportedActivity")
            .forEach { assertEquals(it, GoogleSearchAndPlayGuard.Action.BACK, c(it)) }
        listOf("com.google.android.apps.search.assistant.robin.main.MainActivity", "x.OpaActivity")
            .forEach { assertEquals(it, GoogleSearchAndPlayGuard.Action.NONE, c(it)) }
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, GoogleSearchAndPlayGuard.classify("com.google.android.apps.bard", "SearchActivity", false, 0L, 0L))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE,
            GoogleSearchAndPlayGuard.classify("com.google.android.apps.labs.language.tailwind", "SearchActivity", false, 0L, 0L))
    }

    @Test fun whatsAppThreeTierZeroFalseBounce() {
        val w = "com.whatsapp"; val home = "com.whatsapp.HomeActivity"
        val b = WhatsAppSurfaceGuard.Action.BACK; val n = WhatsAppSurfaceGuard.Action.NONE
        // chat with entry/send: message text containing "Updates"/"Meta AI" is never consulted
        assertEquals(n, WhatsAppSurfaceGuard.classifyTiered(w, "com.whatsapp.Conversation", true, false, false))
        assertEquals(n, WhatsAppSurfaceGuard.classifyTiered(w, home, true, true, true))
        assertEquals(b, WhatsAppSurfaceGuard.classifyTiered(w, home, false, true, false))
        assertEquals(b, WhatsAppSurfaceGuard.classifyTiered(w, home, false, false, true))
        assertEquals(n, WhatsAppSurfaceGuard.classifyTiered(w, home, false, false, false)) // off-screen ViewPager tab
        assertEquals(n, WhatsAppSurfaceGuard.classifyTiered(w, "com.whatsapp.Other", false, true, true))
        listOf("x.newsletter.Y", "x.status.playback.Z", "x.StatusPlaybackActivity", "x.metaai.A", "x.hatch.B").forEach {
            assertEquals(it, b, WhatsAppSurfaceGuard.classifyClassName(w, it))
        }
        assertEquals(n, WhatsAppSurfaceGuard.classifyClassName("com.other", "x.newsletter.Y"))
        assertTrue(WhatsAppSurfaceGuard.isInBottomBar(1900, 2000)); assertFalse(WhatsAppSurfaceGuard.isInBottomBar(1000, 2000))
        assertTrue(WhatsAppSurfaceGuard.isUpdatesLabel("المستجدات")); assertFalse(WhatsAppSurfaceGuard.isUpdatesLabel("Updates from Ahmed"))
    }

    @Test fun captiveLeaseExpiresCleanlyAndNeverUnlocksDnsRestriction() {
        val now = 10_000L; val until = PrivateDnsGuardPolicy.passExpiry(now)
        assertEquals(300_000L, PrivateDnsGuardPolicy.CAPTIVE_PASS_MS)
        for (t in listOf(now, now + 1, until - 1, until, until + 1, until + 10_000_000L)) {
            assertTrue("t=$t", PrivateDnsGuardPolicy.plan(t, until).disallowConfigPrivateDns)
        }
        assertTrue(PrivateDnsGuardPolicy.plan(until - 1, until).opportunistic)
        val after = PrivateDnsGuardPolicy.plan(until, until)
        assertFalse(after.opportunistic); assertEquals(PrivateDnsGuardPolicy.STRICT_HOST, after.host)
        assertFalse(PrivateDnsGuardPolicy.needsRevert(now, 0L))
        assertFalse(PrivateDnsGuardPolicy.needsRevert(now, until))
        assertTrue(PrivateDnsGuardPolicy.needsRevert(until, until))
        assertFalse(PrivateDnsGuardPolicy.plan(now, now + 10_000_000L).opportunistic) // implausibly long lease rejected
    }

    @Test fun appsControlClearedOnlyWhenNoAppsControlLock() {
        assertTrue(ShieldUnionGuard.canClearAppsControl(false)); assertFalse(ShieldUnionGuard.canClearAppsControl(true))
    }

    @Test fun playPassAllowsAssetBrowserWhileActiveAndBouncesAfterExpiry() {
        val now = 1_000_000L
        val until = GoogleSearchAndPlayGuard.updateWindowExpiry(now)
        val p = GoogleSearchAndPlayGuard.PLAY_PACKAGE
        val cls = "com.google.android.finsky.activities.AssetBrowserActivity"
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, GoogleSearchAndPlayGuard.classify(p, cls, true, now, until))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, GoogleSearchAndPlayGuard.classify(p, cls, true, until - 1L, until))
        assertEquals("15:00", GoogleSearchAndPlayGuard.formatCountdown(GoogleSearchAndPlayGuard.remainingUpdateWindowMs(now, until)))
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, GoogleSearchAndPlayGuard.classify(p, cls, true, until, until))
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, GoogleSearchAndPlayGuard.classify(p, cls, true, until + 1L, until))
        assertEquals(0L, GoogleSearchAndPlayGuard.remainingUpdateWindowMs(until, until))
    }

    @Test fun playPassEarlyRelockClearsDeadlineImmediately() {
        val now = 2_000_000L
        val cleared = GoogleSearchAndPlayGuard.relockWindowDeadline()
        val p = GoogleSearchAndPlayGuard.PLAY_PACKAGE
        val cls = "com.google.android.finsky.activities.AssetBrowserActivity"
        assertEquals(0L, cleared)
        assertFalse(GoogleSearchAndPlayGuard.isUpdateWindowActive(now, cleared))
        assertEquals(0L, GoogleSearchAndPlayGuard.remainingUpdateWindowMs(now, cleared))
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, GoogleSearchAndPlayGuard.classify(p, cls, true, now, cleared))
    }

    @Test fun chromeGoogleSearchAndWhatsAppStayEnforcedDuringPlayPass() {
        val now = 3_000_000L
        val until = GoogleSearchAndPlayGuard.updateWindowExpiry(now)
        assertTrue(GoogleSearchAndPlayGuard.isUpdateWindowActive(now, until))
        assertEquals(
            GoogleSearchAndPlayGuard.Action.BACK,
            GoogleSearchAndPlayGuard.classify(GoogleSearchAndPlayGuard.GSA_PACKAGE, "x.SearchActivity", true, now, until)
        )
        assertEquals(
            WhatsAppSurfaceGuard.Action.BACK,
            WhatsAppSurfaceGuard.classifyTiered("com.whatsapp", "com.whatsapp.HomeActivity", false, true, false)
        )
        assertTrue(ArabicRasmMatcher.matches("شعر فاحش"))
        val chromeJson = ChromeManagedPolicySpec.toMap(null)["URLBlocklist"] as String
        assertTrue(chromeJson.contains("\"script.google.com\"") && chromeJson.contains("\"view-source:*\""))
    }
}
