package com.focuslock.app.domain.shield

/** Pure-JVM Activity/window classifier for Google Search app and Play Store (M20). */
object GoogleSearchAndPlayGuard {
    const val GSA_PACKAGE = "com.google.android.googlequicksearchbox"
    const val PLAY_PACKAGE = "com.android.vending"
    const val UPDATE_WINDOW_MS = 15 * 60_000L

    private val GEMINI_WHITELIST = listOf("robin", "bard", "gemini", "assistant", "opa")
    private val GSA_BOUNCE_TOKENS = listOf("search", "discover", "lens", "googleapp")

    enum class Action { NONE, BACK }

    fun updateWindowExpiry(nowMs: Long): Long = nowMs + UPDATE_WINDOW_MS

    fun isUpdateWindowActive(nowMs: Long, untilMs: Long): Boolean =
        untilMs > nowMs && untilMs - nowMs <= UPDATE_WINDOW_MS

    /** DISALLOW_INSTALL_APPS / DISALLOW_INSTALL_UNKNOWN_SOURCES apply while frozen and outside the window. */
    fun playRestrictionsActive(freezeActive: Boolean, nowMs: Long, updateUntilMs: Long): Boolean =
        freezeActive && !isUpdateWindowActive(nowMs, updateUntilMs)

    fun classify(
        packageName: String?, className: String?, playFreezeActive: Boolean, nowMs: Long, updateUntilMs: Long
    ): Action = when (packageName) {
        GSA_PACKAGE -> classifyGsa(className)
        PLAY_PACKAGE -> if (playRestrictionsActive(playFreezeActive, nowMs, updateUntilMs)) Action.BACK else Action.NONE
        else -> Action.NONE // includes com.google.android.apps.bard and NotebookLM: never touched
    }

    private fun classifyGsa(className: String?): Action {
        val c = className?.lowercase() ?: return Action.NONE
        if (GEMINI_WHITELIST.any { c.contains(it) }) return Action.NONE
        return if (GSA_BOUNCE_TOKENS.any { c.contains(it) }) Action.BACK else Action.NONE
    }
}
