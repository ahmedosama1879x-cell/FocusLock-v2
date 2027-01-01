package com.focuslock.app.domain.shield

/**
 * Pure-JVM math and codec for Temporary Website Blocks (`Site QuickBlock`).
 *
 * Invariants:
 * - Independent per-domain timers (`30s`–`7d` presets).
 * - Truly additive extend: `newEndMs = max(existingEndMs, nowMs) + addedMs` (upward-only).
 * - Automatic pruning of expired entries (`endEpochMs <= nowMs`).
 * - Zero `android.*` dependencies; zero Java 21 SequencedCollection APIs.
 */
object SiteQuickBlockMath {
    const val MIN_DURATION_MS: Long = 30_000L
    const val MAX_SINGLE_ADD_MS: Long = 7L * 24L * 60L * 60L * 1_000L
    const val MAX_ACTIVE_DOMAINS: Int = 200

    val DURATION_PRESETS_MS: List<Long> = listOf(
        30_000L,
        1L * 60L * 60L * 1_000L,
        6L * 60L * 60L * 1_000L,
        12L * 60L * 60L * 1_000L,
        24L * 60L * 60L * 1_000L,
        2L * 24L * 60L * 60L * 1_000L,
        3L * 24L * 60L * 60L * 1_000L,
        5L * 24L * 60L * 60L * 1_000L,
        7L * 24L * 60L * 60L * 1_000L
    )

    data class UpdateResult(
        val success: Boolean,
        val normalizedDomain: String? = null,
        val newEndEpochMs: Long = 0L,
        val updatedEntries: Map<String, Long> = emptyMap(),
        val errorMessage: String? = null
    )

    /** Truly additive extend: `max(existingEndMs, nowMs) + addedMs`, overflow-safe. */
    fun computeAdditiveEndMs(
        existingEndEpochMs: Long?,
        nowMs: Long,
        addedDurationMs: Long
    ): Long {
        require(addedDurationMs > 0L) { "addedDurationMs must be > 0" }
        val base = maxOf(existingEndEpochMs ?: 0L, nowMs)
        return if (Long.MAX_VALUE - base < addedDurationMs) Long.MAX_VALUE else base + addedDurationMs
    }

    /** Returns only non-expired entries (`endEpochMs > nowMs`). */
    fun pruneExpired(entries: Map<String, Long>, nowMs: Long): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for ((domain, endMs) in entries) {
            if (endMs > nowMs && domain.isNotBlank()) {
                out[domain] = endMs
            }
        }
        return out
    }

    /** Returns active domains ordered deterministically by earliest expiry, then domain name. */
    fun activeDomains(entries: Map<String, Long>, nowMs: Long): List<String> {
        val active = ArrayList<Pair<String, Long>>()
        for ((domain, endMs) in entries) {
            if (endMs > nowMs && domain.isNotBlank()) {
                active.add(domain to endMs)
            }
        }
        active.sortWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
        val out = ArrayList<String>(active.size)
        for (pair in active) out.add(pair.first)
        return out
    }

    /** Earliest active expiry timestamp strictly greater than [nowMs], or `null` if none. */
    fun nextExpiryEpochMs(entries: Map<String, Long>, nowMs: Long): Long? {
        var minEnd: Long? = null
        for ((domain, endMs) in entries) {
            if (domain.isNotBlank() && endMs > nowMs) {
                if (minEnd == null || endMs < minEnd) minEnd = endMs
            }
        }
        return minEnd
    }

    /** Validates [rawInput], prunes expired entries, and adds or additively extends the domain timer. */
    fun addOrExtend(
        existingEntries: Map<String, Long>,
        rawInput: String,
        addedDurationMs: Long,
        nowMs: Long
    ): UpdateResult {
        if (addedDurationMs < MIN_DURATION_MS || addedDurationMs > MAX_SINGLE_ADD_MS) {
            return UpdateResult(
                success = false,
                updatedEntries = pruneExpired(existingEntries, nowMs),
                errorMessage = "Duration must be between 30s and 7d."
            )
        }
        val domain = ChromeRestrictionsComposer.extractRootDomain(rawInput)
            ?: return UpdateResult(
                success = false,
                updatedEntries = pruneExpired(existingEntries, nowMs),
                errorMessage = "Enter or paste a valid website URL or domain."
            )
        if (ChromeRestrictionsComposer.isProtectedSafetyDomain(domain)) {
            return UpdateResult(
                success = false,
                updatedEntries = pruneExpired(existingEntries, nowMs),
                errorMessage = "Protected safety origin cannot be QuickBlocked ($domain)."
            )
        }
        val next = LinkedHashMap<String, Long>(pruneExpired(existingEntries, nowMs))
        if (!next.containsKey(domain) && next.size >= MAX_ACTIVE_DOMAINS) {
            return UpdateResult(
                success = false,
                updatedEntries = next,
                errorMessage = "Site QuickBlock limit reached ($MAX_ACTIVE_DOMAINS)."
            )
        }
        val newEnd = computeAdditiveEndMs(next[domain], nowMs, addedDurationMs)
        next[domain] = newEnd
        return UpdateResult(
            success = true,
            normalizedDomain = domain,
            newEndEpochMs = newEnd,
            updatedEntries = next
        )
    }

    fun encode(entries: Map<String, Long>): String {
        val sb = StringBuilder(entries.size * 32)
        for ((domain, endMs) in entries) {
            if (domain.isNotBlank() && endMs > 0L) {
                sb.append(domain).append('=').append(endMs).append('\n')
            }
        }
        return sb.toString()
    }

    fun decode(raw: String): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (line in raw.lineSequence()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val rawDomain = line.substring(0, idx).trim()
            val endMs = line.substring(idx + 1).trim().toLongOrNull() ?: continue
            val domain = ChromeRestrictionsComposer.extractRootDomain(rawDomain) ?: continue
            if (endMs > 0L) {
                val prev = out[domain]
                out[domain] = if (prev != null) maxOf(prev, endMs) else endMs
            }
        }
        return out
    }
}
