package com.focuslock.app.domain.shield

import java.net.URLDecoder

/** Pure-JVM Activity/window classifier for Google Search app (M20.3a: Play Store bounce removed). */
object GoogleSearchAndPlayGuard {
    const val GSA_PACKAGE = "com.google.android.googlequicksearchbox"
    const val PLAY_PACKAGE = "com.android.vending"

    /** Gemini / NotebookLM are never bounced. */
    private val GEMINI_WHITELIST = listOf("robin", "bard", "gemini", "opaactivity", "tailwind", "notebooklm")
    private val GSA_BOUNCE_SIMPLE_NAMES = setOf(
        "SearchActivity", "GoogleAppActivity", "QueryEntryActivity", "LensExportedActivity",
        "LensActivity", "DiscoverActivity"
    )

    enum class Action { NONE, BACK }

    /**
     * Classifies Accessibility window transitions.
     * Play Store (`com.android.vending`) is enforced strictly at OS level by PlayStoreLockManager
     * and is never bounced via Accessibility.
     */
    fun classify(
        packageName: String?,
        className: String?,
        playFreezeActive: Boolean = false,
        nowMs: Long = 0L,
        updateUntilMs: Long = 0L
    ): Action = when (packageName) {
        GSA_PACKAGE -> classifyGsa(className)
        else -> Action.NONE // includes com.android.vending, com.google.android.apps.bard, NotebookLM
    }

    private fun simpleName(className: String?): String? = className?.substringAfterLast('.')?.substringAfterLast('$')

    private fun classifyGsa(className: String?): Action {
        val c = className ?: return Action.NONE
        if (GEMINI_WHITELIST.any { c.contains(it, ignoreCase = true) }) return Action.NONE
        val simple = simpleName(c)
        return if (simple in GSA_BOUNCE_SIMPLE_NAMES || c.endsWith("lens.MainActivity")) Action.BACK else Action.NONE
    }

    /** Pure helper: percent-decoded `q=` of a Chrome url_bar text containing `google.com/search`, else null. */
    fun extractGoogleSearchQuery(urlBarText: String): String? {
        val idx = urlBarText.indexOf("google.com/search")
        if (idx < 0) return null
        val qs = urlBarText.substring(idx).substringAfter('?', "").substringBefore('#')
        for (part in qs.split('&')) {
            if (part.startsWith("q=")) {
                return runCatching { URLDecoder.decode(part.substring(2), "UTF-8") }.getOrNull()
            }
        }
        return null
    }
}
