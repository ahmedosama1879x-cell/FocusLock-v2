package com.focuslock.app.domain

import java.util.Locale

enum class PrivateDnsMode {
    OFF,
    OPPORTUNISTIC,
    STRICT_HOST
}

enum class PrivateDnsReconcileAction {
    NO_OP,
    APPLY_STRICT_HOST,
    CLEAR_TO_OPPORTUNISTIC,
    FLAG_TAMPER_AND_REAPPLY
}

data class DotHostnameValidationResult(
    val isValid: Boolean,
    val normalizedHost: String?,
    val errorReason: String? = null
)

data class PrivateDnsReconcileDecision(
    val action: PrivateDnsReconcileAction,
    val targetHost: String?,
    val isLockActive: Boolean,
    val tamperDetected: Boolean,
    val reason: String
)

/**
 * Pure JVM Private DNS (DNS-over-TLS) policy validation and state reconciliation
 * (zero android.* dependencies).
 */
object PrivateDnsPolicyMath {

    const val MAX_LOCK_DURATION_MILLIS: Long = 30L * 24L * 60L * 60L * 1_000L
    const val MAX_HOSTNAME_LENGTH: Int = 253
    const val MAX_LABEL_LENGTH: Int = 63
    const val HOST_LOCKED_ERROR_REASON: String = "Private DNS host is locked under Timer Lock"

    private val RFC1123_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    /**
     * Validates and normalizes a DNS-over-TLS hostname per RFC 1123 / RFC 7858.
     *
     * Rejects control characters, non-ASCII characters, empty/blank inputs, spaces inside
     * the hostname, URL schemes/paths/ports, IPv4/IPv6 literals, leading/trailing/empty dots,
     * single-label hosts without a dot, underscores, labels > 63 chars, and hosts > 253 chars.
     */
    fun validateDotHostname(rawInput: String): DotHostnameValidationResult {
        if (rawInput.any { it.code < 0x20 || it.code >= 0x7F }) {
            return DotHostnameValidationResult(false, null, "Hostname contains control or non-ASCII characters.")
        }
        val normalized = rawInput.trim(' ').lowercase(Locale.US)
        if (normalized.isEmpty()) {
            return DotHostnameValidationResult(false, null, "Hostname must not be empty.")
        }
        if (normalized.contains("://") || normalized.contains('/') || normalized.contains(':') ||
            normalized.contains('?') || normalized.contains('#') || normalized.contains(' ') ||
            normalized.contains('_') || normalized.contains('[') || normalized.contains(']')
        ) {
            return DotHostnameValidationResult(false, null, "Bare DoT hostname required (no scheme, path, port, spaces, underscores, or IPv6).")
        }
        if (normalized.length > MAX_HOSTNAME_LENGTH || normalized.startsWith('.') || normalized.endsWith('.') || normalized.contains("..")) {
            return DotHostnameValidationResult(false, null, "Hostname violates RFC 1123 length or dot boundary constraints.")
        }
        val labels = normalized.split('.')
        if (labels.size < 2) {
            return DotHostnameValidationResult(false, null, "Hostname must contain at least two labels separated by a dot.")
        }
        if (labels.all { label -> label.all { it.isDigit() } } || labels.last().all { it.isDigit() }) {
            return DotHostnameValidationResult(false, null, "IP literals and all-numeric TLDs are not valid DoT hostnames.")
        }
        for (label in labels) {
            if (label.length > MAX_LABEL_LENGTH || !RFC1123_LABEL_REGEX.matches(label)) {
                return DotHostnameValidationResult(false, null, "Invalid RFC 1123 DNS label '$label'.")
            }
        }
        return DotHostnameValidationResult(true, normalized, null)
    }

    /**
     * Rejects any attempt to change the configured strict DoT hostname while Private DNS is
     * Timer-Locked (`isLocked == true` and normalized requested host != normalized locked host).
     * Same-host re-apply/extension and unlocked host changes are allowed.
     */
    fun evaluateHostChangeGuard(
        currentLockedHost: String?,
        requestedRawHost: String,
        isLocked: Boolean
    ): DotHostnameValidationResult {
        val validation = validateDotHostname(requestedRawHost)
        if (!validation.isValid || validation.normalizedHost == null) return validation
        val normalizedCurrent = currentLockedHost?.trim(' ')?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (isLocked && normalizedCurrent != null && validation.normalizedHost != normalizedCurrent) {
            return DotHostnameValidationResult(false, null, HOST_LOCKED_ERROR_REASON)
        }
        return validation
    }

    /**
     * Returns true iff [lockDurationMillis] is strictly positive and within the 30-day hard cap.
     */
    fun isValidLockDuration(lockDurationMillis: Long): Boolean =
        lockDurationMillis > 0L && lockDurationMillis <= MAX_LOCK_DURATION_MILLIS

    /**
     * Computes a bounded lock expiration timestamp, hard-rejecting permanent, zero, negative,
     * overflowing, or >30-day lock durations.
     */
    fun computeLockUntilMillis(nowMillis: Long, lockDurationMillis: Long): Long {
        require(nowMillis >= 0L) { "nowMillis must be >= 0" }
        require(isValidLockDuration(lockDurationMillis)) {
            "lockDurationMillis must be in 1..$MAX_LOCK_DURATION_MILLIS, got $lockDurationMillis"
        }
        require(Long.MAX_VALUE - nowMillis >= lockDurationMillis) {
            "lockUntilMillis would overflow Long.MAX_VALUE"
        }
        return nowMillis + lockDurationMillis
    }

