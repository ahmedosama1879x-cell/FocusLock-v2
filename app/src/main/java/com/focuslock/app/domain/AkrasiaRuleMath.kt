package com.focuslock.app.domain

enum class AppTier(val strictnessRank: Int) {
    OPEN(0),
    YELLOW(1),
    BLOCKED(2)
}

enum class RuleDirection {
    TIGHTEN,
    LOOSEN,
    NEUTRAL
}

enum class RuleChangeOutcome {
    IMMEDIATE_APPLIED,
    PENDING_LOOSEN,
    NO_OP
}

sealed class RuleChange {
    data class AppTierChange(
        val packageName: String,
        val currentTier: AppTier,
        val proposedTier: AppTier
    ) : RuleChange() {
        init {
            require(packageName.isNotBlank()) { "packageName must not be blank" }
        }
    }

    data class QuotaLimitChange(
        val packageName: String,
        val currentLimitMs: Long,
        val proposedLimitMs: Long
    ) : RuleChange() {
        init {
            require(packageName.isNotBlank()) { "packageName must not be blank" }
            require(currentLimitMs >= 0L) { "currentLimitMs must be >= 0" }
            require(proposedLimitMs >= 0L) { "proposedLimitMs must be >= 0" }
        }
    }

    data class LockWindowChange(
        val ruleId: String,
        val currentDurationMinutes: Int,
        val proposedDurationMinutes: Int
    ) : RuleChange() {
        init {
            require(ruleId.isNotBlank()) { "ruleId must not be blank" }
            require(currentDurationMinutes in 0..AkrasiaRuleMath.MINUTES_PER_DAY) {
                "currentDurationMinutes must be in 0..${AkrasiaRuleMath.MINUTES_PER_DAY}"
            }
            require(proposedDurationMinutes in 0..AkrasiaRuleMath.MINUTES_PER_DAY) {
                "proposedDurationMinutes must be in 0..${AkrasiaRuleMath.MINUTES_PER_DAY}"
            }
        }
    }

    data class StrictModeChange(
        val currentEnabled: Boolean,
        val proposedEnabled: Boolean
    ) : RuleChange()
}

data class PendingRuleChange(
    val changeId: String,
    val change: RuleChange,
    val requestedAtWallMs: Long,
    val effectiveAtWallMs: Long
)

data class RuleChangeDecision(
    val outcome: RuleChangeOutcome,
    val direction: RuleDirection,
    val pendingChange: PendingRuleChange? = null,
    val effectiveDelayMs: Long = 0L
)

data class PromotionResult(
    val promoted: List<PendingRuleChange>,
    val remaining: List<PendingRuleChange>
)

data class EmergencyOverrideState(
    val lastUsedBootCount: Int = AkrasiaRuleMath.BOOT_COUNT_UNSET,
    val lastUsedElapsedMs: Long = 0L,
    val lastUsedWallMs: Long = 0L,
    val windowMs: Long = AkrasiaRuleMath.OVERRIDE_WINDOW_MS
)

data class EmergencyOverrideConsumeResult(
    val granted: Boolean,
    val nextState: EmergencyOverrideState,
    val retryAfterMs: Long
)

/**
 * Pure JVM asymmetric rule-change engine implementing the 7-day Akrasia Horizon
 * and budgeted emergency override token math (zero android.* dependencies).
 */
object AkrasiaRuleMath {

    const val DAY_MS: Long = 86_400_000L
    const val AKRASIA_DELAY_MS: Long = 7L * DAY_MS
    const val MAX_DELAY_MS: Long = 30L * DAY_MS
    const val OVERRIDE_WINDOW_MS: Long = 7L * DAY_MS
    const val MAX_OVERRIDES_PER_WINDOW: Int = 1
    const val BOOT_COUNT_UNSET: Int = -1
    const val MINUTES_PER_DAY: Int = 1440

