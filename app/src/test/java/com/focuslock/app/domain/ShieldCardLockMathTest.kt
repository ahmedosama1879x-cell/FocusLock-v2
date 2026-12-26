package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShieldCardLockMathTest {

    @Test
    fun unlocked_whenNeitherCardTimerNorCoreTimerArmed() {
        assertFalse(ShieldCardLockMath.isEffectivelyLocked(cardCooldownLockArmed = false, coreTimerArmed = false))
        assertEquals(ShieldLockSource.NONE, ShieldCardLockMath.activeLockSource(false, false))
        // History Accountability, Adult-Game Hubs, Greyscale, Zen can all turn OFF freely
        assertEquals(
            ShieldMutationDecision.ALLOW,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                cardCooldownLockArmed = false,
                coreTimerArmed = false
            )
        )
        // Custom URL removal allowed
        assertTrue(ShieldCardLockMath.canRemoveUrlRule(cardCooldownLockArmed = false, coreTimerArmed = false))
    }

    @Test
    fun cardTimerAlone_blocksDisablingAndUrlRemoval_allowsUpwardTighten() {
        assertTrue(ShieldCardLockMath.isEffectivelyLocked(cardCooldownLockArmed = true, coreTimerArmed = false))
        assertEquals(ShieldLockSource.CARD_TIMER, ShieldCardLockMath.activeLockSource(true, false))
        // Turning OFF active History Accountability / URL preset / Greyscale / Zen -> blocked
        assertEquals(
            ShieldMutationDecision.REJECT_LOCKED,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                cardCooldownLockArmed = true,
                coreTimerArmed = false
            )
        )
        // Removing custom URL rule -> blocked
        assertFalse(ShieldCardLockMath.canRemoveUrlRule(cardCooldownLockArmed = true, coreTimerArmed = false))
        // Turning ON (upward-only tighten) -> allowed
        assertEquals(
            ShieldMutationDecision.ALLOW,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = false,
                requestedEnabled = true,
                cardCooldownLockArmed = true,
                coreTimerArmed = false
            )
        )
    }

    @Test
    fun coreTimerAlone_blocksDisablingAndUrlRemoval_allowsUpwardTighten() {
        assertTrue(ShieldCardLockMath.isEffectivelyLocked(cardCooldownLockArmed = false, coreTimerArmed = true))
        assertEquals(ShieldLockSource.CORE_TIMER, ShieldCardLockMath.activeLockSource(false, true))
        assertEquals(
            ShieldMutationDecision.REJECT_LOCKED,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                cardCooldownLockArmed = false,
                coreTimerArmed = true
            )
        )
        assertFalse(ShieldCardLockMath.canRemoveUrlRule(cardCooldownLockArmed = false, coreTimerArmed = true))
        assertEquals(
            ShieldMutationDecision.ALLOW,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = false,
                requestedEnabled = true,
                cardCooldownLockArmed = false,
                coreTimerArmed = true
            )
        )
    }

    @Test
    fun bothTimersArmed_blocksUntilBothClear_exceptEmergencyRecovery() {
        assertTrue(ShieldCardLockMath.isEffectivelyLocked(cardCooldownLockArmed = true, coreTimerArmed = true))
        assertEquals(ShieldLockSource.BOTH, ShieldCardLockMath.activeLockSource(true, true))
        assertEquals(
            ShieldMutationDecision.REJECT_LOCKED,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                cardCooldownLockArmed = true,
                coreTimerArmed = true
            )
        )
        assertFalse(ShieldCardLockMath.canRemoveUrlRule(cardCooldownLockArmed = true, coreTimerArmed = true))

        // Emergency recovery teardown always clears cleanly
        assertEquals(
            ShieldMutationDecision.ALLOW,
            ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                cardCooldownLockArmed = true,
                coreTimerArmed = true,
                forceEmergencyClear = true
            )
        )
        assertTrue(
            ShieldCardLockMath.canRemoveUrlRule(
                cardCooldownLockArmed = true,
                coreTimerArmed = true,
                forceEmergencyClear = true
            )
        )
    }

    @Test
    fun lockReasonLabelUsesTimerLockTerminology() {
        assertEquals("Timer Lock", ShieldCardLockMath.lockReasonLabel(cardCooldownLockArmed = true, coreTimerArmed = false))
        assertEquals("Timer Lock & Core Timer", ShieldCardLockMath.lockReasonLabel(cardCooldownLockArmed = true, coreTimerArmed = true))
        assertEquals("Monotonic Core Timer", ShieldCardLockMath.lockReasonLabel(cardCooldownLockArmed = false, coreTimerArmed = true))
        assertEquals("", ShieldCardLockMath.lockReasonLabel(cardCooldownLockArmed = false, coreTimerArmed = false))
        assertFalse(ShieldCardLockMath.lockReasonLabel(true, false).contains("Card Lock", ignoreCase = true))
        assertFalse(ShieldCardLockMath.lockReasonLabel(true, true).contains("Card Lock", ignoreCase = true))
    }
}
