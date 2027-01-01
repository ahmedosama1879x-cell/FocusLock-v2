package com.focuslock.app.domain

/**
 * Result of partitioning per-package Quick Block timers at a given monotonic timestamp [nowElapsedMs].
 */
data class QuickBlockExpiryPartition(
    val expiredPackages: Set<String>,
    val remainingEntries: Map<String, Long>,
    val nextAlarmAtMs: Long?
)

/**
 * Pure JVM per-app Quick Block timer math (zero `android.*` dependencies).
 *
 * Each actively blocked package owns its own independent `endTimeMs` (monotonic elapsedRealtime):
 * - Adding/starting packages sets `nowMs + durationMs` for new apps and ratchets upward only via
 *   `max(existingEndMs, nowMs + durationMs)` for already-active apps without touching other apps.
 * - Extending a single package adds `deltaMs` strictly onto that package's `endTimeMs` (capped at 24h).
 * - Global additive extend adds `deltaMs` independently onto each active package's own `endTimeMs`.
 * - Staggered expiry partitions expired packages (`endTimeMs <= nowMs`) from remaining entries and
 *   computes `nextAlarmAtMs = remainingEntries.values.minOrNull()`.
 */
object QuickBlockPerAppMath {

    /**
     * Starts or ratchets upward-only per-package timers in [existingEndTimes] for [packages].
     * Unmentioned active packages keep their existing `endTimeMs` completely untouched.
     */
    fun startOrMergePackages(
        existingEndTimes: Map<String, Long>,
        packages: Set<String>,
        nowElapsedMs: Long,
        durationMs: Long
    ): Map<String, Long> {
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedNew = normalizePackages(packages)
        require(normalizedNew.isNotEmpty()) { "packages must not be empty" }

        val clampedDuration = durationMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)
        val candidateEnd = minOf(safeAdd(nowElapsedMs, clampedDuration), maxAllowedEnd)

