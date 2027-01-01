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
     * Upward-only external Quick Block merge (e.g. Dark-Room Guard 15m enforcement):
     * - Unions all currently active Quick Block packages with [packages].
     * - Sets expiry to `max(existingMaxExpiryMs, nowElapsedMs + clampedDuration)` (capped at 24h from `nowElapsedMs`)
     *   so an external trigger never shortens a longer active Quick Block session.
     */
    fun mergeExternalActivation(
        existingSessions: List<QuickBlockSession>,
        profileId: String,
        packages: Set<String>,
        nowElapsedMs: Long,
        requestedDurationMs: Long,
        source: QuickBlockSource
    ): List<QuickBlockSession> {
        val normalizedProfileId = profileId.trim()
        require(normalizedProfileId.isNotEmpty()) { "profileId must not be blank" }
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedNew = normalizePackages(packages)
        require(normalizedNew.isNotEmpty()) { "packages must not be empty" }

        val active = pruneExpired(existingSessions, nowElapsedMs)
        val clampedDuration = requestedDurationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val candidateEndsAt = safeAdd(nowElapsedMs, clampedDuration)
        val maxAllowedEndsAt = safeAdd(nowElapsedMs, MAX_DURATION_MS)

        if (active.isEmpty()) {
            return listOf(
                QuickBlockSession(
                    profileId = normalizedProfileId,
                    packages = normalizedNew,
                    startedAtElapsedMs = nowElapsedMs,
                    endsAtElapsedMs = minOf(candidateEndsAt, maxAllowedEndsAt),
                    source = source
                )
            )
        }

        val mergedPackages = LinkedHashSet<String>()
        var earliestStart = Long.MAX_VALUE
        var maxExistingEnd = 0L
        for (s in active) {
            mergedPackages.addAll(normalizePackages(s.packages))
            if (s.startedAtElapsedMs < earliestStart) earliestStart = s.startedAtElapsedMs
            if (s.endsAtElapsedMs > maxExistingEnd) maxExistingEnd = s.endsAtElapsedMs
        }
        mergedPackages.addAll(normalizedNew)

        val newEndsAt = minOf(maxOf(maxExistingEnd, candidateEndsAt), maxAllowedEndsAt)
        val baseStart = if (earliestStart == Long.MAX_VALUE) nowElapsedMs else earliestStart
        val newStartedAt = if (nowElapsedMs >= baseStart && newEndsAt - baseStart > MAX_DURATION_MS) {
            nowElapsedMs
        } else {
            baseStart
        }
        return listOf(
            QuickBlockSession(
                profileId = normalizedProfileId,
                packages = mergedPackages,
                startedAtElapsedMs = newStartedAt,
                endsAtElapsedMs = newEndsAt,
                source = source
            )
        )
    }

    /**
     * Strictly additive extension of an existing active Quick Block session:
     * computes `newEndMs = min(max(existingEndMs, nowElapsedMs) + addedDurationMs, nowElapsedMs + MAX_DURATION_MS)`
     * so remaining time is NEVER overwritten with `nowElapsedMs + addedDurationMs`.
     */
    fun extendActiveAdditive(
        existing: QuickBlockSession?,
        profileId: String,
        additionalPackages: Set<String>,
        nowElapsedMs: Long,
        addedDurationMs: Long,
        source: QuickBlockSource
    ): QuickBlockSession {
        val normalizedProfileId = profileId.trim()
        require(normalizedProfileId.isNotEmpty()) { "profileId must not be blank" }
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedAdded = normalizePackages(additionalPackages)
        val clampedAdd = addedDurationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val maxAllowedEndsAt = safeAdd(nowElapsedMs, MAX_DURATION_MS)

        if (existing != null && isActive(existing, nowElapsedMs)) {
            val mergedPackages = normalizePackages(existing.packages) + normalizedAdded
            require(mergedPackages.isNotEmpty()) { "packages must not be empty" }
            val baseEnd = maxOf(existing.endsAtElapsedMs, nowElapsedMs)
            val newEndsAt = minOf(safeAdd(baseEnd, clampedAdd), maxAllowedEndsAt)
            val newStartedAt = if (nowElapsedMs >= existing.startedAtElapsedMs && newEndsAt - existing.startedAtElapsedMs > MAX_DURATION_MS) {
                nowElapsedMs
            } else {
                existing.startedAtElapsedMs
            }
            return QuickBlockSession(
                profileId = existing.profileId.trim().ifEmpty { normalizedProfileId },
                packages = mergedPackages,
                startedAtElapsedMs = newStartedAt,
                endsAtElapsedMs = newEndsAt,
                source = source
            )
        }

        require(normalizedAdded.isNotEmpty()) { "packages must not be empty" }
        return QuickBlockSession(
            profileId = normalizedProfileId,
            packages = normalizedAdded,
            startedAtElapsedMs = nowElapsedMs,
            endsAtElapsedMs = minOf(safeAdd(nowElapsedMs, clampedAdd), maxAllowedEndsAt),
            source = source
        )
    }

    /**
     * Extends all currently active Quick Block sessions additively by [addedDurationMs]
     * (consolidating into a single active session covering the union of packages and
     * `min(maxExistingEndMs + addedDurationMs, nowElapsedMs + MAX_DURATION_MS)`).
     */
    fun extendSessionsAdditive(
        existingSessions: List<QuickBlockSession>,
        fallbackProfileId: String,
        additionalPackages: Set<String>,
        nowElapsedMs: Long,
        addedDurationMs: Long,
        source: QuickBlockSource
    ): List<QuickBlockSession> {
        val active = pruneExpired(existingSessions, nowElapsedMs)
        if (active.isEmpty()) {
            return listOf(
                extendActiveAdditive(null, fallbackProfileId, additionalPackages, nowElapsedMs, addedDurationMs, source)
            )
        }
        val mergedPackages = LinkedHashSet<String>()
        var earliestStart = Long.MAX_VALUE
        var maxExistingEnd = 0L
        for (s in active) {
            mergedPackages.addAll(normalizePackages(s.packages))
            if (s.startedAtElapsedMs < earliestStart) earliestStart = s.startedAtElapsedMs
            if (s.endsAtElapsedMs > maxExistingEnd) maxExistingEnd = s.endsAtElapsedMs
        }
        val syntheticExisting = QuickBlockSession(
            profileId = active.first().profileId.trim().ifEmpty { fallbackProfileId.trim() },
            packages = mergedPackages,
            startedAtElapsedMs = if (earliestStart == Long.MAX_VALUE) nowElapsedMs else earliestStart,
            endsAtElapsedMs = maxExistingEnd,
            source = active.first().source
        )
        return listOf(
            extendActiveAdditive(syntheticExisting, fallbackProfileId, additionalPackages, nowElapsedMs, addedDurationMs, source)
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

    fun encodeSessions(sessions: List<QuickBlockSession>): String =
        QuickBlockSessionCodec.encodeSessions(sessions, MAX_DURATION_MS)

    fun decodeSessions(raw: String?): List<QuickBlockSession> =
        QuickBlockSessionCodec.decodeSessions(raw, MAX_DURATION_MS)

    fun startOrMergePackages(existingEndTimes: Map<String, Long>, packages: Set<String>, nowElapsedMs: Long, durationMs: Long): Map<String, Long> =
        QuickBlockPerAppMath.startOrMergePackages(existingEndTimes, packages, nowElapsedMs, durationMs)

    fun extendPackage(existingEndTimes: Map<String, Long>, packageName: String, nowElapsedMs: Long, deltaMs: Long): Map<String, Long> =
        QuickBlockPerAppMath.extendPackage(existingEndTimes, packageName, nowElapsedMs, deltaMs)

    fun extendAllPackages(existingEndTimes: Map<String, Long>, nowElapsedMs: Long, deltaMs: Long, additionalPackages: Set<String> = emptySet()): Map<String, Long> =
        QuickBlockPerAppMath.extendAllPackages(existingEndTimes, nowElapsedMs, deltaMs, additionalPackages)

    fun partitionExpired(entries: Map<String, Long>, nowElapsedMs: Long): QuickBlockExpiryPartition =
        QuickBlockPerAppMath.partitionExpired(entries, nowElapsedMs)

    fun encodePerAppTimers(timers: Map<String, Long>): String =
        QuickBlockSessionCodec.encodePerAppTimers(timers)

    fun decodePerAppTimers(raw: String?): Map<String, Long> =
        QuickBlockSessionCodec.decodePerAppTimers(raw, MAX_DURATION_MS)

    private fun normalizePackages(packages: Set<String>): Set<String> =
        packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun safeAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
