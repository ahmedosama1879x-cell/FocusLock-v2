package com.focuslock.app.domain.shield

/** Pure-JVM Arabic Rasm dot-confusion + gated Arabizi matcher for literary-obscene bigrams. */
object ArabicRasmMatcher {
    private val RASM_GROUPS = listOf(
        "جحخ" to 'ح', "عغ" to 'ع', "صض" to 'ص', "سش" to 'س', "طظ" to 'ط', "فق" to 'ف',
        "بتثني" to 'ب', "دذ" to 'د', "رز" to 'ر'
    )
    private val RASM_MAP: Map<Char, Char> = buildMap {
        for ((group, rep) in RASM_GROUPS) group.forEach { put(it, rep) }
        put('ى', 'ب'); put('ئ', 'ب'); put('ة', 'ه')
        listOf('أ', 'إ', 'آ', 'ٱ').forEach { put(it, 'ا') }
    }
    private val DIACRITICS = Regex("[\\u064B-\\u0652\\u0640]")

    /** Normalised rasm skeletons: first-word group x second-word group. */
    private val ARABIC_FIRST = setOf("شعر", "غزل").map { rasm(it) }.toSet()
    private val ARABIC_SECOND = setOf("فاحش").map { rasm(it) }.toSet()
    private val LATIN_FIRST = setOf("she3r", "sher", "ghazal", "ghazl").map { arabizi(it) }.toSet()
    private val LATIN_SECOND = setOf("fa7esh", "fahish", "fa7ish").map { arabizi(it) }.toSet()
    private const val MIN_SKELETON = 2

    fun rasm(text: String): String =
        DIACRITICS.replace(text, "").map { RASM_MAP[it] ?: it }.joinToString("")

    /** Latin skeleton: digit/digraph folding then vowel strip. */
    fun arabizi(text: String): String = text.lowercase()
        .replace("sh", "s").replace("kh", "h").replace("gh", "g")
        .replace('3', 'a').replace('7', 'h').replace('5', 'h')
        .filter { it.isLetter() && it !in "aeiouy" }

    private fun tokens(text: String): List<String> =
        text.trim().split(Regex("[\\s\\p{Punct}،؛؟]+")).filter { it.isNotEmpty() }

    fun matches(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val toks = tokens(text)
        for (i in 0 until toks.size - 1) {
            val a = toks[i]; val b = toks[i + 1]
            val arabic = a.any { it in '\u0600'..'\u06FF' } && b.any { it in '\u0600'..'\u06FF' }
            if (arabic) {
                if (rasm(a) in ARABIC_FIRST && rasm(b) in ARABIC_SECOND) return true
            } else {
                val ka = arabizi(a); val kb = arabizi(b)
                if (ka.length >= MIN_SKELETON && kb.length >= MIN_SKELETON &&
                    ka in LATIN_FIRST && kb in LATIN_SECOND
                ) return true
            }
        }
        return false
    }
}
