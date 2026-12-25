package com.focuslock.app.domain

import java.util.Locale

data class UrlBlocklistValidationResult(
    val isValid: Boolean,
    val normalized: String? = null,
    val errorMessage: String? = null
)

/**
 * Pure-JVM domain math for Core-Timer-locked Custom URL Blocklist and Adult-Game Hubs Preset
 * (zero android.* dependencies).
 */
object UrlBlocklistMath {

    const val DEFAULT_MAX_ENTRIES: Int = 500
    private const val MAX_ENTRY_LENGTH: Int = 512
    private const val MAX_HOST_LENGTH: Int = 253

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

    val PROTECTED_SAFETY_ORIGINS: Set<String> = setOf(
        "accounts.google.com",
        "myaccount.google.com/security",
        "gemini.google.com"
    )

    private val DNS_LABEL_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val TLD_REGEX = Regex("^([a-z]{2,63}|xn--[a-z0-9-]{2,59})$")
    private val WILDCARD_ALL_TOKENS = setOf(
        "*", "*/*", "*.*", ".*", "*://*", "*://*/*",
        "http://*", "https://*", "http://*/*", "https://*/*"
    )

    /**
     * Normalizes and validates a Chrome `URLBlocklist` domain or path/query pattern.
     * Rejects empty/blank strings, wildcard-all (`*`), malformed hosts, and protected safety origins.
     */
    fun normalizeAndValidateEntry(raw: String): UrlBlocklistValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return invalid("Enter a domain or URL pattern.")
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return invalid("Entry cannot contain spaces or control characters.")
        }

        val schemeStripped = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> trimmed
        }
        val cleaned = schemeStripped.trimEnd('/')
        if (cleaned.isEmpty()) return invalid("Enter a domain or URL pattern.")
        if (cleaned.length > MAX_ENTRY_LENGTH) return invalid("Entry exceeds $MAX_ENTRY_LENGTH characters.")
        if (trimmed.lowercase(Locale.US) in WILDCARD_ALL_TOKENS || cleaned.lowercase(Locale.US) in WILDCARD_ALL_TOKENS) {
            return invalid("Wildcard-all (*) is not allowed.")
        }

        val splitIdx = cleaned.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val hostPortRaw = if (splitIdx >= 0) cleaned.substring(0, splitIdx) else cleaned
        val suffixRaw = if (splitIdx >= 0) cleaned.substring(splitIdx) else ""
        if (hostPortRaw.isEmpty()) return invalid("Domain host is required.")
        if (hostPortRaw.contains("://")) return invalid("Only domain or http(s) URL patterns are allowed.")

        val hostLowerFull = hostPortRaw.lowercase(Locale.US)
        val colonIdx = hostLowerFull.indexOf(':')
        val hostOnly = if (colonIdx >= 0) {
            val portPart = hostLowerFull.substring(colonIdx + 1)
            val portNum = portPart.toIntOrNull()
            if (portPart != "*" && (portNum == null || portNum !in 1..65535)) {
                return invalid("Invalid host or port in '$raw'.")
            }
            hostLowerFull.substring(0, colonIdx)
        } else {
            hostLowerFull
        }

        if (!isValidHostOrWildcardDomain(hostOnly)) return invalid("Invalid domain format: '$hostOnly'.")

        val normalized = hostLowerFull + suffixRaw
        if (isProtectedSafetyOrigin(hostOnly, suffixRaw)) {
            return invalid("Protected safety origin cannot be blocked ($normalized).")
        }
        return UrlBlocklistValidationResult(isValid = true, normalized = normalized)
    }

    /** Upward-only Core Timer removal rule: removing custom entries is allowed only when disarmed. */
    fun canRemoveEntry(coreTimerArmed: Boolean): Boolean =
        ResetTimerMath.evaluateCoreTimerLockedToggle(
            currentlyEnabled = true,
            requestedEnabled = false,
            coreTimerArmed = coreTimerArmed
        ) == CoreTimerToggleDecision.ALLOW

    /** Upward-only Core Timer preset toggle rule: turning ON is always allowed; turning OFF while armed is rejected. */
    fun canTogglePreset(
        currentEnabled: Boolean,
        targetEnabled: Boolean,
        coreTimerArmed: Boolean
    ): Boolean = ResetTimerMath.evaluateCoreTimerLockedToggle(
        currentlyEnabled = currentEnabled,
        requestedEnabled = targetEnabled,
        coreTimerArmed = coreTimerArmed
    ) == CoreTimerToggleDecision.ALLOW

    /**
     * Merges History Accountability rules, optional Adult-Game Hubs preset domains, and user custom
     * entries into a deduplicated (case-insensitive) Chrome `URLBlocklist` list without dropping
     * existing History Accountability rules.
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

        fun addUnique(entry: String) {
            if (result.size >= cap) return
            if (seenLower.add(entry.lowercase(Locale.US))) result.add(entry)
        }

        for (raw in historyEntries) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.lowercase(Locale.US) in PROTECTED_SAFETY_ORIGINS) continue
            addUnique(trimmed)
        }
        if (presetEnabled) {
            for (domain in ADULT_GAME_HUB_DOMAINS) addUnique(domain)
        }
        for (raw in customEntries) {
            if (result.size >= cap) break
            val validated = normalizeAndValidateEntry(raw)
            if (validated.isValid && !validated.normalized.isNullOrEmpty()) addUnique(validated.normalized)
        }
        return result
    }

    private fun invalid(message: String) = UrlBlocklistValidationResult(false, null, message)

    private fun isValidHostOrWildcardDomain(hostOnly: String): Boolean {
        if (hostOnly.isEmpty() || hostOnly.length > MAX_HOST_LENGTH) return false
        val domainPart = if (hostOnly.startsWith("*.")) hostOnly.substring(2) else hostOnly
        if (domainPart.isEmpty() || !domainPart.contains('.') || domainPart.startsWith('.') || domainPart.endsWith('.')) {
            return false
        }
        val labels = domainPart.split('.')
        return labels.size >= 2 &&
            labels.all { DNS_LABEL_REGEX.matches(it) } &&
            TLD_REGEX.matches(labels.last())
    }

    private fun isProtectedSafetyOrigin(hostOnly: String, suffixRaw: String): Boolean {
        val suffixLower = suffixRaw.lowercase(Locale.US)
        val baseHost = if (hostOnly.startsWith("*.")) hostOnly.substring(2) else hostOnly
        if (baseHost == "accounts.google.com" || baseHost == "gemini.google.com") return true
        if (hostOnly == "*.google.com" && (suffixLower.isEmpty() || suffixLower == "/*")) return true
        if (baseHost == "myaccount.google.com") {
            return suffixLower.isEmpty() ||
                suffixLower == "/*" ||
                suffixLower == "/security" ||
                suffixLower.startsWith("/security/") ||
                suffixLower.startsWith("/security?") ||
                suffixLower.startsWith("/security#") ||
                suffixLower.startsWith("/security*")
        }
        return false
    }
}