        val result = activeEntriesOnly(existingEndTimes, nowElapsedMs)
        for (pkg in normalizedNew) {
            val existingEnd = result[pkg]
            result[pkg] = if (existingEnd != null) {
                minOf(maxOf(existingEnd, candidateEnd), maxAllowedEnd)
            } else {
                candidateEnd
            }
        }
        return result
    }

    /**
     * Additively extends [packageName]'s individual `endTimeMs` by [deltaMs] (clamped to `now + 24h`)
     * without modifying any other active package's timer.
     */
    fun extendPackage(
        existingEndTimes: Map<String, Long>,
        packageName: String,
        nowElapsedMs: Long,
        deltaMs: Long
    ): Map<String, Long> {
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val pkg = packageName.trim()
        require(pkg.isNotEmpty()) { "packageName must not be blank" }

        val clampedDelta = deltaMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)

        val result = activeEntriesOnly(existingEndTimes, nowElapsedMs)
        val baseEnd = result[pkg] ?: nowElapsedMs
        result[pkg] = minOf(safeAdd(baseEnd, clampedDelta), maxAllowedEnd)
        return result
    }

    /**
     * Additively extends EVERY currently active package's individual `endTimeMs` by [deltaMs]
     * independently (clamped to `now + 24h`) and starts any newly added [additionalPackages] at `now + deltaMs`.
     */
    fun extendAllPackages(
        existingEndTimes: Map<String, Long>,
        nowElapsedMs: Long,
        deltaMs: Long,
        additionalPackages: Set<String> = emptySet()
    ): Map<String, Long> {
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val clampedDelta = deltaMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)
        val active = activeEntriesOnly(existingEndTimes, nowElapsedMs)
        val normalizedAdditional = normalizePackages(additionalPackages)
        require(active.isNotEmpty() || normalizedAdditional.isNotEmpty()) { "packages must not be empty" }

        val result = LinkedHashMap<String, Long>(active.size + normalizedAdditional.size)
        for ((pkg, endMs) in active) {
            result[pkg] = minOf(safeAdd(endMs, clampedDelta), maxAllowedEnd)
        }
        val freshEnd = minOf(safeAdd(nowElapsedMs, clampedDelta), maxAllowedEnd)
        for (pkg in normalizedAdditional) {
            if (!result.containsKey(pkg)) {
                result[pkg] = freshEnd
            }
        }
        return result
    }

    /**
     * Splits [entries] at [nowElapsedMs] into `expiredPackages` (`endTimeMs <= nowElapsedMs`) and
     * `remainingEntries` (`endTimeMs > nowElapsedMs`), with `nextAlarmAtMs = remainingEntries.values.minOrNull()`.
     */
    fun partitionExpired(
        entries: Map<String, Long>,
        nowElapsedMs: Long
    ): QuickBlockExpiryPartition {
        val expired = LinkedHashSet<String>()
        val remaining = LinkedHashMap<String, Long>()
        for ((rawPkg, endMs) in entries) {
            val pkg = rawPkg.trim()
            if (pkg.isEmpty()) continue
            if (nowElapsedMs < 0L || endMs <= nowElapsedMs || endMs <= 0L) {
                expired.add(pkg)
            } else {
                val prev = remaining[pkg]
                if (prev == null || endMs > prev) {
                    remaining[pkg] = endMs
                }
            }
        }
        return QuickBlockExpiryPartition(
            expiredPackages = expired,
            remainingEntries = remaining,
            nextAlarmAtMs = remaining.values.minOrNull()
        )
    }

    /**
     * Normalizes any list of [QuickBlockSession] records (including legacy multi-package shared-expiry
     * sessions) into 1-package-per-session records sorted by earliest `endsAtElapsedMs`, keeping the
     * longest expiry if a package appeared in multiple sessions.
     */
    fun toPerPackageSessions(sessions: List<QuickBlockSession>): List<QuickBlockSession> {
        if (sessions.isEmpty()) return emptyList()
        val byPkg = LinkedHashMap<String, QuickBlockSession>()
        for (session in sessions) {
            val profileId = session.profileId.trim()
            if (profileId.isEmpty()) continue
            if (session.startedAtElapsedMs < 0L || session.endsAtElapsedMs <= session.startedAtElapsedMs) continue
            for (rawPkg in session.packages) {
                val pkg = rawPkg.trim()
                if (pkg.isEmpty()) continue
                val existing = byPkg[pkg]
                if (existing == null || session.endsAtElapsedMs > existing.endsAtElapsedMs) {
                    byPkg[pkg] = QuickBlockSession(
                        profileId = profileId,
                        packages = setOf(pkg),
                        startedAtElapsedMs = session.startedAtElapsedMs,
                        endsAtElapsedMs = session.endsAtElapsedMs,
                        source = session.source
                    )
                }
            }
        }
        return byPkg.values.sortedWith(compareBy<QuickBlockSession> { it.endsAtElapsedMs }.thenBy { it.packages.firstOrNull().orEmpty() })
    }

    /** Extracts active `packageName -> endsAtElapsedMs` map at [nowElapsedMs] from [sessions]. */
    fun extractPackageEndTimes(sessions: List<QuickBlockSession>, nowElapsedMs: Long): Map<String, Long> {
        val active = QuickBlockEngine.pruneExpired(toPerPackageSessions(sessions), nowElapsedMs)
        val out = LinkedHashMap<String, Long>(active.size)
        for (session in active) {
            val pkg = session.packages.firstOrNull()?.trim().orEmpty()
            if (pkg.isNotEmpty()) {
                val prev = out[pkg]
                if (prev == null || session.endsAtElapsedMs > prev) out[pkg] = session.endsAtElapsedMs
            }
        }
        return out
    }

    /**
     * Per-package session equivalent of [startOrMergePackages]: sets `now + duration` for new packages
     * and ratchets upward-only via `max(existingEnd, now + duration)` for already-active packages,
     * leaving all other active packages' sessions untouched.
     */
    fun startOrMergePerAppSessions(
        existingSessions: List<QuickBlockSession>,
        profileId: String,
        packages: Set<String>,
        nowElapsedMs: Long,
        durationMs: Long,
        source: QuickBlockSource
    ): List<QuickBlockSession> {
        val normalizedProfileId = profileId.trim()
        require(normalizedProfileId.isNotEmpty()) { "profileId must not be blank" }
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedNew = normalizePackages(packages)
        require(normalizedNew.isNotEmpty()) { "packages must not be empty" }

        val clampedDuration = durationMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)
        val candidateEnd = minOf(safeAdd(nowElapsedMs, clampedDuration), maxAllowedEnd)

        val activeByPkg = LinkedHashMap<String, QuickBlockSession>()
        for (session in QuickBlockEngine.pruneExpired(toPerPackageSessions(existingSessions), nowElapsedMs)) {
            val pkg = session.packages.firstOrNull() ?: continue
            activeByPkg[pkg] = session
        }
        for (pkg in normalizedNew) {
            val existing = activeByPkg[pkg]
            activeByPkg[pkg] = if (existing != null) {
                val newEnd = minOf(maxOf(existing.endsAtElapsedMs, candidateEnd), maxAllowedEnd)
                val newStart = clampStartForMaxSpan(existing.startedAtElapsedMs, newEnd, nowElapsedMs)
                existing.copy(startedAtElapsedMs = newStart, endsAtElapsedMs = newEnd)
            } else {
                QuickBlockSession(normalizedProfileId, setOf(pkg), nowElapsedMs, candidateEnd, source)
            }
        }
        return activeByPkg.values.sortedWith(compareBy<QuickBlockSession> { it.endsAtElapsedMs }.thenBy { it.packages.firstOrNull().orEmpty() })
    }

    /**
     * Per-package session equivalent of [extendPackage]: extends ONLY [packageName] additively by
     * [deltaMs] (clamped at `now + 24h`) while preserving all other active packages untouched.
     */
    fun extendPackageInSessions(
        existingSessions: List<QuickBlockSession>,
        packageName: String,
        nowElapsedMs: Long,
        deltaMs: Long,
        fallbackProfileId: String,
        source: QuickBlockSource
    ): List<QuickBlockSession> {
        val pkg = packageName.trim()
        require(pkg.isNotEmpty()) { "packageName must not be blank" }
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedFallbackId = fallbackProfileId.trim().ifEmpty { "manual_quick_block" }
        val clampedDelta = deltaMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)

        val activeByPkg = LinkedHashMap<String, QuickBlockSession>()
        for (session in QuickBlockEngine.pruneExpired(toPerPackageSessions(existingSessions), nowElapsedMs)) {
            val activePkg = session.packages.firstOrNull() ?: continue
            activeByPkg[activePkg] = session
        }
        val existing = activeByPkg[pkg]
        activeByPkg[pkg] = if (existing != null) {
            val newEnd = minOf(safeAdd(maxOf(existing.endsAtElapsedMs, nowElapsedMs), clampedDelta), maxAllowedEnd)
            val newStart = clampStartForMaxSpan(existing.startedAtElapsedMs, newEnd, nowElapsedMs)
            existing.copy(startedAtElapsedMs = newStart, endsAtElapsedMs = newEnd, source = source)
        } else {
            QuickBlockSession(normalizedFallbackId, setOf(pkg), nowElapsedMs, minOf(safeAdd(nowElapsedMs, clampedDelta), maxAllowedEnd), source)
        }
        return activeByPkg.values.sortedWith(compareBy<QuickBlockSession> { it.endsAtElapsedMs }.thenBy { it.packages.firstOrNull().orEmpty() })
    }

    /**
     * Per-package session equivalent of [extendAllPackages]: adds [deltaMs] independently to every
     * active package's own timer (clamped at `now + 24h`) and starts any [additionalPackages] at `now + deltaMs`.
     */
    fun extendAllPerAppSessions(
        existingSessions: List<QuickBlockSession>,
        fallbackProfileId: String,
        additionalPackages: Set<String>,
        nowElapsedMs: Long,
        deltaMs: Long,
        source: QuickBlockSource
    ): List<QuickBlockSession> {
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        val normalizedFallbackId = fallbackProfileId.trim().ifEmpty { "manual_quick_block" }
        val clampedDelta = deltaMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)
        val maxAllowedEnd = safeAdd(nowElapsedMs, QuickBlockEngine.MAX_DURATION_MS)
        val normalizedAdded = normalizePackages(additionalPackages)

        val active = QuickBlockEngine.pruneExpired(toPerPackageSessions(existingSessions), nowElapsedMs)
        require(active.isNotEmpty() || normalizedAdded.isNotEmpty()) { "packages must not be empty" }

        val byPkg = LinkedHashMap<String, QuickBlockSession>(active.size + normalizedAdded.size)
        for (session in active) {
            val pkg = session.packages.firstOrNull() ?: continue
            val newEnd = minOf(safeAdd(maxOf(session.endsAtElapsedMs, nowElapsedMs), clampedDelta), maxAllowedEnd)
            val newStart = clampStartForMaxSpan(session.startedAtElapsedMs, newEnd, nowElapsedMs)
            byPkg[pkg] = session.copy(startedAtElapsedMs = newStart, endsAtElapsedMs = newEnd, source = source)
        }
        val freshEnd = minOf(safeAdd(nowElapsedMs, clampedDelta), maxAllowedEnd)
        for (pkg in normalizedAdded) {
            if (!byPkg.containsKey(pkg)) {
                byPkg[pkg] = QuickBlockSession(normalizedFallbackId, setOf(pkg), nowElapsedMs, freshEnd, source)
            }
        }
        return byPkg.values.sortedWith(compareBy<QuickBlockSession> { it.endsAtElapsedMs }.thenBy { it.packages.firstOrNull().orEmpty() })
    }

    private fun activeEntriesOnly(entries: Map<String, Long>, nowElapsedMs: Long): LinkedHashMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for ((rawPkg, endMs) in entries) {
            val pkg = rawPkg.trim()
            if (pkg.isEmpty() || endMs <= nowElapsedMs) continue
            val prev = out[pkg]
            if (prev == null || endMs > prev) out[pkg] = endMs
        }
        return out
    }

    private fun clampStartForMaxSpan(existingStartMs: Long, newEndMs: Long, nowElapsedMs: Long): Long =
        if (nowElapsedMs >= existingStartMs && newEndMs - existingStartMs > QuickBlockEngine.MAX_DURATION_MS) {
            nowElapsedMs
        } else {
            existingStartMs
        }

    private fun normalizePackages(packages: Set<String>): Set<String> =
        packages.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun safeAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
