package com.focuslock.app.domain

import java.time.DayOfWeek

/**
 * Interruption filter tier ordered from strictest (`priorityRank = 0`) to least strict.
 */
enum class ZenInterruptionTier(val priorityRank: Int) {
    NONE(0),
    ALARMS_ONLY(1),
    PRIORITY_ONLY(2),
    ALL(3)
}

/**
 * Visual and safety effect flags for a Zen rule window.
 *
 * Safety invariant: [allowAlarms] and [allowEmergency] are always enforced `true`
 * in normalized outputs so emergency calls and alarms can never be suppressed.
 */
data class ZenEffectSpec(
    val grayscale: Boolean = false,
    val dimWallpaper: Boolean = false,
    val nightMode: Boolean = false,
    val suppressAmbientDisplay: Boolean = false,
    val allowAlarms: Boolean = true,
    val allowEmergency: Boolean = true
)

data class ZenWindowSpec(
    val id: String,
    val enabled: Boolean = true,
    val daysOfWeek: Set<DayOfWeek>,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val effects: ZenEffectSpec = ZenEffectSpec(),
    val interruptionTier: ZenInterruptionTier = ZenInterruptionTier.PRIORITY_ONLY
)

data class ZenEvaluationResult(
    val isActive: Boolean,
    val activeWindowIds: List<String>,
    val effectiveEffects: ZenEffectSpec,
    val effectiveInterruptionTier: ZenInterruptionTier,
    val nextTransitionMinutes: Int?
)

/**
 * Pure JVM Zen/DND window schedule evaluator and effect combiner
 * (zero android.* dependencies).
 */
object ZenRulePolicyMath {

    const val MINUTES_PER_DAY: Int = 1440
    const val DAYS_PER_WEEK: Int = 7
    const val MINUTES_PER_WEEK: Int = MINUTES_PER_DAY * DAYS_PER_WEEK

    private val INACTIVE_EFFECTS = ZenEffectSpec(
        grayscale = false,
        dimWallpaper = false,
        nightMode = false,
        suppressAmbientDisplay = false,
        allowAlarms = true,
        allowEmergency = true
    )

    private data class EffectiveSnapshot(
        val isActive: Boolean,
        val effects: ZenEffectSpec,
        val tier: ZenInterruptionTier
    )

    /**
     * Enforces hard safety invariants so emergency calls and alarms are never suppressed.
     */
    fun normalizeEffects(spec: ZenEffectSpec): ZenEffectSpec =
        spec.copy(allowAlarms = true, allowEmergency = true)

    /**
     * Pure-JVM capability predicate for API 35+ `ZenDeviceEffects.Builder` attachment
     * (returns false on pre-API 35 or OEM ROMs such as Samsung One UI 7 that strip/alter the
     * no-arg `ZenDeviceEffects.Builder` constructor).
     */
    fun isDeviceEffectsCapable(
        apiLevel: Int,
        hasNoArgBuilderConstructor: Boolean,
        hasRuleDeviceEffectsSetter: Boolean
    ): Boolean = apiLevel >= 35 && hasNoArgBuilderConstructor && hasRuleDeviceEffectsSetter

    /**
     * Strips `ZenDeviceEffects`-only flags (`dimWallpaper`, `nightMode`, `suppressAmbientDisplay`)
     * when the platform does not support `ZenDeviceEffects`, while keeping alarms/emergency safe.
     */
    fun resolveFallbackEffects(
        spec: ZenEffectSpec,
        deviceEffectsSupported: Boolean
    ): ZenEffectSpec {
        val normalized = normalizeEffects(spec)
        if (deviceEffectsSupported) return normalized
        return normalized.copy(
            dimWallpaper = false,
            nightMode = false,
            suppressAmbientDisplay = false
        )
    }

    fun isWindowValidAndEnabled(window: ZenWindowSpec): Boolean =
        window.enabled &&
            window.daysOfWeek.isNotEmpty() &&
            window.startMinuteOfDay in 0 until MINUTES_PER_DAY &&
            window.endMinuteOfDay in 0 until MINUTES_PER_DAY &&
            window.startMinuteOfDay != window.endMinuteOfDay

    /**
     * Returns true iff [window] is valid, enabled, and active at ([dayOfWeek], [nowMinuteOfDay]).
     * Start minute is inclusive; end minute is exclusive; supports overnight midnight rollover.
     */
    fun isWindowActiveAt(
        window: ZenWindowSpec,
        dayOfWeek: DayOfWeek,
        nowMinuteOfDay: Int
    ): Boolean {
        require(nowMinuteOfDay in 0 until MINUTES_PER_DAY) {
            "nowMinuteOfDay must be in 0..${MINUTES_PER_DAY - 1}, got $nowMinuteOfDay"
        }
        if (!isWindowValidAndEnabled(window)) return false

        return if (window.startMinuteOfDay < window.endMinuteOfDay) {
            dayOfWeek in window.daysOfWeek &&
                nowMinuteOfDay >= window.startMinuteOfDay &&
                nowMinuteOfDay < window.endMinuteOfDay
        } else {
            val activeFromToday = dayOfWeek in window.daysOfWeek &&
                nowMinuteOfDay >= window.startMinuteOfDay
            val previousDay = dayOfWeek.minus(1L)
            val activeFromYesterday = previousDay in window.daysOfWeek &&
                nowMinuteOfDay < window.endMinuteOfDay
            activeFromToday || activeFromYesterday
        }
    }

