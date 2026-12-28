package com.focuslock.app.domain.shield

/** Pure-JVM M20 strict Private DNS plan with an auto-reverting 10-minute Captive Wi-Fi Login Pass. */
object PrivateDnsGuardPolicy {
    const val STRICT_HOST = "adult-filter-dns.cleanbrowsing.org"
    const val CAPTIVE_PASS_MS = 10 * 60_000L

    data class Plan(val host: String, val disallowConfigPrivateDns: Boolean, val passActive: Boolean)

    fun passExpiry(nowMs: Long): Long = nowMs + CAPTIVE_PASS_MS

    /** A pass is active only strictly before expiry AND never longer than the max window from now. */
    fun isPassActive(nowMs: Long, passUntilMs: Long): Boolean =
        passUntilMs > nowMs && passUntilMs - nowMs <= CAPTIVE_PASS_MS

    /** During a pass the restriction is lifted; on expiry the plan reverts to Strict + restriction. */
    fun plan(nowMs: Long, passUntilMs: Long): Plan {
        val pass = isPassActive(nowMs, passUntilMs)
        return Plan(STRICT_HOST, disallowConfigPrivateDns = !pass, passActive = pass)
    }
}
