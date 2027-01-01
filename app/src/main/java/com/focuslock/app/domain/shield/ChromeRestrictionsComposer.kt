package com.focuslock.app.domain.shield

import com.focuslock.app.domain.UrlBlocklistMath
import java.util.Locale

/**
 * Pure-JVM single source of truth that composes `com.android.chrome` managed restrictions
 * dynamically across Piece 1 (Chrome Policies Lock) and Piece 2 (Website Blocks Lock:
 * Permanent Website Blocks + Temporary Site QuickBlock) without overwriting sibling pieces.
 *
 * Zero `android.*` dependencies; zero Java 21 SequencedCollection APIs.
 */
object ChromeRestrictionsComposer {
    const val CHROME_PACKAGE = "com.android.chrome"
    const val KEY_URL_BLOCKLIST = "URLBlocklist"
    const val MAX_BLOCKLIST_ENTRIES = 1_000
    const val PROXY_DIRECT_JSON = "{\"ProxyMode\":\"direct\"}"

    const val LOCK_KEY_CHROME_POLICIES = "chrome_policies_lock"
    const val LOCK_KEY_WEBSITE_BLOCKS = "website_blocks_lock"
    const val LOCK_KEY_EXPLICIT_SEARCH = "explicit_search_lock"

    /** Verified working Android Chrome 159 managed policies emitted when Piece 1 is ON. */
    val PIECE_1_POLICIES: Map<String, Any> = linkedMapOf(
        "IncognitoModeAvailability" to 1,
        "BrowserSignin" to 2,
        "DownloadRestrictions" to 4,
        "ForceGoogleSafeSearch" to true,
        "ForceYouTubeRestrict" to 2,
        "DeveloperToolsAvailability" to 2,
        "DnsOverHttpsMode" to "off",
        "BuiltInDnsClientEnabled" to false,
        "ProxySettings" to PROXY_DIRECT_JSON,
        "DefaultSearchProviderEnabled" to true,
        "SafeSitesFilterBehavior" to 1,
        "SafeBrowsingProtectionLevel" to 1,
        "NTPContentSuggestionsEnabled" to false,
        "SearchSuggestEnabled" to false,
        "TranslateEnabled" to false
    )

    /** Exact set of Piece 1 keys managed by FocusLock (cleared cleanly when Piece 1 turns OFF). */
    val MANAGED_POLICY_KEYS: Set<String> = PIECE_1_POLICIES.keys

    /** Dead / Android-ignored Chrome 159 keys that must never be emitted. */
    val FORBIDDEN_KEYS: Set<String> = ChromeManagedPolicySpec.FORBIDDEN_KEYS

    /** Core accountability & bypass URLs included in `URLBlocklist` whenever Piece 1 is ON. */
    val CORE_BYPASS_URLS: List<String> = listOf(
        "myactivity.google.com",
        "chrome://history",
        "play.google.com",
        "chrome://settings/clearBrowserData",
        "view-source:*",
        "script.google.com",
        "script.googleusercontent.com"
    )

    private val PROTECTED_SAFETY_DOMAINS: Set<String> = setOf(
        "accounts.google.com",
        "gemini.google.com",
        "myaccount.google.com",
        "google.com"
    )

    private val HTTP_SCHEME_REGEX = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val ANY_SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val HOST_LABEL_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val TLD_LABEL_REGEX = Regex("^[a-z]{2,63}$|^xn--[a-z0-9-]{2,59}$")

    data class Input(
        val chromePoliciesArmed: Boolean = false,
        val permanentBlocksEnabled: Boolean = false,
        val adultGameHubsEnabled: Boolean = false,
        val permanentDomains: List<String> = emptyList(),
        val quickBlockEntries: Map<String, Long> = emptyMap(),
        val nowMs: Long = 0L,
        val maxBlocklistEntries: Int = MAX_BLOCKLIST_ENTRIES,
        val proxyTranslateBypassEnabled: Boolean = false,
        val aiAdultHubsEnabled: Boolean = false
    )

    data class ComposedRestrictions(
        val policies: Map<String, Any>,
        val urlBlocklistEntries: List<String>,
        val urlBlocklistJson: String?,
        val activeQuickBlockDomains: List<String>
    ) {
        val hasAnyRestrictions: Boolean
            get() = policies.isNotEmpty() || urlBlocklistJson != null
    }