    /**
     * Truly additive Private DNS lock extension: computes
     * `min(max(clampedExisting ?: nowMillis, nowMillis) + addedDurationMillis, nowMillis + MAX_LOCK_DURATION_MILLIS)`
     * so remaining lock time is never lost or overwritten by `nowMillis + addedDurationMillis`.
     */
    fun extendLockUntilMillis(
        existingLockUntilMillis: Long?,
        nowMillis: Long,
        addedDurationMillis: Long
    ): Long {
        require(nowMillis >= 0L) { "nowMillis must be >= 0" }
        require(isValidLockDuration(addedDurationMillis)) {
            "addedDurationMillis must be in 1..$MAX_LOCK_DURATION_MILLIS, got $addedDurationMillis"
        }
        val capUntil = if (Long.MAX_VALUE - nowMillis >= MAX_LOCK_DURATION_MILLIS) {
            nowMillis + MAX_LOCK_DURATION_MILLIS
        } else {
            Long.MAX_VALUE
        }
        val baseUntil = if (existingLockUntilMillis != null && existingLockUntilMillis > nowMillis) {
            minOf(existingLockUntilMillis, capUntil)
        } else {
            nowMillis
        }
        val rawExtended = if (Long.MAX_VALUE - baseUntil >= addedDurationMillis) {
            baseUntil + addedDurationMillis
        } else {
            Long.MAX_VALUE
        }
        return minOf(rawExtended, capUntil)
    }

    /**
     * Reconciles the desired Private DNS policy against observed OS state and active lock state.
     *
     * Hard-rejects negative [nowMillis] and any unbounded [lockUntilMillis] exceeding the
     * 30-day maximum cap relative to [nowMillis].
     */
    fun reconcile(
        desiredMode: PrivateDnsMode,
        desiredHost: String?,
        observedMode: PrivateDnsMode,
        observedHost: String?,
        lockUntilMillis: Long?,
        nowMillis: Long
    ): PrivateDnsReconcileDecision {
        require(nowMillis >= 0L) { "nowMillis must be >= 0" }
        if (lockUntilMillis != null && lockUntilMillis > nowMillis) {
            require(lockUntilMillis - nowMillis <= MAX_LOCK_DURATION_MILLIS) {
                "lockUntilMillis exceeds maximum bounded cap of $MAX_LOCK_DURATION_MILLIS ms"
            }
        }

        val isLockActive = lockUntilMillis != null && nowMillis < lockUntilMillis
        val normalizedObservedHost = observedHost
            ?.trim(' ')
            ?.lowercase(Locale.US)
            ?.takeIf { it.isNotEmpty() }

        return when (desiredMode) {
            PrivateDnsMode.STRICT_HOST -> reconcileStrictHost(
                desiredHost = desiredHost,
                observedMode = observedMode,
                normalizedObservedHost = normalizedObservedHost,
                isLockActive = isLockActive
            )

            PrivateDnsMode.OPPORTUNISTIC -> reconcileOpportunistic(
                observedMode = observedMode,
                isLockActive = isLockActive
            )

            PrivateDnsMode.OFF -> reconcileOff(
                observedMode = observedMode,
                isLockActive = isLockActive
            )
        }
    }

    private fun reconcileStrictHost(
        desiredHost: String?,
        observedMode: PrivateDnsMode,
        normalizedObservedHost: String?,
        isLockActive: Boolean
    ): PrivateDnsReconcileDecision {
        val validation = validateDotHostname(desiredHost ?: "")
        val targetHost = validation.normalizedHost
        if (!validation.isValid || targetHost == null) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = null,
                isLockActive = isLockActive,
                tamperDetected = false,
                reason = validation.errorReason ?: "Invalid desired DoT hostname."
            )
        }

        if (observedMode == PrivateDnsMode.STRICT_HOST && normalizedObservedHost == targetHost) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = targetHost,
                isLockActive = isLockActive,
                tamperDetected = false,
                reason = "Observed Private DNS already matches strict host."
            )
        }

        return if (isLockActive) {
            PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY,
                targetHost = targetHost,
                isLockActive = true,
                tamperDetected = true,
                reason = "Observed Private DNS drifted while lock is active."
            )
        } else {
            PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.APPLY_STRICT_HOST,
                targetHost = targetHost,
                isLockActive = false,
                tamperDetected = false,
                reason = "Applying desired strict DoT hostname."
            )
        }
    }

    private fun reconcileOpportunistic(
        observedMode: PrivateDnsMode,
        isLockActive: Boolean
    ): PrivateDnsReconcileDecision {
        if (observedMode == PrivateDnsMode.OPPORTUNISTIC) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = null,
                isLockActive = isLockActive,
                tamperDetected = false,
                reason = "Observed Private DNS is already opportunistic."
            )
        }
        if (isLockActive) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = null,
                isLockActive = true,
                tamperDetected = false,
                reason = "Lock active; refusing to clear Private DNS early."
            )
        }
        return PrivateDnsReconcileDecision(
            action = PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC,
            targetHost = null,
            isLockActive = false,
            tamperDetected = false,
            reason = "Clearing Private DNS back to opportunistic mode."
        )
    }

    private fun reconcileOff(
        observedMode: PrivateDnsMode,
        isLockActive: Boolean
    ): PrivateDnsReconcileDecision {
        if (observedMode != PrivateDnsMode.STRICT_HOST) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = null,
                isLockActive = isLockActive,
                tamperDetected = false,
                reason = "No managed strict host active to clear."
            )
        }
        if (isLockActive) {
            return PrivateDnsReconcileDecision(
                action = PrivateDnsReconcileAction.NO_OP,
                targetHost = null,
                isLockActive = true,
                tamperDetected = false,
                reason = "Lock active; refusing to clear strict host early."
            )
        }
        return PrivateDnsReconcileDecision(
            action = PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC,
            targetHost = null,
            isLockActive = false,
            tamperDetected = false,
            reason = "Clearing managed strict host to opportunistic mode."
        )
    }
}
