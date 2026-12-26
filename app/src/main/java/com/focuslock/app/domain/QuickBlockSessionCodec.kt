package com.focuslock.app.domain

/**
 * Internal deterministic newline-delimited wire codec for [QuickBlockSession] records:
 * `profileId|pkg1,pkg2|startedAtElapsedMs|endsAtElapsedMs|source` (zero `android.*` dependencies).
 */
internal object QuickBlockSessionCodec {

    private const val FIELD_SEPARATOR = "|"
    private const val PACKAGE_SEPARATOR = ","
    private const val RECORD_SEPARATOR = "\n"

    fun encodeSessions(sessions: List<QuickBlockSession>, maxDurationMs: Long): String {
        if (sessions.isEmpty()) return ""
        return sessions
            .asSequence()
            .mapNotNull { session ->
                val pkgs = normalizePackages(session.packages).sorted()
                if (session.profileId.isBlank() || pkgs.isEmpty()) return@mapNotNull null
                if (session.startedAtElapsedMs < 0L || session.endsAtElapsedMs <= session.startedAtElapsedMs) {
                    return@mapNotNull null
                }
                val cappedEndsAt = clampEndsAt(session.startedAtElapsedMs, session.endsAtElapsedMs, maxDurationMs)
                val encodedId = escapeToken(session.profileId)
                val encodedPkgs = pkgs.joinToString(PACKAGE_SEPARATOR) { escapeToken(it) }
                "$encodedId$FIELD_SEPARATOR$encodedPkgs$FIELD_SEPARATOR${session.startedAtElapsedMs}$FIELD_SEPARATOR$cappedEndsAt$FIELD_SEPARATOR${session.source.name}"
            }
            .joinToString(RECORD_SEPARATOR)
    }

    fun decodeSessions(raw: String?, maxDurationMs: Long): List<QuickBlockSession> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<QuickBlockSession>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            parseLine(trimmed, maxDurationMs)?.let(result::add)
        }
        return result
    }

    private fun parseLine(line: String, maxDurationMs: Long): QuickBlockSession? {
        val parts = line.split(FIELD_SEPARATOR)
        if (parts.size != 5) return null
        val profileId = unescapeToken(parts[0])
        if (profileId.isBlank()) return null

        val rawPackages = parts[1]
        if (rawPackages.isBlank()) return null
        val packages = rawPackages
            .split(PACKAGE_SEPARATOR)
            .asSequence()
            .map { unescapeToken(it).trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (packages.isEmpty()) return null

        val startedAt = parts[2].trim().toLongOrNull() ?: return null
        val rawEndsAt = parts[3].trim().toLongOrNull() ?: return null
        if (startedAt < 0L || rawEndsAt <= startedAt) return null

        val source = try {
            QuickBlockSource.valueOf(parts[4].trim())
        } catch (_: IllegalArgumentException) {
            return null
        }
        return QuickBlockSession(
            profileId = profileId,
            packages = packages,
            startedAtElapsedMs = startedAt,
            endsAtElapsedMs = clampEndsAt(startedAt, rawEndsAt, maxDurationMs),
            source = source
        )
    }

    private fun normalizePackages(packages: Set<String>): Set<String> =
        packages.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun clampEndsAt(startedAtElapsedMs: Long, endsAtElapsedMs: Long, maxDurationMs: Long): Long {
        val maxAllowed = if (Long.MAX_VALUE - startedAtElapsedMs < maxDurationMs) Long.MAX_VALUE else startedAtElapsedMs + maxDurationMs
        return minOf(endsAtElapsedMs, maxAllowed)
    }

    private fun escapeToken(token: String): String =
        token.replace("%", "%25")
            .replace("|", "%7C")
            .replace(",", "%2C")
            .replace("\n", "%0A")
            .replace("\r", "%0D")

    private fun unescapeToken(raw: String): String =
        raw.replace("%0D", "\r")
            .replace("%0A", "\n")
            .replace("%2C", ",")
            .replace("%7C", "|")
            .replace("%25", "%")
}
