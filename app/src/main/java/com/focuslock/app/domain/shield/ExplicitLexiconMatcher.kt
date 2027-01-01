package com.focuslock.app.domain.shield

import java.text.Normalizer
import java.util.Locale

/**
 * Pure-JVM M20.3c single-pass Aho-Corasick multilingual explicit search/URL matcher.
 *
 * - English explicit terms: strict word/URL delimiter boundaries with Scunthorpe/academic allowlist.
 * - Arabic explicit terms: NFKC + harakat/tatweel strip + alef/alef-maksura/teh-marbuta fold +
 *   proclitic prefix handling + [ArabicRasmMatcher] integration for long unambiguous dotless roots.
 * - Arabizi / Franco-Arab explicit roots: whole-token/URL-segment matching only (never globally
 *   converting digits in normal numbers/years like `1973`).
 *
 * Zero `android.*` dependencies; zero Java 21 `SequencedCollection` APIs.
 */
object ExplicitLexiconMatcher {

    private val INVISIBLE = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF\\u00AD\\u034F\\u061C]")
    private val ARABIC_MARKS = Regex("[\\u0640\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")

    /** Scunthorpe and academic/benign tokens that must never trigger a Latin match. */
    val ALLOWLIST_TOKENS: Set<String> = hashSetOf(
        "assistant", "assessment", "cocktail", "cockpit", "sparse", "analysis",
        "class", "passion", "therapist", "sextant", "scunthorpe", "penistone", "marseille"
    )

    private val ENGLISH_EXPLICIT_TERMS: List<String> = listOf(
        "porn", "porno", "pornhub", "pornography", "pornstar",
        "xvideos", "xnxx", "xhamster", "redtube", "youporn", "tube8", "spankbang", "eporner",
        "brazzers", "bangbros", "naughtyamerica", "onlyfans",
        "chaturbate", "stripchat", "cam4", "bongacams", "livejasmin", "myfreecams",
        "hentai", "nhentai", "hanime", "rule34", "e621", "gelbooru", "danbooru", "fakku",
        "javhd", "javmost", "nsfw", "milf", "bdsm",
        "blowjob", "handjob", "footjob", "deepthroat", "creampie", "bukkake",
        "gangbang", "threesome", "orgasm", "masturbate", "masturbation",
        "fap", "fapping", "erotica", "ecchi", "doujinshi", "ahegao", "futanari", "yiff",
        "shemale", "nudify", "deepnude", "undressai", "camgirl", "sexting", "sextape", "nudes"
    )

    /** Whole-token/segment Arabizi / Franco-Arab explicit roots (no global digit substitution). */
    private val ARABIZI_EXPLICIT_TERMS: List<String> = listOf(
        "seks", "seksi", "siks", "neek", "neik", "nayek", "manyak", "manyook", "manyoka",
        "sharmota", "sharmouta", "sharmoota", "sharm6a", "sharameet", "sharamit",
        "qa7ba", "ka7ba", "2a7ba", "a7ba", "9a7ba",
        "kosomak", "kosomk", "kossomak", "zoby", "zobbi", "zobb", "teez", "tiz", "bezaz", "bzaz",
        "ebo7y", "eba7y", "eba7i", "eba7eya", "eba7ya",
        "fa7esh", "fa7ish", "fa7sha", "fa7esha",
        "dayooth", "dayouth", "dya4a", "so7a2", "se7a2", "3ahera", "3ahra",
        "noodz", "nodz", "aflamseks", "aflamsex", "sexaraby", "sexmasry", "sex3araby", "pornaraby"
    )

    /** Folded unambiguous Arabic explicit roots (>= 3 chars; NFKC/harakat/tatweel/alef/ta-marbuta folded). */
    private val ARABIC_EXPLICIT_TERMS: List<String> = listOf(
        "سكس", "سكسي", "سكسيه", "بورن", "بورنو", "بورنهاب", "اكسفيديوز",
        "اباحي", "اباحيه", "اباحيات", "نيك", "ينيك", "تنيك", "منيوك", "منيوكه",
        "شرموط", "شرموطه", "شراميط", "قحبه", "قحاب", "طيز", "بزاز",
        "دياثه", "ديوث", "لواط", "سحاق", "سحاقيه", "عاهره", "عاهرات",
        "هنتاي", "فاحش", "فاحشه", "فواحش", "افلامسكس", "نودز"
    )

    private val ARABIC_PREFIXES: Set<String> = hashSetOf(
        "ال", "و", "ف", "ب", "ل", "وال", "فال", "بال", "لال"
    )

    private val latinAutomaton: AcAutomaton = AcAutomaton.build(ENGLISH_EXPLICIT_TERMS + ARABIZI_EXPLICIT_TERMS)
    private val arabicAutomaton: AcAutomaton = AcAutomaton.build(ARABIC_EXPLICIT_TERMS)

    /** Normalizes Arabic/mixed text: strip invisible -> NFKC -> strip harakat/tatweel -> fold letters. */
    fun normalizeArabic(raw: String): String {
        val stripped = INVISIBLE.replace(raw, "")
        val nfkc = Normalizer.normalize(stripped, Normalizer.Form.NFKC)
        val noMarks = ARABIC_MARKS.replace(nfkc, "")
        val sb = StringBuilder(noMarks.length)
        for (ch in noMarks) {
            sb.append(foldArabicChar(ch))
        }
        return sb.toString()
    }

    /** Returns true when [text] contains a high-confidence English, Arabic, or Arabizi explicit term. */
    fun matches(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val latinLower = text.lowercase(Locale.US)
        if (latinAutomaton.hasBoundaryMatch(latinLower, ::isLatinMatchValid)) return true
        val normalizedArabic = normalizeArabic(text)
        if (hasArabicLetter(normalizedArabic)) {
            if (arabicAutomaton.hasBoundaryMatch(normalizedArabic, ::isArabicMatchValid)) return true
        }
        return ArabicRasmMatcher.matches(text)
    }

    private fun isLatinMatchValid(text: String, start: Int, endInclusive: Int): Boolean {
        val leftDelim = start == 0 || isDelimiter(text[start - 1])
        val rightDelim = endInclusive == text.lastIndex || isDelimiter(text[endInclusive + 1])
        if (!leftDelim || !rightDelim) return false
        val token = text.substring(start, endInclusive + 1)
        return token !in ALLOWLIST_TOKENS
    }

    private fun isArabicMatchValid(text: String, start: Int, endInclusive: Int): Boolean {
        val rightDelim = endInclusive == text.lastIndex || isDelimiter(text[endInclusive + 1])
        if (!rightDelim) return false
        if (start == 0 || isDelimiter(text[start - 1])) return true
        // Allow standard Arabic proclitics immediately preceding the matched root inside the same token.
        var tokenStart = start
        while (tokenStart > 0 && !isDelimiter(text[tokenStart - 1])) {
            tokenStart--
            if (start - tokenStart > 3) return false
        }
        val prefix = text.substring(tokenStart, start)
        return prefix in ARABIC_PREFIXES
    }

    private fun isDelimiter(ch: Char): Boolean = !Character.isLetterOrDigit(ch)

    private fun hasArabicLetter(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code in 0x0600..0x06FF || code in 0x0750..0x077F) return true
        }
        return false
    }

    private fun foldArabicChar(ch: Char): Char = when (ch.code) {
        0x0622, 0x0623, 0x0625, 0x0671 -> 0x0627.toChar() // آ أ إ ٱ -> ا
        0x0649, 0x06CC, 0x06D2, 0x06CD, 0x06D0 -> 0x064A.toChar() // ى ی ے -> ي
        0x0629, 0x06C1, 0x06BE, 0x06C3 -> 0x0647.toChar() // ة ہ ھ -> ه
        0x06A9 -> 0x0643.toChar() // ک -> ك
        else -> ch
    }

    private class AcNode {
        val next = HashMap<Char, Int>(4)
        var fail: Int = 0
        var matchLengths: IntArray? = null

        fun addMatchLength(len: Int) {
            val prev = matchLengths
            if (prev == null) {
                matchLengths = intArrayOf(len)
                return
            }
            for (v in prev) if (v == len) return
            val nextArr = IntArray(prev.size + 1)
            prev.copyInto(nextArr)
            nextArr[prev.size] = len
            matchLengths = nextArr
        }
    }

    private class AcAutomaton private constructor(private val nodes: Array<AcNode>) {
        fun hasBoundaryMatch(
            text: String,
            validator: (text: String, start: Int, endInclusive: Int) -> Boolean
        ): Boolean {
            var state = 0
            for (i in text.indices) {
                val ch = text[i]
                while (state != 0 && !nodes[state].next.containsKey(ch)) {
                    state = nodes[state].fail
                }
                state = nodes[state].next[ch] ?: 0
                val lengths = nodes[state].matchLengths ?: continue
                for (len in lengths) {
                    val start = i - len + 1
                    if (start >= 0 && validator(text, start, i)) return true
                }
            }
            return false
        }

        companion object {
            fun build(patterns: List<String>): AcAutomaton {
                val list = ArrayList<AcNode>(patterns.size * 4 + 1)
                list.add(AcNode())
                for (raw in patterns) {
                    val p = raw.trim()
                    if (p.isEmpty()) continue
                    var cur = 0
                    for (ch in p) {
                        val existing = list[cur].next[ch]
                        if (existing != null) {
                            cur = existing
                        } else {
                            val idx = list.size
                            list.add(AcNode())
                            list[cur].next[ch] = idx
                            cur = idx
                        }
                    }
                    list[cur].addMatchLength(p.length)
                }
                buildFailureLinks(list)
                return AcAutomaton(list.toTypedArray())
            }

            private fun buildFailureLinks(list: ArrayList<AcNode>) {
                val queue = ArrayDeque<Int>()
                for (child in list[0].next.values) {
                    list[child].fail = 0
                    queue.addLast(child)
                }
                while (queue.isNotEmpty()) {
                    val state = queue.removeFirst()
                    for ((ch, target) in list[state].next) {
                        var f = list[state].fail
                        while (f != 0 && !list[f].next.containsKey(ch)) {
                            f = list[f].fail
                        }
                        val failTarget = list[f].next[ch] ?: 0
                        list[target].fail = failTarget
                        val inherited = list[failTarget].matchLengths
                        if (inherited != null) {
                            for (len in inherited) list[target].addMatchLength(len)
                        }
                        queue.addLast(target)
                    }
                }
            }
        }
    }
}
