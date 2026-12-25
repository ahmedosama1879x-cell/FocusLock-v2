package com.focuslock.app.domain

import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Pure JVM recovery hashing + lockout math (no android.* dependencies). */
object RecoveryMath {
    const val PBKDF2_ITERATIONS = 100_000
    const val KEY_LENGTH_BITS = 256
    const val ALGO_PBKDF2_SHA256 = "PBKDF2WithHmacSHA256_100k"
    const val ALGO_ITERATED_SHA256 = "IteratedSHA256_100k"
    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 15L * 60L * 1_000L

    fun deriveVerifier(
        normalizedChars: CharArray,
        salt: ByteArray,
        requestedAlgo: String?,
        iterations: Int = PBKDF2_ITERATIONS
    ): Pair<String, ByteArray> {
        if (requestedAlgo == ALGO_ITERATED_SHA256) {
            return ALGO_ITERATED_SHA256 to deriveIteratedSha256(normalizedChars, salt, iterations)
        }
        return try {
            val spec = PBEKeySpec(normalizedChars, salt, iterations, KEY_LENGTH_BITS)
            try {
                val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                ALGO_PBKDF2_SHA256 to factory.generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        } catch (e: NoSuchAlgorithmException) {
            if (requestedAlgo == ALGO_PBKDF2_SHA256) throw e
            ALGO_ITERATED_SHA256 to deriveIteratedSha256(normalizedChars, salt, iterations)
        }
    }

    fun deriveIteratedSha256(
        normalizedChars: CharArray,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = ByteArray(normalizedChars.size) { idx -> normalizedChars[idx].code.toByte() }
        return try {
            digest.update(salt)
            digest.update(keyBytes)
            var hash = digest.digest()
            for (i in 1 until iterations) {
                digest.reset()
                digest.update(salt)
                digest.update(hash)
                hash = digest.digest()
            }
            hash
        } finally {
            keyBytes.fill(0)
        }
    }

    /** Constant-time comparison of expected vs derived verifier bytes. */
    fun constantTimeEquals(expected: ByteArray, derived: ByteArray): Boolean =
        MessageDigest.isEqual(expected, derived)

    fun verify(
        normalizedChars: CharArray,
        salt: ByteArray,
        expectedHash: ByteArray,
        algo: String?,
        iterations: Int = PBKDF2_ITERATIONS
    ): Boolean {
        val derived = deriveVerifier(normalizedChars, salt, algo, iterations).second
        val ok = constantTimeEquals(expectedHash, derived)
        derived.fill(0)
        return ok
    }

    fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    fun hexToBytes(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** Lockout triggers on every 5th consecutive failure. */
    fun shouldTriggerLockout(newFailedAttempts: Int): Boolean =
        newFailedAttempts >= MAX_FAILED_ATTEMPTS && (newFailedAttempts % MAX_FAILED_ATTEMPTS == 0)

    fun attemptsRemaining(newFailedAttempts: Int): Int =
        MAX_FAILED_ATTEMPTS - (newFailedAttempts % MAX_FAILED_ATTEMPTS)

    fun lockoutRemainingMs(
        lockoutBootCount: Int,
        currentBootCount: Int,
        bootCountUnset: Int,
        targetElapsedMs: Long,
        targetWallMs: Long,
        nowElapsedMs: Long,
        nowWallMs: Long
    ): Long {
        if (targetElapsedMs <= 0L && targetWallMs <= 0L) return 0L
        val sameBoot = lockoutBootCount != bootCountUnset && currentBootCount == lockoutBootCount
        return if (sameBoot) {
            (targetElapsedMs - nowElapsedMs).coerceAtLeast(0L)
        } else {
            (targetWallMs - nowWallMs).coerceIn(0L, LOCKOUT_DURATION_MS)
        }
    }
}
