package com.focuslock.app.domain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryMathTest {
    private val unset = -1
    private val lock = RecoveryMath.LOCKOUT_DURATION_MS
    private val salt = ByteArray(16) { it.toByte() }
    private val key = "ABCD1234EFGH5678".toCharArray()

    @Test fun pbkdf2ValidKeyVerifies() {
        val (algo, hash) = RecoveryMath.deriveVerifier(key.copyOf(), salt, null)
        assertEquals(RecoveryMath.ALGO_PBKDF2_SHA256, algo)
        assertEquals(32, hash.size)
        assertTrue(RecoveryMath.verify(key.copyOf(), salt, hash, algo))
    }

    @Test fun pbkdf2InvalidKeyRejected() {
        val hash = RecoveryMath.deriveVerifier(key.copyOf(), salt, null).second
        assertFalse(RecoveryMath.verify("ABCD1234EFGH5679".toCharArray(), salt, hash, RecoveryMath.ALGO_PBKDF2_SHA256))
    }

    @Test fun differentSaltRejected() {
        val hash = RecoveryMath.deriveVerifier(key.copyOf(), salt, null).second
        assertFalse(RecoveryMath.verify(key.copyOf(), ByteArray(16) { 9 }, hash, null))
    }

    @Test fun iteratedSha256PathVerifiesAndIsDeterministic() {
        val a = RecoveryMath.deriveVerifier(key.copyOf(), salt, RecoveryMath.ALGO_ITERATED_SHA256)
        assertEquals(RecoveryMath.ALGO_ITERATED_SHA256, a.first)
        assertTrue(RecoveryMath.verify(key.copyOf(), salt, a.second, a.first))
    }

    @Test fun constantTimeEqualsBehaves() {
        assertTrue(RecoveryMath.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertFalse(RecoveryMath.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3)))
        assertFalse(RecoveryMath.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1)))
    }

    @Test fun hexRoundTripAndInvalidHex() {
        val bytes = byteArrayOf(0, 15, -1, 127, -128)
        val hex = RecoveryMath.bytesToHex(bytes)
        assertEquals("000fff7f80", hex)
        assertArrayEquals(bytes, RecoveryMath.hexToBytes(hex))
        assertNull(RecoveryMath.hexToBytes(""))
        assertNull(RecoveryMath.hexToBytes("abc"))
        assertNull(RecoveryMath.hexToBytes("zz"))
    }

    @Test fun failedAttemptEscalationAndRemaining() {
        for (n in 1..4) {
            assertFalse(RecoveryMath.shouldTriggerLockout(n))
            assertEquals(5 - n, RecoveryMath.attemptsRemaining(n))
        }
    }

    @Test fun lockoutActivatesOnFifthAndEveryFifthFailure() {
        assertTrue(RecoveryMath.shouldTriggerLockout(5))
        assertFalse(RecoveryMath.shouldTriggerLockout(6))
        assertTrue(RecoveryMath.shouldTriggerLockout(10))
    }

    private fun lockRem(recBoot: Int, curBoot: Int, tEl: Long, tWall: Long, nEl: Long, nWall: Long) =
        RecoveryMath.lockoutRemainingMs(recBoot, curBoot, unset, tEl, tWall, nEl, nWall)

    @Test fun noLockoutWhenTargetsUnset() {
        assertEquals(0L, lockRem(unset, 3, 0, 0, 100, 100))
    }

    @Test fun lockoutCountsDownSameBootAndExpires() {
        assertEquals(lock - 60_000, lockRem(3, 3, 1_000 + lock, 50_000 + lock, 61_000, 999_999_999))
        assertEquals(0L, lockRem(3, 3, 1_000 + lock, 50_000 + lock, 1_000 + lock + 1, 0))
    }

    @Test fun lockoutAfterRebootUsesWallClockClamped() {
        assertEquals(lock / 3, lockRem(3, 4, 9_999_999, 50_000 + lock, 10, 50_000 + 2 * lock / 3))
        // backward wall-clock jump cannot exceed the lockout duration
        assertEquals(lock, lockRem(3, 4, 9_999_999, 50_000 + lock, 10, 0))
        assertEquals(0L, lockRem(3, 4, 9_999_999, 50_000 + lock, 10, 50_000 + 2 * lock))
    }

    @Test fun lockoutDurationIsExact15MinutesAndZeroElapsedStillUsesWallFallback() {
        assertEquals(900_000L, RecoveryMath.LOCKOUT_DURATION_MS)
        // Even if targetElapsedMs == 0L (e.g. restored wall-only record after reboot), targetWallMs must still enforce lockout
        assertEquals(600_000L, lockRem(3, 4, 0L, 1_000_000L + 600_000L, 10L, 1_000_000L))
    }
}
