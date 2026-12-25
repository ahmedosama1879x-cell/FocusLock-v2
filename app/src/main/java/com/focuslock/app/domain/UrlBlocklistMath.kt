package com.focuslock.app.domain

import java.util.Locale

data class UrlBlocklistValidationResult(
    val valid: Boolean,
    val normalized: String? = null,
    val errorMessage: String? = null
)

/**
 * Pure-JVM math for Core-Timer-locked Custom URL Blocklist & Adult-Game Hubs preset.
 * Zero `android.*` dependencies.
 */
object UrlBlocklistMath {

    const val DEFAULT_MAX_ENTRIES: Int = 500
    const val MAX_ENTRY_LENGTH: Int = 256

    val ADULT_GAME_HUB_DOMAINS: List<String> = listOf(
        "itch.io",
        "f95zone.to",
        "f95zone.com",
        "summertimesaga.com",
        "nutaku.net",
        "vndb.org",
        "lewdcorner.com",
        "adultgameson.com",
        "erogedownload.com",
        "kimochi.info",
        "gamesofdesire.com",
        "porngameshub.com",
        "dikgames.com"
    )

    private val PROTECTED_SAFETY_HOSTS: Set<String> = setOf("accounts.google.com", "gemini.google.com")
    private val PROTECTED_SAFETY_PREFIXES: List<String> = listOf("myaccount.google.com/security")
    private val PROTECTED_BARE_HOSTS: Set<String> = setOf("google.com", "myaccount.google.com")

    private val HOST_LABEL_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val TLD_LABEL_REGEX = Regex("^[a-z]{2,63}$|^xn--[a-z0-9-]{2,59}$")
    private val SCHEME_PREFIX_REGEX = Regex("^https?://", RegexOption.IGNORE_CASE)