    /**
     * Evaluates all [windows] at ([dayOfWeek], [nowMinuteOfDay]), merging overlapping visual
     * effects via boolean union, selecting the strictest interruption tier, enforcing alarm and
     * emergency invariants, and computing [ZenEvaluationResult.nextTransitionMinutes].
     */
    fun evaluate(
        windows: List<ZenWindowSpec>,
        dayOfWeek: DayOfWeek,
        nowMinuteOfDay: Int
    ): ZenEvaluationResult {
        require(nowMinuteOfDay in 0 until MINUTES_PER_DAY) {
            "nowMinuteOfDay must be in 0..${MINUTES_PER_DAY - 1}, got $nowMinuteOfDay"
        }

        val validWindows = windows.filter(::isWindowValidAndEnabled)
        val matching = validWindows.filter { isWindowActiveAt(it, dayOfWeek, nowMinuteOfDay) }
        val snapshot = resolveSnapshot(matching)
        val nextMinutes = computeNextTransitionMinutes(validWindows, dayOfWeek, nowMinuteOfDay, snapshot)

        return ZenEvaluationResult(
            isActive = snapshot.isActive,
            activeWindowIds = matching.map { it.id },
            effectiveEffects = snapshot.effects,
            effectiveInterruptionTier = snapshot.tier,
            nextTransitionMinutes = nextMinutes
        )
    }

    /**
     * Computes exact minutes until the next effective Zen policy transition across midnight
     * and week boundaries, or `null` when no valid windows are enabled or coverage is 24/7 static.
     */
    fun nextTransitionMinutes(
        windows: List<ZenWindowSpec>,
        dayOfWeek: DayOfWeek,
        nowMinuteOfDay: Int
    ): Int? {
        require(nowMinuteOfDay in 0 until MINUTES_PER_DAY) {
            "nowMinuteOfDay must be in 0..${MINUTES_PER_DAY - 1}, got $nowMinuteOfDay"
        }
        val validWindows = windows.filter(::isWindowValidAndEnabled)
        if (validWindows.isEmpty()) return null
        val currentSnapshot = resolveSnapshot(
            validWindows.filter { isWindowActiveAt(it, dayOfWeek, nowMinuteOfDay) }
        )
        return computeNextTransitionMinutes(validWindows, dayOfWeek, nowMinuteOfDay, currentSnapshot)
    }

    private fun resolveSnapshot(matching: List<ZenWindowSpec>): EffectiveSnapshot {
        if (matching.isEmpty()) {
            return EffectiveSnapshot(
                isActive = false,
                effects = INACTIVE_EFFECTS,
                tier = ZenInterruptionTier.ALL
            )
        }

        val mergedEffects = normalizeEffects(
            ZenEffectSpec(
                grayscale = matching.any { it.effects.grayscale },
                dimWallpaper = matching.any { it.effects.dimWallpaper },
                nightMode = matching.any { it.effects.nightMode },
                suppressAmbientDisplay = matching.any { it.effects.suppressAmbientDisplay },
                allowAlarms = true,
                allowEmergency = true
            )
        )
        val strictestTier = matching.minBy { it.interruptionTier.priorityRank }.interruptionTier
        return EffectiveSnapshot(
            isActive = true,
            effects = mergedEffects,
            tier = strictestTier
        )
    }

    private fun computeNextTransitionMinutes(
        validWindows: List<ZenWindowSpec>,
        dayOfWeek: DayOfWeek,
        nowMinuteOfDay: Int,
        currentSnapshot: EffectiveSnapshot
    ): Int? {
        if (validWindows.isEmpty()) return null

        val nowWeekMinute = (dayOfWeek.value - 1) * MINUTES_PER_DAY + nowMinuteOfDay
        val candidateDeltas = LinkedHashSet<Int>()

        for (window in validWindows) {
            for (day in window.daysOfWeek) {
                val startWeekMinute = (day.value - 1) * MINUTES_PER_DAY + window.startMinuteOfDay
                val endDayIndex = if (window.startMinuteOfDay < window.endMinuteOfDay) {
                    day.value - 1
                } else {
                    day.value % DAYS_PER_WEEK
                }
                val endWeekMinute = endDayIndex * MINUTES_PER_DAY + window.endMinuteOfDay

                candidateDeltas.add(forwardDeltaMinutes(nowWeekMinute, startWeekMinute))
                candidateDeltas.add(forwardDeltaMinutes(nowWeekMinute, endWeekMinute))
            }
        }

        for (delta in candidateDeltas.sorted()) {
            val targetWeekMinute = (nowWeekMinute + delta) % MINUTES_PER_WEEK
            val targetDay = DayOfWeek.of((targetWeekMinute / MINUTES_PER_DAY) + 1)
            val targetMinuteOfDay = targetWeekMinute % MINUTES_PER_DAY
            val targetSnapshot = resolveSnapshot(
                validWindows.filter { isWindowActiveAt(it, targetDay, targetMinuteOfDay) }
            )
            if (targetSnapshot != currentSnapshot) {
                return delta
            }
        }

        return null
    }

    private fun forwardDeltaMinutes(nowWeekMinute: Int, boundaryWeekMinute: Int): Int {
        val raw = ((boundaryWeekMinute - nowWeekMinute) % MINUTES_PER_WEEK + MINUTES_PER_WEEK) % MINUTES_PER_WEEK
        return if (raw == 0) MINUTES_PER_WEEK else raw
    }
}
