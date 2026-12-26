package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownMathTest {
    private val unset = -1
    private val hour = 3_600_000L
    private val max = 24 * hour

    private fun remaining(
        recBoot: Int = 7, curBoot: Int = 7,
        targetElapsed: Long, targetWall: Long,
        nowElapsed: Long, nowWall: Long,
        duration: Long = hour
    ) = CooldownMath.remainingMs(
        recBoot, curBoot, unset, targetElapsed, targetWall,
        startedWallMs = targetWall - duration, durationMs = duration, maxDurationMs = max,
        nowElapsedMs = nowElapsed, nowWallMs = nowWall
    )

    @Test fun normalCountdown() {
        // started at elapsed 1000, wall 10_000; 10 minutes later
        val r = remaining(targetElapsed = 1_000 + hour, targetWall = 10_000 + hour,
            nowElapsed = 1_000 + 600_000, nowWall = 10_000 + 600_000)
        assertEquals(hour - 600_000, r)
    }

    @Test fun deepSleepElapsedAdvanceCompletes() {
        val r = remaining(targetElapsed = 1_000 + hour, targetWall = 10_000 + hour,
            nowElapsed = 1_000 + hour + 5, nowWall = 10_000 + 10)
        assertEquals(0L, r)
    }

    @Test fun sameBootIgnoresWallClockTamper() {
        // wall clock set a day forward must not shorten monotonic countdown
        val r = remaining(targetElapsed = 1_000 + hour, targetWall = 10_000 + hour,
            nowElapsed = 1_000, nowWall = 10_000 + 24 * hour)
        assertEquals(hour, r)
    }

    @Test fun rebootUsesWallClockFallback() {
        // BOOT_COUNT incremented, elapsedRealtime reset to small value
        val r = remaining(recBoot = 7, curBoot = 8, targetElapsed = 5_000_000, targetWall = 10_000 + hour,
            nowElapsed = 100, nowWall = 10_000 + 30 * 60_000L)
        assertEquals(30 * 60_000L, r)
    }

    @Test fun rebootAfterExpiryIsZero() {
        val r = remaining(recBoot = 7, curBoot = 8, targetElapsed = 5_000_000, targetWall = 10_000 + hour,
            nowElapsed = 100, nowWall = 10_000 + 2 * hour)
        assertEquals(0L, r)
    }

    @Test fun backwardWallClockJumpAfterRebootClampedToDuration() {
        val r = remaining(recBoot = 7, curBoot = 8, targetElapsed = 5_000_000, targetWall = 10_000 + hour,
            nowElapsed = 100, nowWall = 10_000 - 30 * hour)
        assertEquals(max, r)
    }

    @Test fun unsetBootCountFallsBackToWall() {
        val r = remaining(recBoot = unset, curBoot = 8, targetElapsed = 1_000 + hour, targetWall = 10_000 + hour,
            nowElapsed = 1_000, nowWall = 10_000 + hour - 1_000)
        assertEquals(1_000L, r)
    }

    @Test fun wallFallbackUsesStartedPlusDurationWhenTargetMissing() {
        assertEquals(500L, CooldownMath.wallRemainingMs(0L, 1_000L, 1_000L, max, 1_500L))
        assertEquals(0L, CooldownMath.wallRemainingMs(0L, 0L, 1_000L, max, 1_500L))
    }

    @Test fun ratchetRejectsShorterAndEqualDurations() {
        assertFalse(CooldownMath.isUpwardRatchet(hour, 6 * hour))
        assertFalse(CooldownMath.isUpwardRatchet(6 * hour, 6 * hour))
    }

    @Test fun ratchetAcceptsLongerDuration() {
        assertTrue(CooldownMath.isUpwardRatchet(12 * hour, 6 * hour))
    }

    @Test fun zeroTargetElapsedFallsBackToWallClockOnSameBoot() {
        val rem = remaining(
            recBoot = 7,
            curBoot = 7,
            targetElapsed = 0L,
            targetWall = 1_000_000L + 2 * hour,
            nowElapsed = 500_000L,
            nowWall = 1_000_000L
        )
        assertEquals(2 * hour, rem)
    }

    @Test fun computeAdditiveEndMsAddsStrictlyOnTopOfRemainingAndRespectsCap() {
        val minute = 60_000L
        val now = 100_000L
        // 1h 58m remaining + 2h extend -> 3h 58m (now + 238m), never resets to now + 120m
        assertEquals(
            now + 238L * minute,
            CooldownMath.computeAdditiveEndMs(now + 118L * minute, now, 120L * minute, max)
        )
        // Expired existing deadline starts from now + addedDuration
        assertEquals(
            now + hour,
            CooldownMath.computeAdditiveEndMs(now - 5_000L, now, hour, max)
        )
        // Caps cleanly at now + maxDurationMs
        assertEquals(
            now + max,
            CooldownMath.computeAdditiveEndMs(now + max - minute, now, hour, max)
        )
    }
}