    fun classifyDirection(change: RuleChange): RuleDirection = when (change) {
        is RuleChange.AppTierChange -> when {
            change.proposedTier.strictnessRank > change.currentTier.strictnessRank -> RuleDirection.TIGHTEN
            change.proposedTier.strictnessRank < change.currentTier.strictnessRank -> RuleDirection.LOOSEN
            else -> RuleDirection.NEUTRAL
        }

        is RuleChange.QuotaLimitChange -> when {
            change.proposedLimitMs < change.currentLimitMs -> RuleDirection.TIGHTEN
            change.proposedLimitMs > change.currentLimitMs -> RuleDirection.LOOSEN
            else -> RuleDirection.NEUTRAL
        }

        is RuleChange.LockWindowChange -> when {
            change.proposedDurationMinutes > change.currentDurationMinutes -> RuleDirection.TIGHTEN
            change.proposedDurationMinutes < change.currentDurationMinutes -> RuleDirection.LOOSEN
            else -> RuleDirection.NEUTRAL
        }

        is RuleChange.StrictModeChange -> when {
            !change.currentEnabled && change.proposedEnabled -> RuleDirection.TIGHTEN
            change.currentEnabled && !change.proposedEnabled -> RuleDirection.LOOSEN
            else -> RuleDirection.NEUTRAL
        }
    }

    /**
     * Evaluates a rule change:
     * - Tightening changes apply immediately (`IMMEDIATE_APPLIED`).
     * - Loosening changes enter a bounded pending queue (default 7 days, hard max 30 days).
     * - Unchanged rules return `NO_OP`.
     */
    fun evaluateChange(
        changeId: String,
        change: RuleChange,
        nowWallMs: Long,
        delayMs: Long = AKRASIA_DELAY_MS
    ): RuleChangeDecision {
        val normalizedId = changeId.trim()
        require(normalizedId.isNotEmpty()) { "changeId must not be blank" }
        require(nowWallMs >= 0L) { "nowWallMs must be >= 0" }
        require(delayMs in 1L..MAX_DELAY_MS) {
            "delayMs must be in 1..$MAX_DELAY_MS, got $delayMs"
        }
        require(Long.MAX_VALUE - nowWallMs >= delayMs) {
            "effectiveAtWallMs would overflow Long.MAX_VALUE"
        }

        return when (val direction = classifyDirection(change)) {
            RuleDirection.TIGHTEN -> RuleChangeDecision(
                outcome = RuleChangeOutcome.IMMEDIATE_APPLIED,
                direction = direction,
                pendingChange = null,
                effectiveDelayMs = 0L
            )

            RuleDirection.NEUTRAL -> RuleChangeDecision(
                outcome = RuleChangeOutcome.NO_OP,
                direction = direction,
                pendingChange = null,
                effectiveDelayMs = 0L
            )

            RuleDirection.LOOSEN -> {
                val pending = PendingRuleChange(
                    changeId = normalizedId,
                    change = change,
                    requestedAtWallMs = nowWallMs,
                    effectiveAtWallMs = nowWallMs + delayMs
                )
                RuleChangeDecision(
                    outcome = RuleChangeOutcome.PENDING_LOOSEN,
                    direction = direction,
                    pendingChange = pending,
                    effectiveDelayMs = delayMs
                )
            }
        }
    }

    /**
     * Promotes matured pending loosening changes (`nowWallMs >= effectiveAtWallMs`), capping any
     * corrupted effective timestamp to `requestedAtWallMs + MAX_DELAY_MS` (zero permanent locks).
     */
    fun promoteDueChanges(
        pending: List<PendingRuleChange>,
        nowWallMs: Long
    ): PromotionResult {
        require(nowWallMs >= 0L) { "nowWallMs must be >= 0" }
        if (pending.isEmpty()) return PromotionResult(emptyList(), emptyList())

        val promoted = ArrayList<PendingRuleChange>()
        val remaining = ArrayList<PendingRuleChange>()
        for (entry in pending) {
            val cappedEffectiveAt = if (entry.requestedAtWallMs >= 0L) {
                minOf(entry.effectiveAtWallMs, safeAdd(entry.requestedAtWallMs, MAX_DELAY_MS))
            } else {
                entry.effectiveAtWallMs
            }
            if (nowWallMs >= cappedEffectiveAt) {
                promoted.add(entry)
            } else {
                remaining.add(entry)
            }
        }
        return PromotionResult(promoted = promoted, remaining = remaining)
    }

