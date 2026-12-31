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
        assertEquals(now + 600_000L, until)
        assertFalse(PrivateDnsGuardPolicy.plan(now, 0L).passActive)
        assertTrue(PrivateDnsGuardPolicy.plan(now, 0L).disallowConfigPrivateDns)
        assertTrue(PrivateDnsGuardPolicy.plan(now + 1, until).passActive)
        assertFalse(PrivateDnsGuardPolicy.plan(now + 1, until).disallowConfigPrivateDns)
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
        assertEquals(GoogleSearchAndPlayGuard.Action.BACK, GoogleSearchAndPlayGuard.classify(p, "X", true, now, 0L))
        assertEquals(GoogleSearchAndPlayGuard.Action.NONE, GoogleSearchAndPlayGuard.classify(p, "X", true, now + 1, until))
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
}
