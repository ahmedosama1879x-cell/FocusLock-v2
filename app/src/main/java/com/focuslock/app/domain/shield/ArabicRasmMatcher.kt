package com.focuslock.app.domain.shield

import java.text.Normalizer

/**
 * Pure-JVM hybrid Arabic matcher (M20.2).
 *
 * Pipeline: (a) strip invisible/BiDi -> (b) NFKC -> (c) strip tatweel/harakat -> (d) fold Arabic + Persian/Urdu lookalikes.
 * Pass 1 (always): Unicode-aware tokens + single-pass prefix strip against a precomputed [HashSet].
 * Pass 2 (`rasm`): dotless-skeleton compare, only for keywords >= 5 chars (>= 4 when the raw token shows evasion signals).
 * Latin/Arabizi bigrams ("she3r fa7esh") are retained from M20.
 */
object ArabicRasmMatcher {
    private val INVISIBLE = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF\\u00AD\\u034F\\u061C]")
    private val MARKS = Regex("[\\u0640\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")
    private const val DOTLESS_CHARS = "\u066E\u06A1\u066F"
    private const val PERSIAN_URDU_CHARS = "\u06A9\u06CC\u06D2\u06CD\u06D0\u06C1\u06BE\u06C3"
    private const val TATWEEL = '\u0640'

    private fun mapOfGroups(groups: List<Pair<String, Char>>): Map<Char, Char> = buildMap {
        for ((chars, to) in groups) chars.forEach { put(it, to) }
    }

    private val FOLD: Map<Char, Char> = mapOfGroups(listOf(
        "\u0623\u0625\u0622\u0671" to '\u0627', "\u0649" to '\u064A', "\u0629" to '\u0647', "\u06A9" to '\u0643',
        "\u06CC\u06D2\u06CD\u06D0" to '\u064A', "\u06C1\u06BE\u06C3" to '\u0647'
    ))

    private val RASM: Map<Char, Char> = mapOfGroups(listOf(
        "\u0628\u062A\u062B\u0646\u064A" to '\u066E', "\u062C\u062D\u062E" to '\u062D', "\u062F\u0630" to '\u062F',
        "\u0631\u0632" to '\u0631', "\u0633\u0634" to '\u0633', "\u0635\u0636" to '\u0635', "\u0637\u0638" to '\u0637',
        "\u0639\u063A" to '\u0639', "\u0641\u0642\u066F" to '\u06A1'
    ))

    /** Folded explicit terms (فاحش / فاحشه / فاخش variants / فواحش). */
    private val TERMS: Set<String> = hashSetOf("فاحش", "فاحشه", "فاخش", "فاخشه", "فواحش")
    private const val LONG_MIN = 5
    private const val SHORT_MIN = 4
    private val RASM_LONG: Set<String> = TERMS.filter { it.length >= LONG_MIN }.map { rasm(it) }.toHashSet()
    private val RASM_SHORT: Set<String> =
        TERMS.filter { it.length in SHORT_MIN until LONG_MIN }.map { rasm(it) }.toHashSet()

    private val LATIN_FIRST = setOf("she3r", "sher", "ghazal", "ghazl").map { arabizi(it) }.toHashSet()
    private val LATIN_SECOND = setOf("fa7esh", "fahish", "fa7ish").map { arabizi(it) }.toHashSet()
    private const val MIN_SKELETON = 2
    private const val MIN_STEM = 3

    /** Steps (a)-(d). */
    fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(INVISIBLE.replace(text, ""), Normalizer.Form.NFKC)
        val clean = MARKS.replace(nfkc, "")
        val sb = StringBuilder(clean.length)
        for (ch in clean) sb.append(FOLD[ch] ?: ch)
        return sb.toString()
    }

    fun rasm(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) sb.append(RASM[ch] ?: ch)
        return sb.toString()
    }

    /** Latin skeleton: digit/digraph folding then vowel strip. */
    fun arabizi(text: String): String = text.lowercase()
        .replace("sh", "s").replace("kh", "h").replace("gh", "g")
        .replace('3', 'a').replace('7', 'h').replace('5', 'h')
        .filter { it.isLetter() && it !in "aeiouy" }

    /** Unicode-aware split (never ASCII `\b`). */
    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (ch in text) {
            if (Character.isLetterOrDigit(ch)) cur.append(ch) else if (cur.isNotEmpty()) { out.add(cur.toString()); cur.setLength(0) }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    /** Raw-text evasion signals: dotless letters, invisible chars, tatweel, Persian/Urdu letters. */
    fun hasEvasionSignal(raw: String): Boolean =
        raw.any { it == TATWEEL || it in DOTLESS_CHARS || it in PERSIAN_URDU_CHARS } || INVISIBLE.containsMatchIn(raw)

    /** Token itself plus single-pass prefix-stripped stems (`و|ف|ب|ل` then optional `ال`; remainder >= 3). */
    fun stems(token: String): List<String> {
        val out = ArrayList<String>(3)
        out.add(token)
        fun add(s: String) { if (s.length >= MIN_STEM) out.add(s) }
        if (token.startsWith("ال")) add(token.substring(2))
        if (token.isNotEmpty() && token[0] in "وفبل") {
            val rest = token.substring(1)
            add(rest)
            if (rest.startsWith("ال")) add(rest.substring(2))
        }
        return out
    }

    private fun isArabic(token: String) = token.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' }

    private fun arabicHit(token: String, evasion: Boolean, rasmPass: Boolean): Boolean {
        val cands = stems(token)
        if (cands.any { it in TERMS }) return true // Pass 1
        if (!rasmPass) return false
        return cands.any { c -> // Pass 2
            val r = rasm(c)
            (c.length >= LONG_MIN && r in RASM_LONG) || (evasion && c.length >= SHORT_MIN && (r in RASM_LONG || r in RASM_SHORT))
        }
    }

    fun matches(text: String?, rasm: Boolean = true): Boolean {
        if (text.isNullOrBlank()) return false
        val chunks = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        var prevLatin: String? = null
        for (chunk in chunks) {
            val evasion = hasEvasionSignal(chunk)
            for (tok in tokenize(normalize(chunk))) {
                if (isArabic(tok)) {
                    prevLatin = null
                    if (arabicHit(tok, evasion, rasm)) return true
                } else {
                    val k = arabizi(tok)
                    val p = prevLatin
                    if (p != null && p.length >= MIN_SKELETON && k.length >= MIN_SKELETON &&
                        p in LATIN_FIRST && k in LATIN_SECOND
                    ) return true
                    prevLatin = k
                }
            }
        }
        return false
    }
}
