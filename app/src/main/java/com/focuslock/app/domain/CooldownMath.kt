package com.focuslock.app.domain

/** Pure JVM cooldown math (no android.* dependencies). */
object CooldownMath {

    /**
     * Remaining cooldown time.
     * Same boot (valid boot count match + positive elapsed target): monotonic elapsed-realtime path.
     * Otherwise (reboot or boot count unavailable): wall-clock fallback clamped to [0, maxDurationMs].
     */
    fun remainingMs(
        recordBootCount: Int,
        currentBootCount: Int,
        bootCountUnset: Int,
        targetElapsedMs: Long,
        targetWallMs: Long,
        startedWallMs: Long,
        durationMs: Long,
        maxDurationMs: Long,
        nowElapsedMs: Long,
        nowWallMs: Long
    ): Long {
        val sameBoot = recordBootCount != bootCountUnset &&
            currentBootCount == recordBootCount &&
            targetElapsedMs > 0L
        if (sameBoot) {
            return (targetElapsedMs - nowElapsedMs).coerceIn(0L, maxDurationMs)
        }
        return wallRemainingMs(targetWallMs, startedWallMs, durationMs, maxDurationMs, nowWallMs)
    }

    fun wallRemainingMs(
        targetWallMs: Long,
        startedWallMs: Long,
        durationMs: Long,
        maxDurationMs: Long,
        nowWallMs: Long
    ): Long {
        val target = when {
            targetWallMs > 0L -> targetWallMs
            startedWallMs > 0L -> startedWallMs + durationMs
            else -> 0L
        }
        return (target - nowWallMs).coerceIn(0L, maxDurationMs)
    }

    /** Upward-only ratchet: requested must be strictly greater than the existing armed duration. */
    fun isUpwardRatchet(requestedMs: Long, existingArmedMs: Long): Boolean =
        requestedMs > existingArmedMs
}
