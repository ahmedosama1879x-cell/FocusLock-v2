package com.focuslock.app.domain

enum class QuickBlockSource {
    MANUAL,
    DARK_ROOM_GUARD,
    RESET_TIMER
}

data class QuickBlockProfile(
    val id: String,
    val label: String,
    val packages: Set<String>,
    val defaultDurationMs: Long,
    val cueLabel: String? = null
) {
    companion object {
        val DEFAULT_LOOPHOLE_PROFILE = QuickBlockProfile(
            id = "chrome_notebook",
            label = "Browser + Notebook",
            packages = setOf(
                "com.android.chrome",
                "com.google.android.apps.labs.language.tailwind"
            ),
            defaultDurationMs = 30L * 60L * 1_000L,
            cueLabel = "Dim room / urge cue"
        )
    }
}

data class QuickBlockSession(
    val profileId: String,
    val packages: Set<String>,
    val startedAtElapsedMs: Long,
    val endsAtElapsedMs: Long,
    val source: QuickBlockSource
)

/**
 * Pure JVM Quick Block math, profiles, and deterministic session codec
 * (no android.* or org.json dependencies).
 */
object QuickBlockEngine {

    const val MIN_DURATION_MS: Long = 30_000L
    const val MAX_DURATION_MS: Long = 24L * 60L * 60L * 1_000L

    val DEFAULT_LOOPHOLE_PROFILE: QuickBlockProfile = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE

    private const val FIELD_SEPARATOR = "|"
    private const val PACKAGE_SEPARATOR = ","
    private const val RECORD_SEPARATOR = "\n"

    /**
     * Starts a new Quick Block session or extends an existing one.
     *
     * Invariants:
     * - Strictly extend-only (one-way ratchet): never shortens an active or regressive
     *   session's [QuickBlockSession.endsAtElapsedMs] and never drops already-locked packages.
     * - Clamps requested duration to [MIN_DURATION_MS]..[MAX_DURATION_MS].
     * - Rejects blank [profileId], empty [packages], and negative [nowElapsedMs].
     */
    fun startOrExtend(
        existing: QuickBlockSession?,
        profileId: String,
        packages: Set<String>,
        nowElapsedMs: Long,
        requestedDurationMs: Long,
        source: QuickBlockSource
    ): QuickBlockSession {
        val normalizedProfileId = profileId.trim()
        require(normalizedProfileId.isNotEmpty()) { "profileId must not be blank" }
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }

        val normalizedPackages = normalizePackages(packages)
        require(normalizedPackages.isNotEmpty()) { "packages must not be empty" }

        val clampedDuration = requestedDurationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val candidateEndsAt = safeAdd(nowElapsedMs, clampedDuration)

        if (existing != null &&
            existing.startedAtElapsedMs >= 0L &&
            existing.endsAtElapsedMs > existing.startedAtElapsedMs &&
            nowElapsedMs < existing.endsAtElapsedMs
        ) {
            val existingPackages = normalizePackages(existing.packages)
            val mergedPackages = existingPackages + normalizedPackages
            val newEndsAt = maxOf(existing.endsAtElapsedMs, candidateEndsAt)
            val newStartedAt = if (
                nowElapsedMs >= existing.startedAtElapsedMs &&
                newEndsAt - existing.startedAtElapsedMs > MAX_DURATION_MS
            ) {
                nowElapsedMs
            } else {
                existing.startedAtElapsedMs
            }
            return QuickBlockSession(
                profileId = normalizedProfileId,
                packages = mergedPackages,
                startedAtElapsedMs = newStartedAt,
                endsAtElapsedMs = newEndsAt,
                source = source
            )
        }

