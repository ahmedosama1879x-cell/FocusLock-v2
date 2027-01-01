package com.focuslock.app.domain.shield

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplicitLexiconMatcherTest {

    @Test
    fun blocksExplicitEnglishQueriesAndDelimitedUrls() {
        val positives = listOf(
            "watch porn online",
            "https://www.google.com/search?q=hentai-video&hl=en",
            "https://example.com/path/pornhub_mirror?ref=1",
            "nsfw/rule34=gallery",
            "search?q=deepnude&safe=off",
            "ONLYFANS leak",
            "xvideos",
            "xnxx",
            "chaturbate live"
        )
        for (q in positives) {
            assertTrue("Expected English explicit match for '$q'", ExplicitLexiconMatcher.matches(q))
        }
    }

    @Test
    fun blocksObfuscatedArabicWithHarakatTatweelAndAlefVariants() {
        val positives = listOf(
            "سكس",
            "سِكْسٌ",
            "ســـكـــس",
            "أفلام إباحية",
            "آباحية",
            "إباحي",
            "الاباحيه",
            "والسكس",
            "بـورنـهـاب",
            "شَرموطَة",
            "قحبة",
            "فاحشة",
            "شعر فـاحـش",
            "قصيدة فا\u200Bحشة",
            "شعر ڡاحش",
            "افلام سكس عربي"
        )
        for (q in positives) {
            assertTrue("Expected Arabic explicit match for '$q'", ExplicitLexiconMatcher.matches(q))
        }
    }

    @Test
    fun blocksWholeTokenArabiziQueriesAndUrlSegments() {
        val positives = listOf(
            "aflam seks",
            "https://google.com/search?q=sharmota&hl=ar",
            "qa7ba",
            "2a7ba",
            "eba7y video",
            "she3r fa7esh",
            "search?q=3ahera-clip",
            "dayooth",
            "noodz"
        )
        for (q in positives) {
            assertTrue("Expected Arabizi explicit match for '$q'", ExplicitLexiconMatcher.matches(q))
        }
    }

    @Test
    fun zeroFalsePositivesOnScunthorpeAcademicNumbersAndBenignUrls() {
        val benign = listOf(
            "assistant",
            "assessment",
            "cockpit",
            "cocktail",
            "sparse",
            "analysis",
            "class",
            "passion",
            "therapist",
            "sextant",
            "scunthorpe",
            "penistone",
            "marseille",
            "1973",
            "October 1973 war history",
            "https://translate.google.com/?sl=en&tl=ar&text=assessment",
            "https://github.com/org/sparse-analysis-assistant",
            "https://gemini.google.com/app",
            "https://notebooklm.google.com/",
            "شعر المتنبي",
            "غزل عفيف",
            "مصر 1973",
            "el sa3a 3",
            "بيت خبر جبر ثبت نبي",
            "",
            "   "
        )
        for (q in benign) {
            assertFalse("Unexpected false positive for '$q'", ExplicitLexiconMatcher.matches(q))
        }
    }

    @Test
    fun normalizeArabicStripsMarksTatweelAndFoldsAlefMaksuraTehMarbuta() {
        assertEquals("اباحيه", ExplicitLexiconMatcher.normalizeArabic("إِبَـاحِـيَّـةٌ"))
        assertEquals("افلام", ExplicitLexiconMatcher.normalizeArabic("أَفْلَام"))
        assertEquals("علي", ExplicitLexiconMatcher.normalizeArabic("عَلَى"))
    }
}
