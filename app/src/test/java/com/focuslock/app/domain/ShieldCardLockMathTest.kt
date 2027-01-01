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

    @Test
    fun darkRoomOneHourGrayscaleLockMapsToOneHourDialSlotWithShorterDisabledAndLongerExtendable() {
        val dur30s = 30_000L
        val dur1h = 1L * 60L * 60L * 1_000L
        val dur6h = 6L * 60L * 60L * 1_000L
        val dur7d = 7L * 24L * 60L * 60L * 1_000L

        // Dark-Room Guard enforces 1h upward-only Greyscale Lock when previously unlocked (preferred 30s)
        val enforcedMs = DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(
            existingCardLockArmed = false,
            existingArmedDurationMs = null,
            pendingCooldownDurationMs = null
        )
        assertEquals(dur1h, enforcedMs)

        val dial = ShieldCardLockMath.resolveTimerDialSyncState(
            isLocked = true,
            armedDurationMs = enforcedMs,
            preferredDurationMs = dur30s,
            pendingCooldownDurationMs = null
        )
        assertTrue(dial.isLocked)
        assertEquals(dur1h, dial.activeSlotDurationMs)
        assertTrue(dial.hasLongerSlot)
        assertEquals(TimerDialSlotState.DISABLED_SHORTER, dial.slotStates[dur30s])
        assertEquals(TimerDialSlotState.ACTIVE_LOCKED, dial.slotStates[dur1h])
        for (longerSlot in ShieldCardLockMath.STANDARD_TIMER_DIAL_SLOTS_MS.filter { it > dur1h }) {
            assertEquals(TimerDialSlotState.UPWARD_EXTEND, dial.slotStates[longerSlot])
        }
        assertEquals(TimerDialSlotState.UPWARD_EXTEND, dial.slotStates[dur6h])
        assertEquals(TimerDialSlotState.UPWARD_EXTEND, dial.slotStates[dur7d])
    }

    @Test
    fun darkRoomOneHourTriggerPreservesHigherArmedSixHourDialSlotAndMapsNonExactDurationsUpward() {
        val dur30s = 30_000L
        val dur1h = 1L * 60L * 60L * 1_000L
        val dur6h = 6L * 60L * 60L * 1_000L
        val dur12h = 12L * 60L * 60L * 1_000L
        val dur7d = 7L * 24L * 60L * 60L * 1_000L

        // User already armed 6h -> Dark-Room 1h trigger must keep 6h active slot
        val preservedMs = DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(
            existingCardLockArmed = true,
            existingArmedDurationMs = dur6h,
            pendingCooldownDurationMs = null
        )
        assertEquals(dur6h, preservedMs)

        val dial6h = ShieldCardLockMath.resolveTimerDialSyncState(
            isLocked = true,
            armedDurationMs = preservedMs,
            preferredDurationMs = dur30s
        )
        assertEquals(dur6h, dial6h.activeSlotDurationMs)
        assertEquals(TimerDialSlotState.DISABLED_SHORTER, dial6h.slotStates[dur30s])
        assertEquals(TimerDialSlotState.DISABLED_SHORTER, dial6h.slotStates[dur1h])
        assertEquals(TimerDialSlotState.ACTIVE_LOCKED, dial6h.slotStates[dur6h])
        assertEquals(TimerDialSlotState.UPWARD_EXTEND, dial6h.slotStates[dur12h])
        assertTrue(dial6h.hasLongerSlot)

        // Non-exact duration (45m) maps to smallest slot >= armedDurationMs (1h)
        assertEquals(dur1h, ShieldCardLockMath.resolveDialSlotDurationMs(45L * 60L * 1_000L))
        // Max slot (7d) has no longer upward slot
        val dial7d = ShieldCardLockMath.resolveTimerDialSyncState(
            isLocked = true,
            armedDurationMs = dur7d,
            preferredDurationMs = dur30s
        )
        assertEquals(dur7d, dial7d.activeSlotDurationMs)
        assertFalse(dial7d.hasLongerSlot)
    }
}