    /** Cancels a pending rule change by normalized [changeId], preserving order of others. */
    fun cancelPending(
        pending: List<PendingRuleChange>,
        changeId: String
    ): List<PendingRuleChange> {
        val targetId = changeId.trim()
        if (targetId.isEmpty() || pending.isEmpty()) return pending
        return pending.filterNot { it.changeId.trim() == targetId }
    }

    /**
     * Remaining cooldown before the rolling 7-day emergency override token regenerates.
     * Uses monotonic elapsed-realtime on same boot and wall-clock fallback across reboots,
     * delegating directly to [CooldownMath.remainingMs].
     */
    fun overrideCooldownRemainingMs(
        state: EmergencyOverrideState?,
        currentBootCount: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
        bootCountUnset: Int = BOOT_COUNT_UNSET
    ): Long {
        if (state == null) return 0L
        if (state.lastUsedWallMs <= 0L && state.lastUsedElapsedMs <= 0L) return 0L

        val effectiveWindowMs = state.windowMs.coerceIn(1L, MAX_DELAY_MS)
        val targetElapsedMs = if (state.lastUsedElapsedMs > 0L) {
            safeAdd(state.lastUsedElapsedMs, effectiveWindowMs)
        } else {
            0L
        }
        val targetWallMs = if (state.lastUsedWallMs > 0L) {
            safeAdd(state.lastUsedWallMs, effectiveWindowMs)
        } else {
            0L
        }

        return CooldownMath.remainingMs(
            recordBootCount = state.lastUsedBootCount,
            currentBootCount = currentBootCount,
            bootCountUnset = bootCountUnset,
            targetElapsedMs = targetElapsedMs,
            targetWallMs = targetWallMs,
            startedWallMs = state.lastUsedWallMs,
            durationMs = effectiveWindowMs,
            maxDurationMs = effectiveWindowMs,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs
        )
    }

    fun canUseEmergencyOverride(
        state: EmergencyOverrideState?,
        currentBootCount: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
        bootCountUnset: Int = BOOT_COUNT_UNSET
    ): Boolean = overrideCooldownRemainingMs(
        state = state,
        currentBootCount = currentBootCount,
        nowElapsedMs = nowElapsedMs,
        nowWallMs = nowWallMs,
        bootCountUnset = bootCountUnset
    ) == 0L

    fun consumeEmergencyOverride(
        state: EmergencyOverrideState?,
        currentBootCount: Int,
        nowElapsedMs: Long,
        nowWallMs: Long,
        windowMs: Long = OVERRIDE_WINDOW_MS,
        bootCountUnset: Int = BOOT_COUNT_UNSET
    ): EmergencyOverrideConsumeResult {
        require(nowElapsedMs >= 0L) { "nowElapsedMs must be >= 0" }
        require(nowWallMs >= 0L) { "nowWallMs must be >= 0" }
        require(windowMs in 1L..MAX_DELAY_MS) {
            "windowMs must be in 1..$MAX_DELAY_MS, got $windowMs"
        }

        val retryAfterMs = overrideCooldownRemainingMs(
            state = state,
            currentBootCount = currentBootCount,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs,
            bootCountUnset = bootCountUnset
        )
        if (retryAfterMs > 0L && state != null) {
            return EmergencyOverrideConsumeResult(
                granted = false,
                nextState = state,
                retryAfterMs = retryAfterMs
            )
        }

        val nextState = EmergencyOverrideState(
            lastUsedBootCount = currentBootCount,
            lastUsedElapsedMs = nowElapsedMs,
            lastUsedWallMs = nowWallMs,
            windowMs = windowMs
        )
        return EmergencyOverrideConsumeResult(
            granted = true,
            nextState = nextState,
            retryAfterMs = 0L
        )
    }

    private fun safeAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
