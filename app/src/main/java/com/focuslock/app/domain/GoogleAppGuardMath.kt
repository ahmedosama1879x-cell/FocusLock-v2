package com.focuslock.app.domain

import java.util.Locale

enum class GoogleAppGuardAction {
    ALLOW,
    BLOCK
}

data class GoogleAppGuardDecision(
    val action: GoogleAppGuardAction,
    val reason: String
)

/**
 * Pure JVM classifier for `com.google.android.googlequicksearchbox` Accessibility signals.
 *
 * Fail-safe ordering:
 * 1. Strict Gemini / Assistant allowlist is ALWAYS checked first so Gemini is never interrupted.
 * 2. Activity/History deletion screens and the Google App bottom bar (Search/Discover) are blocked.
 * 3. Unmatched screens default to ALLOW.
 */
object GoogleAppGuardMath {

    const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    const val DEFAULT_BOUNCE_DEBOUNCE_MS = 350L
    const val MIN_BOTTOM_BAR_MATCHES = 2

    private val GEMINI_CLASS_TOKENS: List<String> = listOf(
        "robin",
        "gemini",
        "assistant"
    )

    private val GEMINI_TEXT_TOKENS: List<String> = listOf(
        "ask gemini",
        "gemini"
    )

    private val ACTIVITY_HISTORY_TEXT_TOKENS: List<String> = listOf(
        "ai mode history",
        "my activity",
        "web & app activity",
        "delete activity",
        "delete last 15"
    )

    private val GOOGLE_BOTTOM_BAR_LABELS: Set<String> = setOf(
        "home",
        "search",
        "notifications",
        "activity"
    )

    fun evaluate(
        packageName: String?,
        activityClassName: String?,
        nodeTexts: Collection<String>
    ): GoogleAppGuardDecision {
        if (packageName?.trim() != GOOGLE_APP_PACKAGE) {
            return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "non_google_app")
        }

        val classLower = activityClassName?.trim()?.lowercase(Locale.US).orEmpty()
        val normalizedTexts = nodeTexts.mapNotNull { raw ->
            raw.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }
        }

        // 1. Strict Gemini allowlist (checked first, fail-safe)
        for (token in GEMINI_CLASS_TOKENS) {
            if (classLower.contains(token)) {
                return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "gemini_class:$token")
            }
        }
        for (text in normalizedTexts) {
            for (token in GEMINI_TEXT_TOKENS) {
                if (text.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "gemini_text:$token")
                }
            }
        }

        // 2. Block Activity/History deletion surfaces
        for (text in normalizedTexts) {
            for (token in ACTIVITY_HISTORY_TEXT_TOKENS) {
                if (text.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.BLOCK, "activity_history:$token")
                }
            }
        }

        // 3. Block Google App Search/Discover shell when >= 2 bottom bar tabs are present
        val matchedTabs = LinkedHashSet<String>(GOOGLE_BOTTOM_BAR_LABELS.size)
        for (text in normalizedTexts) {
            for (label in GOOGLE_BOTTOM_BAR_LABELS) {
                if (matchesBottomBarLabel(text, label)) {
                    matchedTabs.add(label)
                }
            }
            if (matchedTabs.size >= MIN_BOTTOM_BAR_MATCHES) {
                return GoogleAppGuardDecision(
                    GoogleAppGuardAction.BLOCK,
                    "google_bottom_bar:${matchedTabs.sorted().joinToString("+")}"
                )
            }
        }

        return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "no_block_signal")
    }

    fun shouldBounce(
        nowElapsedMs: Long,
        lastBounceElapsedMs: Long,
        debounceMs: Long = DEFAULT_BOUNCE_DEBOUNCE_MS
    ): Boolean {
        if (lastBounceElapsedMs <= 0L) return true
        val elapsed = nowElapsedMs - lastBounceElapsedMs
        return elapsed < 0L || elapsed >= debounceMs.coerceAtLeast(0L)
    }

    private fun matchesBottomBarLabel(normalizedText: String, label: String): Boolean {
        if (normalizedText == label) return true
        return normalizedText.startsWith("$label,") || normalizedText.startsWith("$label\n")
    }
}