        return QuickBlockSession(
            profileId = normalizedProfileId,
            packages = normalizedPackages,
            startedAtElapsedMs = nowElapsedMs,
            endsAtElapsedMs = candidateEndsAt,
            source = source
        )
    }

    /**
     * Returns true iff [session] is non-null, well-formed, and [nowElapsedMs] is within
     * `[session.startedAtElapsedMs, session.endsAtElapsedMs)`.
     * Regressive timestamps (`nowElapsedMs < session.startedAtElapsedMs`) return false
     * so an expired session cannot be re-opened after a monotonic clock reset.
     */
    fun isActive(session: QuickBlockSession?, nowElapsedMs: Long): Boolean {
        if (session == null || nowElapsedMs < 0L) return false
        if (session.startedAtElapsedMs < 0L || session.endsAtElapsedMs <= session.startedAtElapsedMs) {
            return false
        }
        return nowElapsedMs >= session.startedAtElapsedMs && nowElapsedMs < session.endsAtElapsedMs
    }

    /**
     * Remaining duration in milliseconds, clamped to `>= 0L` (and `<= MAX_DURATION_MS`).
     */
    fun remainingMs(session: QuickBlockSession?, nowElapsedMs: Long): Long {
        if (!isActive(session, nowElapsedMs)) return 0L
        val active = session ?: return 0L
        return (active.endsAtElapsedMs - nowElapsedMs).coerceIn(0L, MAX_DURATION_MS)
    }

    /**
     * Union of packages across all currently active sessions at [nowElapsedMs].
     */
    fun activePackages(sessions: List<QuickBlockSession>, nowElapsedMs: Long): Set<String> {
        if (sessions.isEmpty()) return emptySet()
        val result = LinkedHashSet<String>()
        for (session in sessions) {
            if (isActive(session, nowElapsedMs)) {
                result.addAll(normalizePackages(session.packages))
            }
        }
        return result
    }

    /**
     * Filters [sessions] to only those active at [nowElapsedMs].
     */
    fun pruneExpired(
        sessions: List<QuickBlockSession>,
        nowElapsedMs: Long
    ): List<QuickBlockSession> = sessions.filter { isActive(it, nowElapsedMs) }

    /**
     * Deterministic newline-delimited serializer:
     * `profileId|pkg1,pkg2|startedAtElapsedMs|endsAtElapsedMs|source`
     */
    fun encodeSessions(sessions: List<QuickBlockSession>): String {
        if (sessions.isEmpty()) return ""
        return sessions
            .asSequence()
            .mapNotNull { session ->
                val pkgs = normalizePackages(session.packages).sorted()
                if (session.profileId.isBlank() || pkgs.isEmpty()) return@mapNotNull null
                if (session.startedAtElapsedMs < 0L || session.endsAtElapsedMs <= session.startedAtElapsedMs) {
                    return@mapNotNull null
                }
                val cappedEndsAt = clampEndsAt(session.startedAtElapsedMs, session.endsAtElapsedMs)
                val encodedId = escapeToken(session.profileId)
                val encodedPkgs = pkgs.joinToString(PACKAGE_SEPARATOR) { escapeToken(it) }
                "$encodedId$FIELD_SEPARATOR$encodedPkgs$FIELD_SEPARATOR${session.startedAtElapsedMs}$FIELD_SEPARATOR$cappedEndsAt$FIELD_SEPARATOR${session.source.name}"
            }
            .joinToString(RECORD_SEPARATOR)
    }

    /**
     * Safe deserializer that skips malformed/corrupted lines without throwing and
     * enforces [MAX_DURATION_MS] so corrupt state can never brick a package forever.
     */
    fun decodeSessions(raw: String?): List<QuickBlockSession> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<QuickBlockSession>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            parseLine(trimmed)?.let(result::add)
        }
        return result
    }

    private fun parseLine(line: String): QuickBlockSession? {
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

        val cappedEndsAt = clampEndsAt(startedAt, rawEndsAt)
        return QuickBlockSession(
            profileId = profileId,
            packages = packages,
            startedAtElapsedMs = startedAt,
            endsAtElapsedMs = cappedEndsAt,
            source = source
        )
    }

    private fun normalizePackages(packages: Set<String>): Set<String> =
        packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun clampEndsAt(startedAtElapsedMs: Long, endsAtElapsedMs: Long): Long {
        val maxAllowed = safeAdd(startedAtElapsedMs, MAX_DURATION_MS)
        return minOf(endsAtElapsedMs, maxAllowed)
    }

    private fun safeAdd(a: Long, b: Long): Long {
        return if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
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
