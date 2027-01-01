package com.focuslock.app.domain.shield

/**
 * Pure-JVM M20.2 strict Private DNS plan with an auto-reverting 5-minute "Network Login / Captive Portal" lease.
 * `DISALLOW_CONFIG_PRIVATE_DNS` is NEVER lifted by a lease; only the DNS mode switches to opportunistic.
 */
object PrivateDnsGuardPolicy {
    const val STRICT_HOST = "adult-filter-dns.cleanbrowsing.org"
    const val CAPTIVE_PASS_MS = 5 * 60_000L

    /** @param opportunistic true only while a lease is active (switches mode, never the restriction). */
    data class Plan(
        val host: String,
        val disallowConfigPrivateDns: Boolean,
        val passActive: Boolean,
        val opportunistic: Boolean = passActive
    )

    fun passExpiry(nowMs: Long): Long = nowMs + CAPTIVE_PASS_MS

    /** A lease is active only strictly before expiry AND never longer than the max window from now. */
    fun isPassActive(nowMs: Long, passUntilMs: Long): Boolean =
        passUntilMs > nowMs && passUntilMs - nowMs <= CAPTIVE_PASS_MS

    /** Lease needs reverting when one was stored (> 0) and is no longer active (expired or implausibly far out). */
    fun needsRevert(nowMs: Long, passUntilMs: Long): Boolean = passUntilMs != 0L && !isPassActive(nowMs, passUntilMs)

    fun plan(nowMs: Long, passUntilMs: Long): Plan {
        val pass = isPassActive(nowMs, passUntilMs)
        return Plan(STRICT_HOST, disallowConfigPrivateDns = true, passActive = pass, opportunistic = pass)
    }
}
