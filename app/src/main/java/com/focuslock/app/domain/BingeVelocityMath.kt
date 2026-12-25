package com.focuslock.app.domain

enum class EventType {
    UNLOCK,
    YELLOW_SWITCH,
    RED_ATTEMPT
}

data class BingeEvent(
    val type: EventType,
    val timestampMs: Long
)

data class BingeVelocityConfig(
    val windowMs: Long = BingeVelocityMath.DEFAULT_WINDOW_MS,
    val maxShortUnlocks: Int = BingeVelocityMath.DEFAULT_MAX_SHORT_UNLOCKS,
    val maxRapidSwitches: Int = BingeVelocityMath.DEFAULT_MAX_RAPID_SWITCHES,
    val maxRedAttempts: Int = BingeVelocityMath.DEFAULT_MAX_RED_ATTEMPTS,
    val cooldownMs: Long = BingeVelocityMath.DEFAULT_COOLDOWN_MS
)

data class BingeVelocityDecision(
    val triggered: Boolean,
    val recommendedCooldownMs: Long,
    val suggestGrayscale: Boolean,
    val unlockCount: Int,
    val switchCount: Int,
    val redAttemptCount: Int,
    val triggerReason: String?
)

/**
 * Pure JVM rolling-window binge-velocity circuit breaker (zero android.* dependencies).
 *
 * Counts recent unlocks, rapid yellow-app switches, and blocked-app attempts over a bounded
 * rolling window and recommends a bounded cooldown + grayscale friction cue when tripped.
 */
object BingeVelocityMath {

    const val MILLIS_PER_MINUTE: Long = 60_000L
    const val MIN_WINDOW_MS: Long = 60_000L
    const val DEFAULT_WINDOW_MS: Long = 10L * MILLIS_PER_MINUTE
    const val MAX_WINDOW_MS: Long = 4L * 60L * MILLIS_PER_MINUTE

    const val DEFAULT_MAX_SHORT_UNLOCKS: Int = 4
    const val DEFAULT_MAX_RAPID_SWITCHES: Int = 3
    const val DEFAULT_MAX_RED_ATTEMPTS: Int = 2

    const val MIN_COOLDOWN_MS: Long = 60_000L
    const val DEFAULT_COOLDOWN_MS: Long = 15L * MILLIS_PER_MINUTE
    const val MAX_COOLDOWN_MS: Long = 4L * 60L * MILLIS_PER_MINUTE

    /**
     * Evaluates recent [events] within `[windowStartMs, nowMs]` (inclusive) against [config].
     * Safely ignores empty lists, out-of-order entries, negative timestamps, and future-skewed
     * timestamps (`timestampMs > nowMs`).
     */
    fun evaluate(
        events: List<BingeEvent>,
        nowMs: Long,
        config: BingeVelocityConfig = BingeVelocityConfig()
    ): BingeVelocityDecision {
        if (nowMs < 0L || events.isEmpty()) {
            return untriggeredDecision()
        }

        val effectiveWindowMs = config.windowMs.coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS)
        val effectiveCooldownMs = config.cooldownMs.coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
        val unlockThreshold = config.maxShortUnlocks.coerceAtLeast(1)
        val switchThreshold = config.maxRapidSwitches.coerceAtLeast(1)
        val redThreshold = config.maxRedAttempts.coerceAtLeast(1)
        val windowStartMs = computeWindowStartMs(nowMs, effectiveWindowMs)

        var unlockCount = 0
        var switchCount = 0
        var redAttemptCount = 0

        for (event in events) {
            if (event.timestampMs < windowStartMs || event.timestampMs > nowMs) continue
            when (event.type) {
                EventType.UNLOCK -> unlockCount++
                EventType.YELLOW_SWITCH -> switchCount++
                EventType.RED_ATTEMPT -> redAttemptCount++
            }
        }

        val windowMinutes = (effectiveWindowMs / MILLIS_PER_MINUTE).coerceAtLeast(1L)
        val triggerReason = when {
            unlockCount >= unlockThreshold -> {
                val noun = if (unlockCount == 1) "unlock" else "unlocks"
                "$unlockCount $noun in $windowMinutes min"
            }

            switchCount >= switchThreshold -> {
                val noun = if (switchCount == 1) "rapid app switch" else "rapid app switches"
                "$switchCount $noun in $windowMinutes min"
            }

            redAttemptCount >= redThreshold -> {
                val noun = if (redAttemptCount == 1) "blocked app attempt" else "blocked app attempts"
                "$redAttemptCount $noun in $windowMinutes min"
            }

            else -> null
        }

        val triggered = triggerReason != null
        return BingeVelocityDecision(
            triggered = triggered,
            recommendedCooldownMs = if (triggered) effectiveCooldownMs else 0L,
            suggestGrayscale = triggered,
            unlockCount = unlockCount,
            switchCount = switchCount,
            redAttemptCount = redAttemptCount,
            triggerReason = triggerReason
        )
    }

    /**
     * Retains only valid non-future events inside `[windowStartMs, nowMs]`, sorted ascending.
     */
    fun pruneEvents(
        events: List<BingeEvent>,
        nowMs: Long,
        windowMs: Long = DEFAULT_WINDOW_MS
    ): List<BingeEvent> {
        if (nowMs < 0L || events.isEmpty()) return emptyList()
        val effectiveWindowMs = windowMs.coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS)
        val windowStartMs = computeWindowStartMs(nowMs, effectiveWindowMs)
        return events
            .filter { it.timestampMs in windowStartMs..nowMs }
            .sortedBy { it.timestampMs }
    }

    private fun computeWindowStartMs(nowMs: Long, windowMs: Long): Long =
        if (nowMs >= windowMs) nowMs - windowMs else 0L

    private fun untriggeredDecision(): BingeVelocityDecision =
        BingeVelocityDecision(
            triggered = false,
            recommendedCooldownMs = 0L,
            suggestGrayscale = false,
            unlockCount = 0,
            switchCount = 0,
            redAttemptCount = 0,
            triggerReason = null
        )
}
