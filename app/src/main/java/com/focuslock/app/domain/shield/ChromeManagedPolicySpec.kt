package com.focuslock.app.domain.shield

/** Pure-JVM M20 spec for `com.android.chrome` managed restrictions (Android:string JSON URLBlocklist). */
object ChromeManagedPolicySpec {
    const val CHROME_PACKAGE = "com.android.chrome"
    const val KEY_URL_BLOCKLIST = "URLBlocklist"
    const val KEY_SAFE_SEARCH = "ForceGoogleSafeSearch"
    const val KEY_YOUTUBE_RESTRICT = "ForceYouTubeRestrict"
    const val KEY_INCOGNITO = "IncognitoModeAvailability"
    const val KEY_DOH_MODE = "DnsOverHttpsMode"
    const val KEY_BUILTIN_DNS_CLIENT = "BuiltInDnsClientEnabled"
    const val KEY_DEV_TOOLS = "DeveloperToolsAvailability"
    const val MAX_BLOCKLIST_ENTRIES = 1_000

    /** Chrome 159 keys that are unknown/Android-ignored and must never be emitted (M20.2 cleanup). */
    val FORBIDDEN_KEYS: Set<String> = setOf(
        "BrowserGuestModeEnabled", "DefaultSearchProviderKeyword",
        "ExemptDomainFileTypePairsFromFileTypeDownloadWarnings", "TranslatorAPIAllowed",
        "AllowDeletingBrowserHistory", "SyncDisabled"
    )

    /** Always preserved in the merged JSON blocklist (kept out of [URL_BLOCKLIST], which is wildcard-free). */
    val PRESERVED_ENTRIES: List<String> = listOf("chrome://history", "chrome://settings/clearBrowserData", "view-source:*")

    /** Order-independent Chromium query tokens (no path wildcards) for Google media-search tabs. */
    val GOOGLE_SEARCH_TOKENS: List<String> = listOf(
        "google.com/search?udm=2", "google.com/search?tbm=isch", "google.com/search?udm=7",
        "google.com/search?udm=vids", "google.com/search?tbm=vid", "google.com/search?udm=39",
        "google.com/search?udm=short_vids"
    )

    val NSFW_AI_SEED_DOMAINS: List<String> = listOf(
        "spicychat.ai", "janitorai.com", "jani.com", "crushon.ai", "chub.ai",
        "candy.ai", "aidungeon.com", "f95zone.to", "nutaku.net"
    )

    /** Apps Script editor/portal (Chrome only; FocusLock's background HTTPS portal sync is unaffected). */
    val APPS_SCRIPT_DOMAINS: List<String> = listOf("script.google.com", "script.googleusercontent.com")

    val URL_BLOCKLIST: List<String> = GOOGLE_SEARCH_TOKENS + NSFW_AI_SEED_DOMAINS + APPS_SCRIPT_DOMAINS

    /** Chrome restart is required for IncognitoModeAvailability to apply. */
    fun toMap(existingBlocklistJson: String? = null): Map<String, Any> = mapOf(
        KEY_URL_BLOCKLIST to mergeBlocklistJson(existingBlocklistJson),
        KEY_SAFE_SEARCH to true,
        KEY_YOUTUBE_RESTRICT to 2,
        KEY_DEV_TOOLS to 2,
        KEY_INCOGNITO to 1,
        KEY_DOH_MODE to "off",
        KEY_BUILTIN_DNS_CLIENT to false
    )

    fun parseJsonStringArray(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(json).map { it.groupValues[1] }.toList()
    }

    /** Union of existing entries (kept first) and M20 entries, as a JSON array string. */
    fun mergeBlocklistJson(existingJson: String?): String {
        val merged = LinkedHashSet<String>(parseJsonStringArray(existingJson))
        merged.addAll(URL_BLOCKLIST)
        merged.addAll(PRESERVED_ENTRIES)
        val required = (URL_BLOCKLIST + PRESERVED_ENTRIES).toSet()
        // Cap guard: order is kept; surplus user-supplied entries are dropped from the end, required ones never.
        var optionalBudget = (MAX_BLOCKLIST_ENTRIES - required.size).coerceAtLeast(0)
        val capped = ArrayList<String>(minOf(merged.size, MAX_BLOCKLIST_ENTRIES))
        for (e in merged) {
            if (e in required) capped.add(e)
            else if (optionalBudget > 0) { capped.add(e); optionalBudget-- }
        }
        return capped.joinToString(prefix = "[", postfix = "]", separator = ",") { "\"$it\"" }
    }
}
