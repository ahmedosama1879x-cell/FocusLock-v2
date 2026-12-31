package com.focuslock.app.domain.shield

import java.net.URLDecoder

/** Pure-JVM Activity/window classifier for Google Search app and Play Store (M20). */
object GoogleSearchAndPlayGuard {
    const val GSA_PACKAGE = "com.google.android.googlequicksearchbox"
    const val PLAY_PACKAGE = "com.android.vending"
    const val UPDATE_WINDOW_MS = 15 * 60_000L

    /** Gemini / NotebookLM are never bounced. */
    private val GEMINI_WHITELIST = listOf("robin", "bard", "gemini", "opaactivity", "tailwind", "notebooklm")
    private val GSA_BOUNCE_SIMPLE_NAMES = setOf(
        "SearchActivity", "GoogleAppActivity", "QueryEntryActivity", "LensExportedActivity",
        "LensActivity", "DiscoverActivity"
    )

    /** Verified foreground browsing/install Activities of Play Store; everything else is default-ALLOW. */
    val PLAY_BOUNCE_ACTIVITIES: Set<String> = setOf(
        "AssetBrowserActivity", "MainActivity", "MainActivityPrivate", "InlineAppDetailsDialog",
        "InlineAppDetailsDialogPrivate", "MarketDeepLinkHandlerActivity", "ShowAppInfoActivity",
        "InlineConsumptionAppInstallerActivity", "KidsDeepLinkHandlerActivity", "PlayCoreAcquisitionActivity",
        "DeeplinkInstallsAlias", "HsdpAlias", "TransparentMainActivityPrivate", "PublicReviewsActivity",
        "WriteReviewActivity", "ScreenshotsActivityV2", "FullscreenYoutubeActivity", "OfflineGamesActivity",
        "MultiInstallActivity", "PeerAppSharingInstallActivity", "CubesActivity", "MimeTypeActivity"
    )

    enum class Action { NONE, BACK }

    fun updateWindowExpiry(nowMs: Long): Long = nowMs + UPDATE_WINDOW_MS

    fun isUpdateWindowActive(nowMs: Long, untilMs: Long): Boolean =
        untilMs > nowMs && untilMs - nowMs <= UPDATE_WINDOW_MS

    fun remainingUpdateWindowMs(nowMs: Long, untilMs: Long): Long =
        if (isUpdateWindowActive(nowMs, untilMs)) untilMs - nowMs else 0L

    fun formatCountdown(remainingMs: Long): String {
        val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
        return "%02d:%02d".format(totalSec / 60L, totalSec % 60L)
    }

    /** Early re-lock sentinel (clears the timed pass immediately). */
    fun relockWindowDeadline(): Long = 0L

    /** DISALLOW_INSTALL_APPS / DISALLOW_INSTALL_UNKNOWN_SOURCES apply while frozen and outside the window. */
    fun playRestrictionsActive(freezeActive: Boolean, nowMs: Long, updateUntilMs: Long): Boolean =
        freezeActive && !isUpdateWindowActive(nowMs, updateUntilMs)

    fun classify(
        packageName: String?, className: String?, playFreezeActive: Boolean, nowMs: Long, updateUntilMs: Long
    ): Action = when (packageName) {
        GSA_PACKAGE -> classifyGsa(className)
        PLAY_PACKAGE -> if (playRestrictionsActive(playFreezeActive, nowMs, updateUntilMs) &&
            simpleName(className) in PLAY_BOUNCE_ACTIVITIES) Action.BACK else Action.NONE
        else -> Action.NONE // includes com.google.android.apps.bard and NotebookLM: never touched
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