    /**
     * Composes Chrome's managed restrictions map and `URLBlocklist` JSON array string.
     * Priority order for `URLBlocklist` (strictly capped at `<= 1,000`):
     * 1. Piece 1 bypass URLs (when `chromePoliciesArmed == true`)
     * 2. Active non-expired Temporary Site QuickBlock domains (`endEpochMs > nowMs`)
     * 3. Custom permanent domains (when `permanentBlocksEnabled == true`)
     * 4. Enabled preset packs (Adult-Game Hubs, Proxy/Translate Bypass, AI Adult Hubs)
     */
    fun compose(input: Input): ComposedRestrictions {
        val cap = input.maxBlocklistEntries.coerceIn(0, MAX_BLOCKLIST_ENTRIES)
        val activeQuickBlocks = SiteQuickBlockMath.activeDomains(input.quickBlockEntries, input.nowMs)
        val merged = ArrayList<String>(minOf(cap, 64))
        val seenLower = HashSet<String>(minOf(cap, 64))

        fun appendUnique(raw: String) {
            if (merged.size >= cap) return
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return
            if (seenLower.add(trimmed.lowercase(Locale.US))) {
                merged.add(trimmed)
            }
        }

        if (input.chromePoliciesArmed) {
            for (url in CORE_BYPASS_URLS) appendUnique(url)
        }
        for (domain in activeQuickBlocks) {
            appendUnique(domain)
        }
        if (input.permanentBlocksEnabled) {
            for (entry in input.permanentDomains) {
                val normalized = UrlBlocklistMath.normalizeAndValidateEntry(entry).normalized ?: continue
                appendUnique(normalized)
            }
            if (input.adultGameHubsEnabled) {
                for (hub in UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS) appendUnique(hub)
            }
            if (input.proxyTranslateBypassEnabled) {
                for (d in ShieldPresetPacks.PROXY_TRANSLATE_BYPASS_DOMAINS) appendUnique(d)
            }
            if (input.aiAdultHubsEnabled) {
                for (d in ShieldPresetPacks.AI_ADULT_HUB_DOMAINS) appendUnique(d)
            }
        }

        val policies = LinkedHashMap<String, Any>()
        if (input.chromePoliciesArmed) {
            policies.putAll(PIECE_1_POLICIES)
        }
        val blocklistJson = if (merged.isEmpty()) null else encodeJsonStringArray(merged)
        if (blocklistJson != null) {
            policies[KEY_URL_BLOCKLIST] = blocklistJson
        }
        return ComposedRestrictions(
            policies = policies,
            urlBlocklistEntries = merged,
            urlBlocklistJson = blocklistJson,
            activeQuickBlockDomains = activeQuickBlocks
        )
    }

    /**
     * Extracts and normalizes a domain from a pasted URL or raw hostname
     * (e.g., `https://www.example.com:443/path?q=1` -> `example.com`).
     * Returns `null` for blank, malformed, or non-HTTP(S) scheme strings.
     */
    fun extractRootDomain(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.length > 2_048) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null

        val withoutScheme = if (HTTP_SCHEME_REGEX.containsMatchIn(trimmed)) {
            HTTP_SCHEME_REGEX.replaceFirst(trimmed, "")
        } else if (ANY_SCHEME_REGEX.containsMatchIn(trimmed)) {
            return null
        } else {
            trimmed
        }

        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@')) return null

        val hostOnly = stripValidatedPort(authority) ?: return null
        val lower = hostOnly.lowercase(Locale.US).removeSuffix(".")
        if (lower.isEmpty() || lower.length > 253) return null

        val labels = lower.split('.')
        val normalized = if (labels.size >= 3 && labels[0] == "www") {
            lower.removePrefix("www.")
        } else {
            lower
        }
        return if (isValidDomainHost(normalized)) normalized else null
    }

    /** Returns true if blocking [domain] would break essential Google sign-in or Gemini access. */
    fun isProtectedSafetyDomain(domain: String): Boolean {
        val lower = domain.trim().lowercase(Locale.US)
        if (lower in PROTECTED_SAFETY_DOMAINS) return true
        return lower.endsWith(".accounts.google.com") || lower.endsWith(".gemini.google.com")
    }

    fun encodeJsonStringArray(entries: List<String>): String {
        val sb = StringBuilder(entries.size * 24 + 2)
        sb.append('[')
        for (i in entries.indices) {
            if (i > 0) sb.append(',')
            sb.append('"')
            val s = entries[i]
            for (c in s) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    else -> sb.append(c)
                }
            }
            sb.append('"')
        }
        sb.append(']')
        return sb.toString()
    }

    fun parseJsonStringArray(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(json)
            .map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }
            .toList()
    }

    private fun stripValidatedPort(authority: String): String? {
        val colonIdx = authority.indexOf(':')
        if (colonIdx < 0) return authority
        if (authority.indexOf(':', colonIdx + 1) >= 0) return null
        val portNum = authority.substring(colonIdx + 1).toIntOrNull() ?: return null
        if (portNum !in 1..65535) return null
        return authority.substring(0, colonIdx)
    }

    private fun isValidDomainHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (host.startsWith('.') || host.endsWith('.') || host.contains("..") || host.contains('*')) return false
        val labels = host.split('.')
        if (labels.size < 2) return false
        for (label in labels) {
            if (!HOST_LABEL_REGEX.matches(label)) return false
        }
        return TLD_LABEL_REGEX.matches(labels.last())
    }
}
