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
        ShieldLockSource.BOTH -> "Card Lock Timer & Core Timer"
        ShieldLockSource.CARD_TIMER -> "Card Lock Timer"
        ShieldLockSource.CORE_TIMER -> "Monotonic Core Timer"
        ShieldLockSource.NONE -> ""
    }
}
