package com.focuslock.app.domain

import java.util.Locale

/** Immutable user-defined reusable App Group (e.g. Social, Games, Study). */
data class AppGroup(
    val id: String,
    val name: String,
    val packages: Set<String>
)

/**
 * Pure JVM math, validation, custom 1-minute time parsing, and corrupt-tolerant
 * wire codec for reusable [AppGroup] lists. Zero `android.*` dependencies.
 */
object AppGroupMath {

    const val MAX_GROUPS: Int = 24
    const val MAX_NAME_LENGTH: Int = 32
    const val MAX_PACKAGES_PER_GROUP: Int = 120
    const val MIN_MINUTE_OF_DAY: Int = 0
    const val MAX_MINUTE_OF_DAY: Int = 1439

    private const val RECORD_PREFIX = "ag1"
    private const val FIELD_SEP = "|"
    private const val PKG_SEP = ","
    private const val RECORD_SEP = "\n"

    val HARD_EXCLUDED_PACKAGES: Set<String> = setOf(
        "com.android.vending",
        "com.google.android.gms",
        "com.focuslock.app"
    )

    val QUICK_NAME_PRESETS: List<String> = listOf("Social", "Games", "Study")

    /**
     * Strips blank/malformed entries, Play Store, Play Services, and FocusLock's own
     * package, then returns a deterministic sorted set capped at [MAX_PACKAGES_PER_GROUP].
     */
    fun sanitizePackages(
        packages: Collection<String>,
        selfPackage: String = "com.focuslock.app"
    ): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val excluded = HashSet<String>(HARD_EXCLUDED_PACKAGES.size + 1).apply {
            addAll(HARD_EXCLUDED_PACKAGES)
            val self = selfPackage.trim()
            if (self.isNotEmpty()) add(self)
        }
        val cleaned = packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in excluded && isSafePackageToken(it) }
            .distinct()
            .sorted()
            .take(MAX_PACKAGES_PER_GROUP)
            .toCollection(LinkedHashSet())
        return cleaned
    }

    /** Normalizes a group name into a single-line safe label up to [MAX_NAME_LENGTH] chars. */
    fun normalizeName(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').replace('|', ' ')
            .trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH)

    /** Normalizes and validates an [AppGroup]; returns null if id or name is blank. */
    fun normalizeGroup(group: AppGroup, selfPackage: String = "com.focuslock.app"): AppGroup? {
        val safeId = group.id.trim()
        val safeName = normalizeName(group.name)
        if (safeId.isEmpty() || safeName.isEmpty()) return null
        return AppGroup(safeId, safeName, sanitizePackages(group.packages, selfPackage))
    }

    /**
     * Parses direct numeric `HH` (`00`..`23`) and `MM` (`00`..`59`) text fields into a
     * 1-minute-precision `minuteOfDay` (`0`..`1439`), falling back per component on blank/non-digits.
     */
    fun parseCustomTime(hourText: String, minuteText: String, fallbackMinuteOfDay: Int): Int {
        val safeFallback = fallbackMinuteOfDay.coerceIn(MIN_MINUTE_OF_DAY, MAX_MINUTE_OF_DAY)
        val fallbackH = safeFallback / 60
        val fallbackM = safeFallback % 60
        val hDigits = hourText.filter { it.isDigit() }
        val mDigits = minuteText.filter { it.isDigit() }
        val hour = if (hDigits.isEmpty()) fallbackH else (hDigits.toIntOrNull() ?: fallbackH).coerceIn(0, 23)
        val minute = if (mDigits.isEmpty()) fallbackM else (mDigits.toIntOrNull() ?: fallbackM).coerceIn(0, 59)
        return hour * 60 + minute
    }

    fun formatHour(minuteOfDay: Int): String =
        String.format(Locale.US, "%02d", minuteOfDay.coerceIn(MIN_MINUTE_OF_DAY, MAX_MINUTE_OF_DAY) / 60)

    fun formatMinute(minuteOfDay: Int): String =
        String.format(Locale.US, "%02d", minuteOfDay.coerceIn(MIN_MINUTE_OF_DAY, MAX_MINUTE_OF_DAY) % 60)

    /** Encodes a list of [AppGroup]s into a newline-delimited `ag1` payload. */
    fun encode(groups: List<AppGroup>, selfPackage: String = "com.focuslock.app"): String {
        if (groups.isEmpty()) return ""
        val seenIds = HashSet<String>()
        val lines = ArrayList<String>(groups.size.coerceAtMost(MAX_GROUPS))
        for (raw in groups) {
            if (lines.size >= MAX_GROUPS) break
            val normalized = normalizeGroup(raw, selfPackage) ?: continue
            if (!seenIds.add(normalized.id)) continue
            val pkgs = normalized.packages.joinToString(PKG_SEP)
            lines.add("$RECORD_PREFIX$FIELD_SEP${escapeField(normalized.id)}$FIELD_SEP${escapeField(normalized.name)}$FIELD_SEP$pkgs")
        }
        return lines.joinToString(RECORD_SEP)
    }

    /** Corrupt-tolerant decoder that skips malformed lines and enforces safety sanitization. */
    fun decode(raw: String?, selfPackage: String = "com.focuslock.app"): List<AppGroup> {
        if (raw.isNullOrBlank()) return emptyList()
        val seenIds = HashSet<String>()
        val result = ArrayList<AppGroup>()
        for (line in raw.lineSequence()) {
            if (result.size >= MAX_GROUPS) break
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parsed = parseLine(trimmed, selfPackage) ?: continue
            if (seenIds.add(parsed.id)) result.add(parsed)
        }
        return result
    }

    private fun parseLine(line: String, selfPackage: String): AppGroup? {
        val parts = line.split(FIELD_SEP)
        if (parts.size != 4 || parts[0] != RECORD_PREFIX) return null
        val id = unescapeField(parts[1]).trim()
        val name = normalizeName(unescapeField(parts[2]))
        if (id.isEmpty() || name.isEmpty()) return null
        val rawPkgs = if (parts[3].isBlank()) emptyList() else parts[3].split(PKG_SEP)
        return AppGroup(id = id, name = name, packages = sanitizePackages(rawPkgs, selfPackage))
    }

    private fun isSafePackageToken(pkg: String): Boolean =
        pkg.none { it.isWhitespace() || it == '|' || it == ',' }

    private fun escapeField(value: String): String =
        value.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A").replace("\r", "%0D")

    private fun unescapeField(raw: String): String =
        raw.replace("%0D", "\r").replace("%0A", "\n").replace("%7C", "|").replace("%25", "%")
}
