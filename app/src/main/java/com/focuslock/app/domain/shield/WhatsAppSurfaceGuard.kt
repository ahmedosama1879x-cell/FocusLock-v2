package com.focuslock.app.domain.shield

/** Pure-JVM classifier for `com.whatsapp` accessibility snapshots. */
object WhatsAppSurfaceGuard {
    const val PACKAGE = "com.whatsapp"
    const val META_AI_NAME = "Meta AI"
    private val BLOCKED_VIEW_IDS = setOf("updates_list", "status_list")

    enum class Action { NONE, BACK }

    private fun shortId(id: String): String = id.substringAfterLast('/')

    /**
     * @param viewIds resource ids present in the window (full `com.whatsapp:id/x` or short form)
     * @param conversationContactName text of `conversation_contact_name`, if present
     */
    fun classify(packageName: String?, viewIds: Collection<String>, conversationContactName: String?): Action {
        if (packageName != PACKAGE) return Action.NONE
        if (viewIds.any { shortId(it) in BLOCKED_VIEW_IDS }) return Action.BACK
        if (conversationContactName?.trim() == META_AI_NAME) return Action.BACK
        return Action.NONE
    }

    private val TIER1_CLASS_TOKENS = listOf(".status.playback.", "StatusPlaybackActivity", ".newsletter.", ".metaai.", ".hatch.")
    private val UPDATES_LABELS = listOf("Updates", "المستجدات", "التحديثات")
    const val BOTTOM_BAR_FRACTION = 0.15f

    /** True when the label's bounds start inside the bottom 15% of the screen. */
    fun isInBottomBar(top: Int, screenHeight: Int): Boolean =
        screenHeight > 0 && top >= screenHeight * (1f - BOTTOM_BAR_FRACTION)

    fun isUpdatesLabel(text: CharSequence?): Boolean = text != null && UPDATES_LABELS.any { it.equals(text.toString().trim(), true) }

    /** Tier 1: O(1) className check for TYPE_WINDOW_STATE_CHANGED. */
    fun classifyClassName(packageName: String?, className: String?): Action =
        if (packageName == PACKAGE && className != null && TIER1_CLASS_TOKENS.any { className.contains(it) }) Action.BACK
        else Action.NONE

    /**
     * 3-tier zero-false-bounce guard.
     * Tier 1: className tokens. Tier 2: chat input (`entry`/`send`) present -> NONE, message text is never inspected.
     * Tier 3: only inside HomeActivity; visible `updates_list`, or a selected Updates tab label in the bottom bar.
     */
    fun classifyTiered(
        packageName: String?, className: String?, hasChatInput: Boolean, updatesListVisible: Boolean,
        updatesLabelSelectedInBottomBar: Boolean
    ): Action {
        if (packageName != PACKAGE) return Action.NONE
        if (classifyClassName(packageName, className) == Action.BACK) return Action.BACK
        if (hasChatInput) return Action.NONE
        if (className?.endsWith("HomeActivity") != true) return Action.NONE
        return if (updatesListVisible || updatesLabelSelectedInBottomBar) Action.BACK else Action.NONE
    }
}
