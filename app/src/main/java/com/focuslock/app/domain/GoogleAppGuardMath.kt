package com.focuslock.app.domain

import java.util.Locale

enum class GoogleAppGuardAction {
    ALLOW,
    BLOCK
}

enum class FastPathAction {
    ALLOW,
    BLOCK,
    INSPECT_TREE
}

data class GoogleAppGuardDecision(
    val action: GoogleAppGuardAction,
    val reason: String
)

data class FastPathDecision(
    val action: FastPathAction,
    val reason: String
)

/**
 * Pure JVM classifier for Google App (`com.google.android.googlequicksearchbox`),
 * Google Play Services (`com.google.android.gms`), Chrome (`com.android.chrome`),
 * and Settings sub-screen Accessibility signals.
 *
 * Fail-safe ordering:
 * 1. Strict Gemini / Assistant allowlist is ALWAYS checked first for Google App so Gemini is never interrupted.
 * 2. Fast-path `(packageName, className)` checks run before any Accessibility node-tree traversal.
 * 3. Benign GMS flows (Sign-in, Passkeys, Autofill, Play Protect) and normal Chrome browsing are preserved.
 * 4. Unmatched screens default to ALLOW.
 */
object GoogleAppGuardMath {

    const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    const val GMS_PACKAGE = "com.google.android.gms"
    const val CHROME_PACKAGE = "com.android.chrome"
    const val DEFAULT_BOUNCE_DEBOUNCE_MS = 350L
    const val MIN_BOTTOM_BAR_MATCHES = 2

