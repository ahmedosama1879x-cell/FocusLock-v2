package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PrivateDnsPolicyMathTest {

    private val now = 1_700_000_000_000L
    private val oneHourMs = 60L * 60L * 1_000L
    private val thirtyDaysMs = 30L * 24L * 60L * 60L * 1_000L

    @Test
    fun acceptsValidNextDnsControlDAndAdGuardHostnamesAndNormalizesToLowercase() {
        val cases = mapOf(
            "abc123.dns.nextdns.io" to "abc123.dns.nextdns.io",
            "  ABC123.DNS.NextDNS.IO  " to "abc123.dns.nextdns.io",
            "family.adguard-dns.com" to "family.adguard-dns.com",
            "p0.freedns.controld.com" to "p0.freedns.controld.com",
            "1dot1dot1dot1.cloudflare-dns.com" to "1dot1dot1dot1.cloudflare-dns.com",
            "a.b.co" to "a.b.co",
            "dns-1.sub-2.example.org" to "dns-1.sub-2.example.org"
        )

        for ((raw, expected) in cases) {
            val result = PrivateDnsPolicyMath.validateDotHostname(raw)
            assertTrue("Expected valid hostname for '$raw'", result.isValid)
            assertEquals(expected, result.normalizedHost)
            assertNull(result.errorReason)
        }
    }

    @Test
    fun acceptsExactRfc1123BoundaryLengthsForLabelsAndTotalHostname() {
        val label63 = "a".repeat(63)
        val validLabelResult = PrivateDnsPolicyMath.validateDotHostname("$label63.nextdns.io")
        assertTrue(validLabelResult.isValid)
        assertEquals("$label63.nextdns.io", validLabelResult.normalizedHost)

        // 63 + 1 + 63 + 1 + 63 + 1 + 61 = 253 chars total
        val host253 = "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(58)}.io"
        assertEquals(253, host253.length)
        val valid253 = PrivateDnsPolicyMath.validateDotHostname(host253)
        assertTrue(valid253.isValid)
        assertEquals(host253, valid253.normalizedHost)
    }

    @Test
    fun rejectsMalformedEmptySpacesUrlsIpLiteralsUnderscoresAndInvalidBounds() {
        val label64 = "a".repeat(64)
        // 63 + 1 + 63 + 1 + 63 + 1 + 59 + 1 + 2 = 254 chars total
        val host254 = "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(59)}.io"
        assertEquals(254, host254.length)

        val invalidHosts = listOf(
            "",
            "   ",
            "dns.nextdns .io",
            "abc123.dns.nextdns.io\t",
            "https://dns.nextdns.io",
            "http://dns.adguard-dns.com",
            "dns.nextdns.io/path",
            "dns.nextdns.io:853",
            "dns.nextdns.io?query=1",
            "dns.nextdns.io#frag",
            "1.1.1.1",
            "8.8.8.8",
            "192.168.0.1",
            "2606:4700:4700::1111",
            "[::1]",
            "dns.123",
            "dns.nextdns.io.",
            ".dns.nextdns.io",
            "dns..nextdns.io",
            "my_host.dns.nextdns.io",
            "-abc.nextdns.io",
            "abc-.nextdns.io",
            "abc.-def.io",
            "abc.def-.io",
            "localhost",
            "nextdns",
            "$label64.nextdns.io",
            host254,
            "café.nextdns.io"
        )

        for (raw in invalidHosts) {
            val result = PrivateDnsPolicyMath.validateDotHostname(raw)
            assertFalse("Expected invalid hostname for '$raw'", result.isValid)
            assertNull("Expected null normalizedHost for '$raw'", result.normalizedHost)
            assertTrue("Expected non-blank errorReason for '$raw'", !result.errorReason.isNullOrBlank())
        }
    }

    @Test
    fun strictHostMatchingObservedStateReturnsNoOpWhetherLockedOrUnlocked() {
        val unlocked = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "ABC123.dns.nextdns.io",
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "abc123.dns.nextdns.io",
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, unlocked.action)
        assertEquals("abc123.dns.nextdns.io", unlocked.targetHost)
        assertFalse(unlocked.isLockActive)
        assertFalse(unlocked.tamperDetected)

        val locked = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "abc123.dns.nextdns.io",
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "  ABC123.DNS.NEXTDNS.IO ",
            lockUntilMillis = now + oneHourMs,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, locked.action)
        assertEquals("abc123.dns.nextdns.io", locked.targetHost)
        assertTrue(locked.isLockActive)
        assertFalse(locked.tamperDetected)
    }

    @Test
    fun strictHostMismatchWhenUnlockedEmitsApplyStrictHost() {
        val fromOpportunistic = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "Family.AdGuard-DNS.com",
            observedMode = PrivateDnsMode.OPPORTUNISTIC,
            observedHost = null,
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.APPLY_STRICT_HOST, fromOpportunistic.action)
        assertEquals("family.adguard-dns.com", fromOpportunistic.targetHost)
        assertFalse(fromOpportunistic.isLockActive)
        assertFalse(fromOpportunistic.tamperDetected)

        val fromWrongHostAfterLockExpiry = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "family.adguard-dns.com",
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "dns.google",
            lockUntilMillis = now, // exact boundary => expired
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.APPLY_STRICT_HOST, fromWrongHostAfterLockExpiry.action)
        assertEquals("family.adguard-dns.com", fromWrongHostAfterLockExpiry.targetHost)
        assertFalse(fromWrongHostAfterLockExpiry.isLockActive)
        assertFalse(fromWrongHostAfterLockExpiry.tamperDetected)
    }

    @Test
    fun strictHostDriftWhileLockedEmitsFlagTamperAndReapply() {
        val tamperedToOff = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "abc123.dns.nextdns.io",
            observedMode = PrivateDnsMode.OFF,
            observedHost = null,
            lockUntilMillis = now + 1L,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY, tamperedToOff.action)
        assertEquals("abc123.dns.nextdns.io", tamperedToOff.targetHost)
        assertTrue(tamperedToOff.isLockActive)
        assertTrue(tamperedToOff.tamperDetected)

        val tamperedToDifferentHost = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "abc123.dns.nextdns.io",
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "dns.google",
            lockUntilMillis = now + oneHourMs,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY, tamperedToDifferentHost.action)
        assertEquals("abc123.dns.nextdns.io", tamperedToDifferentHost.targetHost)
        assertTrue(tamperedToDifferentHost.isLockActive)
        assertTrue(tamperedToDifferentHost.tamperDetected)
    }

    @Test
    fun strictHostWithInvalidDesiredHostSafelyReturnsNoOp() {
        val decision = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = "https://1.1.1.1",
            observedMode = PrivateDnsMode.OPPORTUNISTIC,
            observedHost = null,
            lockUntilMillis = now + oneHourMs,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, decision.action)
        assertNull(decision.targetHost)
        assertFalse(decision.tamperDetected)
    }

    @Test
    fun opportunisticAndOffModesClearStrictHostWhenUnlockedAndHoldWhenLocked() {
        val clearFromOpportunistic = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OPPORTUNISTIC,
            desiredHost = null,
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "abc123.dns.nextdns.io",
            lockUntilMillis = now - 1L,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC, clearFromOpportunistic.action)
        assertNull(clearFromOpportunistic.targetHost)
        assertFalse(clearFromOpportunistic.isLockActive)
        assertFalse(clearFromOpportunistic.tamperDetected)

        val clearFromOffDesired = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OFF,
            desiredHost = null,
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "abc123.dns.nextdns.io",
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC, clearFromOffDesired.action)
        assertNull(clearFromOffDesired.targetHost)

        val opportunisticFromObservedOff = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OPPORTUNISTIC,
            desiredHost = null,
            observedMode = PrivateDnsMode.OFF,
            observedHost = null,
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC, opportunisticFromObservedOff.action)

        val alreadyOpportunistic = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OPPORTUNISTIC,
            desiredHost = null,
            observedMode = PrivateDnsMode.OPPORTUNISTIC,
            observedHost = null,
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, alreadyOpportunistic.action)

        val alreadyOff = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OFF,
            desiredHost = null,
            observedMode = PrivateDnsMode.OFF,
            observedHost = null,
            lockUntilMillis = null,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, alreadyOff.action)

        val blockedWhileLocked = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.OPPORTUNISTIC,
            desiredHost = null,
            observedMode = PrivateDnsMode.STRICT_HOST,
            observedHost = "abc123.dns.nextdns.io",
            lockUntilMillis = now + oneHourMs,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.NO_OP, blockedWhileLocked.action)
        assertTrue(blockedWhileLocked.isLockActive)
        assertFalse(blockedWhileLocked.tamperDetected)
    }

    @Test
    fun boundedLockDurationAcceptsValidRangeAndHardRejectsZeroNegativeOrOver30Days() {
        assertEquals(thirtyDaysMs, PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS)

        assertTrue(PrivateDnsPolicyMath.isValidLockDuration(1L))
        assertTrue(PrivateDnsPolicyMath.isValidLockDuration(thirtyDaysMs))
        assertFalse(PrivateDnsPolicyMath.isValidLockDuration(0L))
        assertFalse(PrivateDnsPolicyMath.isValidLockDuration(-1_000L))
        assertFalse(PrivateDnsPolicyMath.isValidLockDuration(thirtyDaysMs + 1L))
        assertFalse(PrivateDnsPolicyMath.isValidLockDuration(Long.MAX_VALUE))

        assertEquals(now + 1L, PrivateDnsPolicyMath.computeLockUntilMillis(now, 1L))
        assertEquals(now + thirtyDaysMs, PrivateDnsPolicyMath.computeLockUntilMillis(now, thirtyDaysMs))

        val illegalDurations = listOf(0L, -1L, -oneHourMs, thirtyDaysMs + 1L, Long.MAX_VALUE)
        for (bad in illegalDurations) {
            try {
                PrivateDnsPolicyMath.computeLockUntilMillis(now, bad)
                fail("Expected IllegalArgumentException for lockDurationMillis=$bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun acceptsTwoLabelDotHostnamesAtMinimumDotBoundary() {
        for (host in listOf("dns.google", "CLOUDFLARE-DNS.COM", "one.one")) {
            val res = PrivateDnsPolicyMath.validateDotHostname(host)
            assertTrue("Expected valid two-label hostname for '$host'", res.isValid)
            assertEquals(host.lowercase(), res.normalizedHost)
            assertNull(res.errorReason)
        }
    }

    @Test
    fun reconcileRejectsPermanentOrOverCapLockUntilAndNegativeNowMillis() {
        val badInputs = listOf(
            (now + thirtyDaysMs + 1L) to now,
            Long.MAX_VALUE to now,
            null to -1L
        )
        for ((badLockUntil, badNow) in badInputs) {
            try {
                PrivateDnsPolicyMath.reconcile(
                    PrivateDnsMode.STRICT_HOST, "abc123.dns.nextdns.io",
                    PrivateDnsMode.OPPORTUNISTIC, null, badLockUntil, badNow
                )
                fail("Expected IllegalArgumentException for lockUntil=$badLockUntil, now=$badNow")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }

        // Exact 30-day boundary must be accepted
        val atCap = PrivateDnsPolicyMath.reconcile(
            PrivateDnsMode.STRICT_HOST, "abc123.dns.nextdns.io",
            PrivateDnsMode.OPPORTUNISTIC, null, now + thirtyDaysMs, now
        )
        assertEquals(PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY, atCap.action)
        assertTrue(atCap.isLockActive)
    }

    @Test
    fun extendLockUntilMillisAddsStrictlyOnTopOfRemainingTimeAndCapsAt30Days() {
        val minute = 60L * 1_000L
        // 1h 58m remaining + 2h extend -> 3h 58m (now + 238m), NEVER overwritten to now + 120m
        val extended = PrivateDnsPolicyMath.extendLockUntilMillis(
            existingLockUntilMillis = now + 118L * minute,
            nowMillis = now,
            addedDurationMillis = 120L * minute
        )
        assertEquals(now + 238L * minute, extended)

        // Expired existing lock starts cleanly from now + addedDuration
        val fromExpired = PrivateDnsPolicyMath.extendLockUntilMillis(
            existingLockUntilMillis = now - 5_000L,
            nowMillis = now,
            addedDurationMillis = oneHourMs
        )
        assertEquals(now + oneHourMs, fromExpired)

        // Extending beyond 30-day safety cap clamps at now + 30 days (no FOREVER)
        val capped = PrivateDnsPolicyMath.extendLockUntilMillis(
            existingLockUntilMillis = now + thirtyDaysMs - oneHourMs,
            nowMillis = now,
            addedDurationMillis = 6L * oneHourMs
        )
        assertEquals(now + thirtyDaysMs, capped)
    }

    @Test
    fun evaluateHostChangeGuardRejectsPresetSwitchAndCustomOverrideWhileLocked() {
        val lockedHost = "family.adguard-dns.com"

        val presetCloudflare = PrivateDnsPolicyMath.evaluateHostChangeGuard(
            currentLockedHost = lockedHost,
            requestedRawHost = "1dot1dot1dot1.cloudflare-dns.com",
            isLocked = true
        )
        assertFalse(presetCloudflare.isValid)
        assertNull(presetCloudflare.normalizedHost)
        assertEquals("Private DNS host is locked under Timer Lock", presetCloudflare.errorReason)

        val presetCleanBrowsing = PrivateDnsPolicyMath.evaluateHostChangeGuard(
            currentLockedHost = lockedHost,
            requestedRawHost = "family-filter-dns.cleanbrowsing.org",
            isLocked = true
        )
        assertFalse(presetCleanBrowsing.isValid)
        assertNull(presetCleanBrowsing.normalizedHost)
        assertEquals("Private DNS host is locked under Timer Lock", presetCleanBrowsing.errorReason)

        val customOverride = PrivateDnsPolicyMath.evaluateHostChangeGuard(
            currentLockedHost = lockedHost,
            requestedRawHost = "  DNS.Google  ",
            isLocked = true
        )
        assertFalse(customOverride.isValid)
        assertNull(customOverride.normalizedHost)
        assertEquals("Private DNS host is locked under Timer Lock", customOverride.errorReason)
    }

    @Test
    fun evaluateHostChangeGuardAllowsSameLockedHostReconcileAndUpwardExtensionWhileLocked() {
        val lockedHost = "family.adguard-dns.com"

        // Same host (case/whitespace insensitive) is allowed while locked for re-apply / upward extension
        val sameHost = PrivateDnsPolicyMath.evaluateHostChangeGuard(
            currentLockedHost = lockedHost,
            requestedRawHost = "  FAMILY.AdGuard-DNS.com  ",
            isLocked = true
        )
        assertTrue(sameHost.isValid)
        assertEquals(lockedHost, sameHost.normalizedHost)
        assertNull(sameHost.errorReason)

        // Unlocked host change is allowed
        val unlockedSwitch = PrivateDnsPolicyMath.evaluateHostChangeGuard(
            currentLockedHost = lockedHost,
            requestedRawHost = "1dot1dot1dot1.cloudflare-dns.com",
            isLocked = false
        )
        assertTrue(unlockedSwitch.isValid)
        assertEquals("1dot1dot1dot1.cloudflare-dns.com", unlockedSwitch.normalizedHost)
        assertNull(unlockedSwitch.errorReason)

        // Reconciling the already-locked host re-asserts it when observed state drifts
        val drifted = PrivateDnsPolicyMath.reconcile(
            desiredMode = PrivateDnsMode.STRICT_HOST,
            desiredHost = lockedHost,
            observedMode = PrivateDnsMode.OPPORTUNISTIC,
            observedHost = null,
            lockUntilMillis = now + oneHourMs,
            nowMillis = now
        )
        assertEquals(PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY, drifted.action)
        assertEquals(lockedHost, drifted.targetHost)
        assertTrue(drifted.isLockActive)
        assertTrue(drifted.tamperDetected)

        // Upward Timer Lock extension adds strictly on top of active lock while keeping the locked host
        val extendedUntil = PrivateDnsPolicyMath.extendLockUntilMillis(
            existingLockUntilMillis = now + oneHourMs,
            nowMillis = now,
            addedDurationMillis = 6L * oneHourMs
        )
        assertEquals(now + 7L * oneHourMs, extendedUntil)
    }
}
