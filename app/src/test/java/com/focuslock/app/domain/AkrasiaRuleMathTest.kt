package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AkrasiaRuleMathTest {

    private val dayMs = AkrasiaRuleMath.DAY_MS
    private val weekMs = AkrasiaRuleMath.AKRASIA_DELAY_MS
    private val nowWall = 1_750_000_000_000L
    private val nowElapsed = 500_000L

    @Test
    fun tighteningChangesApplyImmediately() {
        val addBlocked = AkrasiaRuleMath.evaluateChange(
            "c1", RuleChange.AppTierChange("com.example.video", AppTier.OPEN, AppTier.BLOCKED), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, addBlocked.outcome)
        assertEquals(RuleDirection.TIGHTEN, addBlocked.direction)
        assertNull(addBlocked.pendingChange)
        assertEquals(0L, addBlocked.effectiveDelayMs)

        val addYellow = AkrasiaRuleMath.evaluateChange(
            "c2", RuleChange.AppTierChange("com.example.news", AppTier.OPEN, AppTier.YELLOW), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, addYellow.outcome)
        assertEquals(RuleDirection.TIGHTEN, addYellow.direction)

        val escalate = AkrasiaRuleMath.evaluateChange(
            "c3", RuleChange.AppTierChange("com.example.news", AppTier.YELLOW, AppTier.BLOCKED), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, escalate.outcome)

        val shortenQuota = AkrasiaRuleMath.evaluateChange(
            "c4", RuleChange.QuotaLimitChange("com.example.social", 60 * 60_000L, 30 * 60_000L), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, shortenQuota.outcome)

        val widenWindow = AkrasiaRuleMath.evaluateChange(
            "c5", RuleChange.LockWindowChange("night", 480, 540), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, widenWindow.outcome)

        val enableStrict = AkrasiaRuleMath.evaluateChange(
            "c6", RuleChange.StrictModeChange(currentEnabled = false, proposedEnabled = true), nowWall
        )
        assertEquals(RuleChangeOutcome.IMMEDIATE_APPLIED, enableStrict.outcome)
    }

    @Test
    fun looseningChangesEnterSevenDayPendingQueue() {
        val removeBlocked = AkrasiaRuleMath.evaluateChange(
            " l1 ", RuleChange.AppTierChange("com.example.video", AppTier.BLOCKED, AppTier.OPEN), nowWall
        )
        assertEquals(RuleChangeOutcome.PENDING_LOOSEN, removeBlocked.outcome)
        assertEquals(RuleDirection.LOOSEN, removeBlocked.direction)
        assertEquals(weekMs, removeBlocked.effectiveDelayMs)
        val pending = removeBlocked.pendingChange
        assertNotNull(pending)
        assertEquals("l1", pending!!.changeId)
        assertEquals(nowWall, pending.requestedAtWallMs)
        assertEquals(nowWall + weekMs, pending.effectiveAtWallMs)

        val raiseQuota = AkrasiaRuleMath.evaluateChange(
            "l2", RuleChange.QuotaLimitChange("com.example.social", 30 * 60_000L, 60 * 60_000L), nowWall
        )
        assertEquals(RuleChangeOutcome.PENDING_LOOSEN, raiseQuota.outcome)
        assertEquals(nowWall + weekMs, raiseQuota.pendingChange!!.effectiveAtWallMs)

        val shrinkWindow = AkrasiaRuleMath.evaluateChange(
            "l3", RuleChange.LockWindowChange("night", 540, 420), nowWall
        )
        assertEquals(RuleChangeOutcome.PENDING_LOOSEN, shrinkWindow.outcome)

        val disableStrict = AkrasiaRuleMath.evaluateChange(
            "l4", RuleChange.StrictModeChange(currentEnabled = true, proposedEnabled = false), nowWall
        )
        assertEquals(RuleChangeOutcome.PENDING_LOOSEN, disableStrict.outcome)
    }

    @Test
    fun neutralChangesReturnNoOpWithoutQueueEntry() {
        val sameTier = AkrasiaRuleMath.evaluateChange(
            "n1", RuleChange.AppTierChange("com.example.app", AppTier.YELLOW, AppTier.YELLOW), nowWall
        )
        assertEquals(RuleChangeOutcome.NO_OP, sameTier.outcome)
        assertEquals(RuleDirection.NEUTRAL, sameTier.direction)
        assertNull(sameTier.pendingChange)

        assertEquals(
            RuleChangeOutcome.NO_OP,
            AkrasiaRuleMath.evaluateChange("n2", RuleChange.QuotaLimitChange("com.a", 10_000L, 10_000L), nowWall).outcome
        )
        assertEquals(
            RuleChangeOutcome.NO_OP,
            AkrasiaRuleMath.evaluateChange("n3", RuleChange.LockWindowChange("w1", 300, 300), nowWall).outcome
        )
        assertEquals(
            RuleChangeOutcome.NO_OP,
            AkrasiaRuleMath.evaluateChange("n4", RuleChange.StrictModeChange(true, true), nowWall).outcome
        )
    }

    @Test
    fun delayIsStrictlyBoundedToThirtyDaysAndRejectsUnboundedLocks() {
        val maxDelay = AkrasiaRuleMath.MAX_DELAY_MS
        assertEquals(30L * dayMs, maxDelay)

        val allowedAtCap = AkrasiaRuleMath.evaluateChange(
            "cap", RuleChange.StrictModeChange(true, false), nowWall, delayMs = maxDelay
        )
        assertEquals(RuleChangeOutcome.PENDING_LOOSEN, allowedAtCap.outcome)
        assertEquals(nowWall + maxDelay, allowedAtCap.pendingChange!!.effectiveAtWallMs)

        assertThrowsIllegalArg {
            AkrasiaRuleMath.evaluateChange("too_long", RuleChange.StrictModeChange(true, false), nowWall, maxDelay + 1L)
        }
        assertThrowsIllegalArg {
            AkrasiaRuleMath.evaluateChange("unbounded", RuleChange.StrictModeChange(true, false), nowWall, Long.MAX_VALUE)
        }
        assertThrowsIllegalArg {
            AkrasiaRuleMath.evaluateChange("zero_delay", RuleChange.StrictModeChange(true, false), nowWall, 0L)
        }
        assertThrowsIllegalArg {
            AkrasiaRuleMath.evaluateChange("overflow", RuleChange.StrictModeChange(true, false), Long.MAX_VALUE - 100L, 1_000L)
        }
    }

    @Test
    fun promoteDueChangesPromotesExactAndPastDueAndPreservesFuture() {
        val dueExact = AkrasiaRuleMath.evaluateChange("due_exact", RuleChange.StrictModeChange(true, false), nowWall).pendingChange!!
        val duePast = AkrasiaRuleMath.evaluateChange("due_past", RuleChange.QuotaLimitChange("com.a", 10L, 20L), nowWall - dayMs).pendingChange!!
        val notDueYet = AkrasiaRuleMath.evaluateChange("not_due", RuleChange.LockWindowChange("w1", 200, 100), nowWall + 1L).pendingChange!!

        val result = AkrasiaRuleMath.promoteDueChanges(listOf(dueExact, duePast, notDueYet), nowWall + weekMs)
        assertEquals(listOf("due_exact", "due_past"), result.promoted.map { it.changeId })
        assertEquals(listOf("not_due"), result.remaining.map { it.changeId })
    }

    @Test
    fun promoteDueChangesCapsCorruptEffectiveTimestampAtThirtyDays() {
        val corrupt = PendingRuleChange(
            changeId = "corrupt_unbounded",
            change = RuleChange.StrictModeChange(true, false),
            requestedAtWallMs = nowWall,
            effectiveAtWallMs = Long.MAX_VALUE
        )
        val beforeCap = AkrasiaRuleMath.promoteDueChanges(listOf(corrupt), nowWall + AkrasiaRuleMath.MAX_DELAY_MS - 1L)
        assertTrue(beforeCap.promoted.isEmpty())
        assertEquals(1, beforeCap.remaining.size)

        val atCap = AkrasiaRuleMath.promoteDueChanges(listOf(corrupt), nowWall + AkrasiaRuleMath.MAX_DELAY_MS)
        assertEquals(listOf("corrupt_unbounded"), atCap.promoted.map { it.changeId })
        assertTrue(atCap.remaining.isEmpty())
    }

    @Test
    fun cancelPendingRemovesMatchingIdAndPreservesOrder() {
        val p1 = AkrasiaRuleMath.evaluateChange("a", RuleChange.StrictModeChange(true, false), nowWall).pendingChange!!
        val p2 = AkrasiaRuleMath.evaluateChange("b", RuleChange.LockWindowChange("w", 100, 50), nowWall).pendingChange!!
        val p3 = AkrasiaRuleMath.evaluateChange("c", RuleChange.QuotaLimitChange("p", 1L, 2L), nowWall).pendingChange!!

        val afterCancel = AkrasiaRuleMath.cancelPending(listOf(p1, p2, p3), " b ")
        assertEquals(listOf("a", "c"), afterCancel.map { it.changeId })
        assertEquals(listOf("a", "c"), AkrasiaRuleMath.cancelPending(afterCancel, "missing").map { it.changeId })
        assertEquals(listOf("a", "c"), AkrasiaRuleMath.cancelPending(afterCancel, "   ").map { it.changeId })
    }

    @Test
    fun emergencyOverrideAllowsOnePerRollingSevenDayWindowWithMonotonicAndWallFallback() {
        assertTrue(AkrasiaRuleMath.canUseEmergencyOverride(null, 5, nowElapsed, nowWall))

        val first = AkrasiaRuleMath.consumeEmergencyOverride(null, 5, nowElapsed, nowWall)
        assertTrue(first.granted)
        assertEquals(0L, first.retryAfterMs)
        assertEquals(5, first.nextState.lastUsedBootCount)

        // Same boot: wall clock pushed 10 days forward must NOT bypass monotonic 7-day window.
        val tampered = AkrasiaRuleMath.consumeEmergencyOverride(
            first.nextState, 5, nowElapsed + dayMs, nowWall + 10L * dayMs
        )
        assertFalse(tampered.granted)
        assertEquals(6L * dayMs, tampered.retryAfterMs)
        assertFalse(
            AkrasiaRuleMath.canUseEmergencyOverride(first.nextState, 5, nowElapsed + weekMs - 1L, nowWall + 10L * dayMs)
        )

        // Same boot: exact monotonic 7-day expiry grants next token.
        assertTrue(
            AkrasiaRuleMath.canUseEmergencyOverride(first.nextState, 5, nowElapsed + weekMs, nowWall + dayMs)
        )

        // After reboot (boot count changed): falls back to wall-clock.
        assertFalse(
            AkrasiaRuleMath.canUseEmergencyOverride(first.nextState, 6, 1_000L, nowWall + 6L * dayMs)
        )
        val afterRebootExpired = AkrasiaRuleMath.consumeEmergencyOverride(
            first.nextState, 6, 1_000L, nowWall + weekMs
        )
        assertTrue(afterRebootExpired.granted)
        assertEquals(6, afterRebootExpired.nextState.lastUsedBootCount)
        assertEquals(1_000L, afterRebootExpired.nextState.lastUsedElapsedMs)
    }

    @Test
    fun emergencyOverrideClampsBackwardWallJumpAfterReboot() {
        val consumed = AkrasiaRuleMath.consumeEmergencyOverride(null, 3, nowElapsed, nowWall).nextState
        val retry = AkrasiaRuleMath.overrideCooldownRemainingMs(consumed, 4, 100L, nowWall - 20L * dayMs)
        assertEquals(weekMs, retry)
    }

    @Test
    fun invalidInputsAreRejectedCleanly() {
        assertThrowsIllegalArg { RuleChange.AppTierChange("   ", AppTier.OPEN, AppTier.BLOCKED) }
        assertThrowsIllegalArg { RuleChange.QuotaLimitChange("com.a", -1L, 10L) }
        assertThrowsIllegalArg { RuleChange.LockWindowChange("w1", -1, 60) }
        assertThrowsIllegalArg { RuleChange.LockWindowChange("w1", 60, 1441) }
        assertThrowsIllegalArg { AkrasiaRuleMath.evaluateChange("   ", RuleChange.StrictModeChange(false, true), nowWall) }
        assertThrowsIllegalArg { AkrasiaRuleMath.promoteDueChanges(emptyList(), -1L) }
        assertThrowsIllegalArg { AkrasiaRuleMath.consumeEmergencyOverride(null, 1, nowElapsed, nowWall, windowMs = 0L) }
        assertThrowsIllegalArg {
            AkrasiaRuleMath.consumeEmergencyOverride(null, 1, nowElapsed, nowWall, windowMs = AkrasiaRuleMath.MAX_DELAY_MS + 1L)
        }
    }

    private fun assertThrowsIllegalArg(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
