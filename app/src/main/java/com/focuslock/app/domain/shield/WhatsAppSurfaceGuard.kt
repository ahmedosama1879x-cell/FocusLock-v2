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
}