    val SETTINGS_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.android.settings.intelligence",
        "com.samsung.android.settings.intelligence",
        "com.samsung.accessibility"
    )

    private val GEMINI_CLASS_TOKENS: List<String> = listOf(
        "robin",
        "gemini",
        "bard",
        "voiceinteraction",
        "digitalassistant",
        "assistant"
    )

    private val GOOGLE_FAST_BLOCK_CLASS_TOKENS: List<String> = listOf(
        "searchactivity",
        "googleappactivity",
        "velvetactivity",
        "discover",
        "feed",
        "minusone",
        "myactivity",
        "activityhistory",
        "historyactivity",
        "searchhistory",
        "activitycontrols",
        "inappbrowser",
        "customtab",
        "webbrowser",
        "browseractivity"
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
        "delete last 15",
        "activity controls"
    )

    private val GMS_BENIGN_CLASS_TOKENS: List<String> = listOf(
        "signin",
        "login",
        "auth.uiflows",
        "minutemaid",
        "minute_maid",
        "reauth",
        "oauth",
        "fido",
        "passkey",
        "credential",
        "autofill",
        "playprotect",
        "verifyapps",
        "safetynet",
        "recaptcha"
    )

    private val GMS_FAST_BLOCK_CLASS_TOKENS: List<String> = listOf(
        "myactivity",
        "activitycontrols",
        "deleteactivity",
        "activityhistory"
    )

    private val GMS_ACCOUNT_PRIVACY_CONTEXT_TOKENS: List<String> = listOf(
        "manage your google account",
        "data & privacy"
    )

    private val GMS_ACCOUNT_DELETION_SECONDARY_TOKENS: List<String> = listOf(
        "delete",
        "history",
        "activity",
        "auto-delete",
        "timeline",
        "things you've done"
    )

    private val CHROME_FAST_BLOCK_CLASS_TOKENS: List<String> = listOf(
        "historyactivity",
        "clearbrowsingdata",
        "quickdelete"
    )

    private val CHROME_FAST_ALLOW_CLASS_TOKENS: List<String> = listOf(
        "chrometabbedactivity",
        "customtabactivity",
        "documentactivity",
        "bookmarkactivity",
        "downloadactivity",
        "webappactivity"
    )

    private val CHROME_OVERFLOW_POPUP_CLASS_TOKENS: List<String> = listOf(
        "popupwindow",
        "listpopupwindow",
        "menupopupwindow",
        "dropdownlistview",
        "popupdecorview"
    )

    private val CHROME_DELETE_DATA_TEXT_TOKENS: List<String> = listOf(
        "delete browsing data",
        "clear browsing data",
        "delete last 15 minutes",
        "delete data"
    )

    private val COLOR_CORRECTION_CLASS_TOKENS: List<String> = listOf(
        "daltonizer",
        "colorcorrection",
        "colourcorrection"
    )

    private val COLOR_CORRECTION_TEXT_TOKENS: List<String> = listOf(
        "colour correction",
        "color correction",
        "تصحيح الألوان"
    )

    private val GOOGLE_BOTTOM_BAR_LABELS: Set<String> = setOf(
        "home",
        "search",
        "notifications",
        "activity"
    )

    /**
     * Zero-latency fast-path classifier evaluated immediately on `TYPE_WINDOW_STATE_CHANGED`
     * using only `(packageName, activityClassName)` BEFORE any Accessibility node-tree traversal.
     */
    fun evaluateFastPath(
        packageName: String?,
        activityClassName: String?
    ): FastPathDecision {
        val pkg = packageName?.trim().orEmpty()
        val classLower = activityClassName?.trim()?.lowercase(Locale.US).orEmpty()

        return when (pkg) {
            GOOGLE_APP_PACKAGE -> {
                for (token in GEMINI_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.ALLOW, "fast_gemini_class:$token")
                    }
                }
                for (token in GOOGLE_FAST_BLOCK_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.BLOCK, "fast_google_class:$token")
                    }
                }
                FastPathDecision(FastPathAction.INSPECT_TREE, "google_inspect_tree")
            }

            GMS_PACKAGE -> {
                for (token in GMS_BENIGN_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.ALLOW, "fast_gms_benign:$token")
                    }
                }
                for (token in GMS_FAST_BLOCK_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.BLOCK, "fast_gms_class:$token")
                    }
                }
                FastPathDecision(FastPathAction.INSPECT_TREE, "gms_inspect_tree")
            }

            CHROME_PACKAGE -> {
                for (token in CHROME_FAST_BLOCK_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.BLOCK, "fast_chrome_class:$token")
                    }
                }
                for (token in CHROME_FAST_ALLOW_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.ALLOW, "fast_chrome_browsing:$token")
                    }
                }
                for (token in CHROME_OVERFLOW_POPUP_CLASS_TOKENS) {
                    if (classLower.contains(token)) {
                        return FastPathDecision(FastPathAction.ALLOW, "fast_chrome_overflow_menu:$token")
                    }
                }
                FastPathDecision(FastPathAction.INSPECT_TREE, "chrome_inspect_tree")
            }

            else -> {
                if (pkg in SETTINGS_PACKAGES) {
                    FastPathDecision(FastPathAction.INSPECT_TREE, "settings_inspect_tree")
                } else {
                    FastPathDecision(FastPathAction.ALLOW, "non_guarded_package")
                }
            }
        }
    }

    fun evaluate(
        packageName: String?,
        activityClassName: String?,
        nodeTexts: Collection<String>
    ): GoogleAppGuardDecision {
        val pkg = packageName?.trim().orEmpty()
        val classLower = activityClassName?.trim()?.lowercase(Locale.US).orEmpty()
        val normalizedTexts = nodeTexts.mapNotNull { raw ->
            raw.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }
        }

        return when {
            pkg == GOOGLE_APP_PACKAGE -> evaluateGoogleApp(classLower, normalizedTexts)
            pkg == GMS_PACKAGE -> evaluateGmsOrSettingsHistory(classLower, normalizedTexts, isGms = true)
            pkg in SETTINGS_PACKAGES -> evaluateGmsOrSettingsHistory(classLower, normalizedTexts, isGms = false)
            pkg == CHROME_PACKAGE -> evaluateChrome(classLower, normalizedTexts)
            else -> GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "non_google_app")
        }
    }

    fun isColorCorrectionSettingsScreen(
        activityClassName: String?,
        nodeTexts: Collection<String>
    ): Boolean {
        val classLower = activityClassName?.trim()?.lowercase(Locale.US).orEmpty()
        if (COLOR_CORRECTION_CLASS_TOKENS.any { classLower.contains(it) }) {
            return true
        }
        for (raw in nodeTexts) {
            val lower = raw.trim().lowercase(Locale.US)
            if (lower.isEmpty()) continue
            if (COLOR_CORRECTION_TEXT_TOKENS.any { lower.contains(it) }) {
                return true
            }
        }
        return false
    }

    private fun evaluateGoogleApp(
        classLower: String,
        normalizedTexts: List<String>
    ): GoogleAppGuardDecision {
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

    private fun evaluateGmsOrSettingsHistory(
        classLower: String,
        normalizedTexts: List<String>,
        isGms: Boolean
    ): GoogleAppGuardDecision {
        if (isGms) {
            for (token in GMS_BENIGN_CLASS_TOKENS) {
                if (classLower.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "gms_benign_class:$token")
                }
            }
            for (token in GMS_FAST_BLOCK_CLASS_TOKENS) {
                if (classLower.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.BLOCK, "gms_history_class:$token")
                }
            }
        }

        for (text in normalizedTexts) {
            for (token in ACTIVITY_HISTORY_TEXT_TOKENS) {
                if (text.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.BLOCK, "gms_activity_history:$token")
                }
            }
        }

        val hasAccountPrivacyContext = normalizedTexts.any { txt ->
            GMS_ACCOUNT_PRIVACY_CONTEXT_TOKENS.any { txt.contains(it) }
        }
        if (hasAccountPrivacyContext) {
            for (text in normalizedTexts) {
                for (token in GMS_ACCOUNT_DELETION_SECONDARY_TOKENS) {
                    if (text.contains(token)) {
                        return GoogleAppGuardDecision(
                            GoogleAppGuardAction.BLOCK,
                            "gms_account_privacy:$token"
                        )
                    }
                }
            }
        }

        return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "gms_no_block_signal")
    }

    private fun evaluateChrome(
        classLower: String,
        normalizedTexts: List<String>
    ): GoogleAppGuardDecision {
        for (token in CHROME_FAST_BLOCK_CLASS_TOKENS) {
            if (classLower.contains(token)) {
                return GoogleAppGuardDecision(GoogleAppGuardAction.BLOCK, "chrome_history_class:$token")
            }
        }
        for (token in CHROME_FAST_ALLOW_CLASS_TOKENS) {
            if (classLower.contains(token)) {
                return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "chrome_browsing_class:$token")
            }
        }
        for (token in CHROME_OVERFLOW_POPUP_CLASS_TOKENS) {
            if (classLower.contains(token)) {
                return GoogleAppGuardDecision(GoogleAppGuardAction.ALLOW, "chrome_overflow_menu:$token")
            }
        }
        for (text in normalizedTexts) {
            for (token in CHROME_DELETE_DATA_TEXT_TOKENS) {
                if (text.contains(token)) {
                    return GoogleAppGuardDecision(GoogleAppGuardAction.BLOCK, "chrome_delete_data:$token")
                }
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