    /**
     * Trims whitespace, strips leading `http://` / `https://` and trailing `/`, lowercases the host,
     * accepts valid domains (`itch.io`, `*.example.com`) and Chrome `URLBlocklist` path/query patterns
     * (`google.com/search*summertime*`), and rejects empty strings, wildcard-all (`*`), or protected
     * safety origins (`accounts.google.com`, `myaccount.google.com/security`, `gemini.google.com`).
     */
    fun normalizeAndValidateEntry(raw: String): UrlBlocklistValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return invalid("Enter a domain or Chrome URL pattern.")
        if (trimmed.length > MAX_ENTRY_LENGTH) return invalid("Pattern is too long (max $MAX_ENTRY_LENGTH chars).")
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
            return invalid("URL patterns cannot contain spaces or control characters.")
        }

        val withoutScheme = SCHEME_PREFIX_REGEX.replaceFirst(trimmed, "")
        if (withoutScheme.contains("://")) {
            return invalid("Unsupported URL scheme. Enter a domain or host/path pattern.")
        }

        val stripped = withoutScheme.trimEnd('/')
        if (stripped.isEmpty()) return invalid("Enter a valid domain or Chrome URL pattern.")
        if (stripped == "*" || stripped == "*.*" || stripped.startsWith("*/") || stripped.startsWith("*?")) {
            return invalid("Wildcard-all ('*') is blocked to prevent total browser lockout.")
        }

        val splitIndex = stripped.indexOfFirst { it == '/' || it == '?' }
        val rawHostPart = if (splitIndex >= 0) stripped.substring(0, splitIndex) else stripped
        val pathQueryPart = if (splitIndex >= 0) stripped.substring(splitIndex) else ""
        if (rawHostPart.isEmpty() || rawHostPart.contains('@')) {
            return invalid("Enter a valid host (e.g. itch.io or *.example.com).")
        }

        val hostLower = rawHostPart.lowercase(Locale.US)
        val colonIndex = hostLower.indexOf(':')
        val hostOnly: String
        val portSuffix: String
        if (colonIndex >= 0) {
            if (hostLower.indexOf(':', colonIndex + 1) >= 0) return invalid("Invalid host syntax.")
            hostOnly = hostLower.substring(0, colonIndex)
            val portNum = hostLower.substring(colonIndex + 1).toIntOrNull()
            if (portNum == null || portNum !in 1..65535) return invalid("Invalid port number in URL pattern.")
            portSuffix = ":$portNum"
        } else {
            hostOnly = hostLower
            portSuffix = ""
        }

        val hasWildcardSubdomain = hostOnly.startsWith("*.")
        val baseHost = if (hasWildcardSubdomain) hostOnly.removePrefix("*.") else hostOnly
        if (!isValidDomainHost(baseHost)) {
            return invalid("Invalid domain format. Use e.g. itch.io, *.example.com, or google.com/search*term*.")
        }

        val normalized = "$hostOnly$portSuffix$pathQueryPart"
        if (isProtectedSafetyOrigin(baseHost, hasWildcardSubdomain, pathQueryPart)) {
            return invalid("Protected safety origin cannot be blocked ($normalized).")
        }
        return UrlBlocklistValidationResult(valid = true, normalized = normalized)
    }

    /**
     * Upward-only Core-Timer lock gating for removing an existing custom blocklist entry:
     * removals are allowed ONLY when Core Timer is disarmed (or during Emergency Recovery).
     */
    fun canRemoveEntry(coreTimerArmed: Boolean, forceEmergencyClear: Boolean = false): Boolean =
        ResetTimerMath.evaluateCoreTimerLockedToggle(
            currentlyEnabled = true,
            requestedEnabled = false,
            coreTimerArmed = coreTimerArmed,
            forceEmergencyClear = forceEmergencyClear
        ) == CoreTimerToggleDecision.ALLOW

    /**
     * Upward-only Core-Timer lock gating for the Adult-Game Hubs preset toggle:
     * follows [ResetTimerMath.evaluateCoreTimerLockedToggle] (turning ON is always allowed;
     * turning OFF an already-ON preset is rejected while Core Timer is armed).
     */
    fun canTogglePreset(
        currentEnabled: Boolean,
        targetEnabled: Boolean,
        coreTimerArmed: Boolean,
        forceEmergencyClear: Boolean = false
    ): Boolean = ResetTimerMath.evaluateCoreTimerLockedToggle(
        currentlyEnabled = currentEnabled,
        requestedEnabled = targetEnabled,
        coreTimerArmed = coreTimerArmed,
        forceEmergencyClear = forceEmergencyClear
    ) == CoreTimerToggleDecision.ALLOW

    /**
     * Merges History Accountability URLs + Adult-Game Hubs preset (if enabled) + user custom entries
     * into a deduplicated Chrome `URLBlocklist`, preserving all [historyEntries] first and never
     * overwriting History Accountability rules.
     */
    fun mergeEffectiveUrlBlocklist(
        historyEntries: List<String>,
        presetEnabled: Boolean,
        customEntries: List<String>,
        maxEntries: Int = DEFAULT_MAX_ENTRIES
    ): List<String> {
        val cap = maxEntries.coerceAtLeast(0)
        if (cap == 0) return emptyList()

        val result = ArrayList<String>(cap.coerceAtMost(256))
        val seenLower = HashSet<String>(cap.coerceAtMost(256))
        fun appendIfUnique(entry: String) {
            if (result.size >= cap) return
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) return
            if (seenLower.add(trimmed.lowercase(Locale.US))) result.add(trimmed)
        }

        for (entry in historyEntries) appendIfUnique(entry)
        if (presetEnabled) {
            for (domain in ADULT_GAME_HUB_DOMAINS) appendIfUnique(domain)
        }
        for (rawCustom in customEntries) {
            val normalized = normalizeAndValidateEntry(rawCustom).normalized ?: continue
            appendIfUnique(normalized)
        }
        return result
    }

    private fun invalid(message: String) = UrlBlocklistValidationResult(valid = false, errorMessage = message)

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

    private fun isProtectedSafetyOrigin(
        baseHost: String,
        hasWildcardSubdomain: Boolean,
        pathQueryPart: String
    ): Boolean {
        if (baseHost in PROTECTED_SAFETY_HOSTS || PROTECTED_SAFETY_HOSTS.any { baseHost.endsWith(".$it") }) {
            return true
        }
        val normalizedLower = (baseHost + pathQueryPart).lowercase(Locale.US)
        for (prefix in PROTECTED_SAFETY_PREFIXES) {
            if (normalizedLower == prefix ||
                normalizedLower.startsWith("$prefix/") ||
                normalizedLower.startsWith("$prefix?") ||
                normalizedLower.startsWith("$prefix*")
            ) {
                return true
            }
        }
        if (baseHost in PROTECTED_BARE_HOSTS &&
            (hasWildcardSubdomain || pathQueryPart.isEmpty() || pathQueryPart == "/*" || pathQueryPart == "*")
        ) {
            return true
        }
        return false
    }
}
