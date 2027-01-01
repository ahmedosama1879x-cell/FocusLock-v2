package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BingeVelocityMathTest {

    private val minute = 60_000L
    private val hour = 60L * minute
    private val now = 100_000_000L

    @Test
    fun emptyListAndBelowThresholdEventsDoNotTrigger() {
        val emptyDecision = BingeVelocityMath.evaluate(emptyList(), nowMs = now)
        assertFalse(emptyDecision.triggered)
        assertEquals(0L, emptyDecision.recommendedCooldownMs)
        assertFalse(emptyDecision.suggestGrayscale)
        assertEquals(0, emptyDecision.unlockCount)
        assertEquals(0, emptyDecision.switchCount)
        assertEquals(0, emptyDecision.redAttemptCount)
        assertNull(emptyDecision.triggerReason)

        val belowThreshold = BingeVelocityMath.evaluate(
            events = listOf(
                BingeEvent(EventType.UNLOCK, now - 9 * minute),
                BingeEvent(EventType.UNLOCK, now - 5 * minute),
                BingeEvent(EventType.UNLOCK, now - 1 * minute),
                BingeEvent(EventType.YELLOW_SWITCH, now - 3 * minute),
                BingeEvent(EventType.YELLOW_SWITCH, now - 2 * minute),
                BingeEvent(EventType.RED_ATTEMPT, now - 4 * minute)
            ),
            nowMs = now
        )
        assertFalse(belowThreshold.triggered)
        assertEquals(0L, belowThreshold.recommendedCooldownMs)
        assertFalse(belowThreshold.suggestGrayscale)
        assertEquals(3, belowThreshold.unlockCount)
        assertEquals(2, belowThreshold.switchCount)
        assertEquals(1, belowThreshold.redAttemptCount)
        assertNull(belowThreshold.triggerReason)
    }

    @Test
    fun shortUnlocksAtThresholdTriggersWithExplainableReason() {
        val events = listOf(
            BingeEvent(EventType.UNLOCK, now - 9 * minute),
            BingeEvent(EventType.UNLOCK, now - 6 * minute),
            BingeEvent(EventType.UNLOCK, now - 3 * minute),
            BingeEvent(EventType.UNLOCK, now)
        )
        val decision = BingeVelocityMath.evaluate(events, nowMs = now)
        assertTrue(decision.triggered)
        assertEquals(15 * minute, decision.recommendedCooldownMs)
        assertTrue(decision.suggestGrayscale)
        assertEquals(4, decision.unlockCount)
        assertEquals(0, decision.switchCount)
        assertEquals("4 unlocks in 10 min", decision.triggerReason)
    }

    @Test
    fun rapidYellowSwitchesAtThresholdTriggersWithExplainableReason() {
        val events = listOf(
            BingeEvent(EventType.YELLOW_SWITCH, now - 8 * minute),
            BingeEvent(EventType.YELLOW_SWITCH, now - 4 * minute),
            BingeEvent(EventType.YELLOW_SWITCH, now - 1 * minute)
        )
        val decision = BingeVelocityMath.evaluate(events, nowMs = now)
        assertTrue(decision.triggered)
        assertEquals(15 * minute, decision.recommendedCooldownMs)
        assertTrue(decision.suggestGrayscale)
        assertEquals(0, decision.unlockCount)
        assertEquals(3, decision.switchCount)
        assertEquals("3 rapid app switches in 10 min", decision.triggerReason)
    }

    @Test
    fun repeatedRedAttemptsTriggerCircuitBreaker() {
        val events = listOf(
            BingeEvent(EventType.RED_ATTEMPT, now - 5 * minute),
            BingeEvent(EventType.RED_ATTEMPT, now - 1 * minute)
        )
        val decision = BingeVelocityMath.evaluate(events, nowMs = now)
        assertTrue(decision.triggered)
        assertEquals(15 * minute, decision.recommendedCooldownMs)
        assertTrue(decision.suggestGrayscale)
        assertEquals(2, decision.redAttemptCount)
        assertEquals("2 blocked app attempts in 10 min", decision.triggerReason)
    }

    @Test
    fun exactWindowBoundariesOutOfOrderAndFutureSkewAreHandledSafely() {
        val windowMs = 10 * minute
        val events = listOf(
            // Future-skewed timestamps must be ignored.
            BingeEvent(EventType.UNLOCK, now + 1L),
            BingeEvent(EventType.UNLOCK, now + 60 * minute),
            // Negative timestamp must be ignored.
            BingeEvent(EventType.UNLOCK, -100L),
            // 1 ms before window start must be excluded.
            BingeEvent(EventType.UNLOCK, now - windowMs - 1L),
            // Out-of-order valid events, including exact start and exact now boundaries.
            BingeEvent(EventType.UNLOCK, now),
            BingeEvent(EventType.UNLOCK, now - windowMs),
            BingeEvent(EventType.UNLOCK, now - 5 * minute),
            BingeEvent(EventType.UNLOCK, now - 2 * minute)
        )
        val decision = BingeVelocityMath.evaluate(events, nowMs = now)
        assertTrue(decision.triggered)
        assertEquals(4, decision.unlockCount)
        assertEquals("4 unlocks in 10 min", decision.triggerReason)

        // Removing the exact-boundary event drops unlockCount to 3 (not triggered).
        val withoutBoundary = events.filterNot { it.timestampMs == now - windowMs }
        val nonTrigger = BingeVelocityMath.evaluate(withoutBoundary, nowMs = now)
        assertFalse(nonTrigger.triggered)
        assertEquals(3, nonTrigger.unlockCount)
    }

    @Test
    fun cooldownAndWindowAreClampedToBoundedMaxFourHours() {
        val excessiveConfig = BingeVelocityConfig(
            windowMs = 24 * hour,
            maxShortUnlocks = 1,
            maxRapidSwitches = 0,
            maxRedAttempts = 0,
            cooldownMs = 48 * hour
        )
        val decision = BingeVelocityMath.evaluate(
            events = listOf(BingeEvent(EventType.UNLOCK, now - 3 * hour)),
            nowMs = now,
            config = excessiveConfig
        )
        assertTrue(decision.triggered)
        assertEquals(4 * hour, decision.recommendedCooldownMs)
        assertEquals("1 unlock in 240 min", decision.triggerReason)

        val tooSmallConfig = BingeVelocityConfig(
            windowMs = 5_000L,
            maxShortUnlocks = 1,
            cooldownMs = 1_000L
        )
        val minDecision = BingeVelocityMath.evaluate(
            events = listOf(BingeEvent(EventType.YELLOW_SWITCH, now)),
            nowMs = now,
            config = tooSmallConfig.copy(maxRapidSwitches = 1)
        )
        assertTrue(minDecision.triggered)
        assertEquals(BingeVelocityMath.MIN_COOLDOWN_MS, minDecision.recommendedCooldownMs)
        assertEquals("1 rapid app switch in 1 min", minDecision.triggerReason)
    }

    @Test
    fun negativeNowAndSmallNowDoNotUnderflowOrCrash() {
        val negativeNow = BingeVelocityMath.evaluate(
            events = listOf(BingeEvent(EventType.UNLOCK, 0L)),
            nowMs = -1L
        )
        assertFalse(negativeNow.triggered)
        assertEquals(0, negativeNow.unlockCount)
        assertNull(negativeNow.triggerReason)

        // nowMs smaller than windowMs (e.g., right after boot) must clamp windowStartMs to 0L.
        val earlyBoot = BingeVelocityMath.evaluate(
            events = listOf(
                BingeEvent(EventType.RED_ATTEMPT, 1_000L),
                BingeEvent(EventType.RED_ATTEMPT, 2_000L)
            ),
            nowMs = 5_000L
        )
        assertTrue(earlyBoot.triggered)
        assertEquals(2, earlyBoot.redAttemptCount)
    }

    @Test
    fun pruneEventsKeepsOnlyInWindowNonFutureSortedAscending() {
        val events = listOf(
            BingeEvent(EventType.UNLOCK, now + 500L),
            BingeEvent(EventType.UNLOCK, now - 10 * minute - 1L),
            BingeEvent(EventType.YELLOW_SWITCH, now - 2 * minute),
            BingeEvent(EventType.UNLOCK, now - 10 * minute),
            BingeEvent(EventType.RED_ATTEMPT, now)
        )
        val pruned = BingeVelocityMath.pruneEvents(events, nowMs = now)
        assertEquals(
            listOf(
                BingeEvent(EventType.UNLOCK, now - 10 * minute),
                BingeEvent(EventType.YELLOW_SWITCH, now - 2 * minute),
                BingeEvent(EventType.RED_ATTEMPT, now)
            ),
            pruned
        )
        assertTrue(BingeVelocityMath.pruneEvents(events, nowMs = -5L).isEmpty())
    }

    @Test
    fun earlyBootIgnoresNegativeTimestampEventsInsideUnclampedWindow() {
        val events = listOf(
            BingeEvent(EventType.RED_ATTEMPT, -100L),
            BingeEvent(EventType.RED_ATTEMPT, 1_000L)
        )
        val decision = BingeVelocityMath.evaluate(events, nowMs = 5_000L)
        assertFalse(decision.triggered)
        assertEquals(1, decision.redAttemptCount)
        assertEquals(listOf(BingeEvent(EventType.RED_ATTEMPT, 1_000L)), BingeVelocityMath.pruneEvents(events, nowMs = 5_000L))
    }
}
