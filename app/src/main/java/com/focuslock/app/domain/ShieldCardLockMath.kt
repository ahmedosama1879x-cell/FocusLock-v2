package com.focuslock.app.domain

enum class ShieldLockSource {
    NONE,
    CARD_TIMER,
    CORE_TIMER,
    BOTH
}

enum class ShieldMutationDecision {
    ALLOW,
    REJECT_LOCKED
}

enum class TimerDialSlotState {
    DISABLED_SHORTER,
    ACTIVE_LOCKED,
    UPWARD_EXTEND,
    UNLOCKED_SELECTED,
    UNLOCKED_AVAILABLE
}

data class TimerDialSyncState(
    val isLocked: Boolean,
    val activeSlotDurationMs: Long,
    val slotStates: Map<Long, TimerDialSlotState>,
    val hasLongerSlot: Boolean
)

/**
 * Pure-JVM OR-gating math for VAULT Shield cards (History Accountability, Chrome URL Blocklist,
 * Greyscale / Zen) combining each card's own bounded `CooldownManager` unlock timer with the
 * COCKPIT Monotonic Core Timer.
 *
 * Invariants:
 * - Turning OFF an active shield or removing URL rules is blocked while EITHER the card's own
 *   `CooldownManager` timer OR the COCKPIT Core Timer is armed.
 * - Upward-only tighten (turning ON, adding URL rules, ratcheting timer up) is always allowed.
 * - Emergency Recovery teardown (`forceEmergencyClear = true`) always allows release.
 *
 * Zero `android.*` dependencies.
 */
object ShieldCardLockMath {

    val STANDARD_TIMER_DIAL_SLOTS_MS: List<Long> = listOf(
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

    fun isEffectivelyLocked(
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean
    ): Boolean = cardCooldownLockArmed || coreTimerArmed

    fun activeLockSource(
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean
    ): ShieldLockSource = when {
        cardCooldownLockArmed && coreTimerArmed -> ShieldLockSource.BOTH
        cardCooldownLockArmed -> ShieldLockSource.CARD_TIMER
        coreTimerArmed -> ShieldLockSource.CORE_TIMER
        else -> ShieldLockSource.NONE
    }

    /**
     * Evaluates a toggle mutation for History Accountability, Adult-Game Hubs preset,
     * Greyscale, or Zen DND under OR-gated (card `CooldownManager` timer OR Core Timer) locking.
     */
    fun evaluateToggle(
        currentlyEnabled: Boolean,
        requestedEnabled: Boolean,
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean,
        forceEmergencyClear: Boolean = false
    ): ShieldMutationDecision {
        if (forceEmergencyClear) return ShieldMutationDecision.ALLOW
        if (!isEffectivelyLocked(cardCooldownLockArmed, coreTimerArmed)) {
            return ShieldMutationDecision.ALLOW
        }
        return if (currentlyEnabled && !requestedEnabled) {
            ShieldMutationDecision.REJECT_LOCKED
        } else {
            ShieldMutationDecision.ALLOW
        }
    }

    /**
     * Evaluates removing a custom URL blocklist rule under OR-gated locking.
     * Adding rules is always allowed (upward-only tighten).
     */
    fun canRemoveUrlRule(
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean,
        forceEmergencyClear: Boolean = false
    ): Boolean {
        if (forceEmergencyClear) return true
        return !isEffectivelyLocked(cardCooldownLockArmed, coreTimerArmed)
    }

    fun lockReasonLabel(
        cardCooldownLockArmed: Boolean,
        coreTimerArmed: Boolean
    ): String = when (activeLockSource(cardCooldownLockArmed, coreTimerArmed)) {
        ShieldLockSource.BOTH -> "Timer Lock & Core Timer"
        ShieldLockSource.CARD_TIMER -> "Timer Lock"
        ShieldLockSource.CORE_TIMER -> "Monotonic Core Timer"
        ShieldLockSource.NONE -> ""
    }

    /**
     * Maps an armed or preferred duration to the matching Timer Lock dial slot:
     * exact match if present, otherwise the smallest available slot `>= durationMs`,
     * or the largest available slot if `durationMs` exceeds the ladder.
     */
    fun resolveDialSlotDurationMs(
        durationMs: Long,
        availableSlotDurationsMs: List<Long> = STANDARD_TIMER_DIAL_SLOTS_MS
    ): Long {
        val sorted = availableSlotDurationsMs.filter { it > 0L }.distinct().sorted()
        if (sorted.isEmpty()) return durationMs.coerceAtLeast(30_000L)
        val safeDuration = durationMs.coerceAtLeast(0L)
        return sorted.firstOrNull { it >= safeDuration } ?: sorted.last()
    }

    /**
     * Derives the Timer Lock dial's highlighted active square and per-slot visual states directly
     * from live lock status and armed/pending/preferred durations.
     */
    fun resolveTimerDialSyncState(
        isLocked: Boolean,
        armedDurationMs: Long?,
        preferredDurationMs: Long,
        pendingCooldownDurationMs: Long? = null,
        availableSlotDurationsMs: List<Long> = STANDARD_TIMER_DIAL_SLOTS_MS
    ): TimerDialSyncState {
        val sorted = availableSlotDurationsMs.filter { it > 0L }.distinct().sorted()
        val effectiveRawDuration = if (isLocked) {
            maxOf(pendingCooldownDurationMs ?: 0L, armedDurationMs ?: 0L)
                .takeIf { it > 0L }
                ?: preferredDurationMs
        } else {
            preferredDurationMs
        }
        val activeSlot = resolveDialSlotDurationMs(effectiveRawDuration, sorted)
        val states = LinkedHashMap<Long, TimerDialSlotState>(sorted.size)
        for (slot in sorted) {
            states[slot] = if (isLocked) {
                when {
                    slot < activeSlot -> TimerDialSlotState.DISABLED_SHORTER
                    slot == activeSlot -> TimerDialSlotState.ACTIVE_LOCKED
                    else -> TimerDialSlotState.UPWARD_EXTEND
                }
            } else {
                if (slot == activeSlot) TimerDialSlotState.UNLOCKED_SELECTED
                else TimerDialSlotState.UNLOCKED_AVAILABLE
            }
        }
        return TimerDialSyncState(
            isLocked = isLocked,
            activeSlotDurationMs = activeSlot,
            slotStates = states,
            hasLongerSlot = isLocked && sorted.any { it > activeSlot }
        )
    }
}
