package com.focuslock.app.domain

import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Pure-JVM domain math for Google Play Lock (M20.3a):
 * - Deterministic hidden weekly 02:30-04:30 AM (2h) auto-update night selection
 * - Self-healing offline / missed-boot retry scheduling
 * - OS-level enforcement planning (setApplicationHidden + temporary 2h DISALLOW_INSTALL_APPS lift)
 */
object PlayStoreLockMath {

    const val PLAY_STORE_PACKAGE = "com.android.vending"
    const val WINDOW_START_HOUR = 2
    const val WINDOW_START_MINUTE = 30
    const val WINDOW_END_HOUR = 4
    const val WINDOW_END_MINUTE = 30
    const val WINDOW_DURATION_MS = 120L * 60_000L

    data class PlayUpdateWindowState(
        val secretSeed: Long,
        val completedIsoWeekKey: String = "",
        val retryCount: Int = 0,
        val windowActiveUntilEpochMs: Long = 0L,
        val autoUpdateWindowEnabled: Boolean = true
    )

    data class PlayStoreEnforcementPlan(
        val hidePlayStore: Boolean,
        val protectPlayStoreUserControl: Boolean,
        val temporarilyLiftInstallApps: Boolean,
        val restoreInstallApps: Boolean,
        val inAutoUpdateWindow: Boolean
    )

    data class PlayStoreApplyResult(
        val applied: Boolean,
        val hiddenNow: Boolean,
        val message: String,
        val errorDetail: String? = null
    )

    fun buildApplyResult(
        lockArmed: Boolean,
        inAutoUpdateWindow: Boolean,
        applied: Boolean,
        hiddenNow: Boolean,
        errorDetail: String? = null
    ): PlayStoreApplyResult {
        if (!applied || errorDetail != null) {
            val detail = errorDetail ?: "setApplicationHidden returned false for $PLAY_STORE_PACKAGE."
            return PlayStoreApplyResult(
                applied = false,
                hiddenNow = hiddenNow,
                message = detail,
                errorDetail = detail
            )
        }
        val msg = when {
            !lockArmed -> "Google Play Lock OFF."
            inAutoUpdateWindow -> "Google Play auto-update window active."
            hiddenNow -> "Play Store HIDDEN"
            else -> "Google Play Lock enforced."
        }
        return PlayStoreApplyResult(applied = true, hiddenNow = hiddenNow, message = msg, errorDetail = null)
    }

    data class WindowEvaluationResult(
        val updatedState: PlayUpdateWindowState,
        val stateChanged: Boolean,
        val windowOpenedNow: Boolean,
        val nextStartAlarmEpochMs: Long?,
        val nextEndAlarmEpochMs: Long?
    )

    fun isoWeekYear(date: LocalDate): Int = date.get(WeekFields.ISO.weekBasedYear())

    fun isoWeekNumber(date: LocalDate): Int = date.get(WeekFields.ISO.weekOfWeekBasedYear())

    fun isoWeekKey(date: LocalDate): String =
        String.format(Locale.US, "%04d-W%02d", isoWeekYear(date), isoWeekNumber(date))

    /** Deterministic ISO day-of-week in 1..7 (Monday=1 .. Sunday=7) via SHA-256 hash mixing. */
    fun computeHiddenDayOfWeek(secretSeed: Long, isoWeekYear: Int, isoWeek: Int, retryCount: Int): Int {
        val hash = sha256Long("$secretSeed:$isoWeekYear:$isoWeek:$retryCount")
        return Math.floorMod(hash, 7L).toInt() + 1
    }

    /**
     * Deterministically picks a backup day strictly after [afterDayOfWeek] within the same ISO week,
     * or returns null when [afterDayOfWeek] >= 7 (Sunday, meaning fall back to next night 04:30 AM).
     */
    fun computeBackupDayOfWeek(
        secretSeed: Long,
        isoWeekYear: Int,
        isoWeek: Int,
        retryCount: Int,
        afterDayOfWeek: Int
    ): Int? {
        if (afterDayOfWeek >= 7) return null
        val remaining = 7 - afterDayOfWeek
        val hash = sha256Long("$secretSeed:$isoWeekYear:$isoWeek:$retryCount:backup")
        return afterDayOfWeek + 1 + Math.floorMod(hash, remaining.toLong()).toInt()
    }

    fun dateForIsoWeek(isoWeekYear: Int, isoWeek: Int, dayOfWeek: Int): LocalDate {
        val week1Monday = LocalDate.of(isoWeekYear, 1, 4).with(DayOfWeek.MONDAY)
        return week1Monday.plusWeeks((isoWeek - 1).toLong()).plusDays((dayOfWeek - 1).toLong())
    }

    fun isWindowActive(nowEpochMs: Long, windowActiveUntilEpochMs: Long): Boolean =
        windowActiveUntilEpochMs > nowEpochMs &&
            (windowActiveUntilEpochMs - nowEpochMs) <= WINDOW_DURATION_MS

    fun isInsideDailyWindow(now: ZonedDateTime): Boolean {
        val today = now.toLocalDate()
        val start = today.atTime(WINDOW_START_HOUR, WINDOW_START_MINUTE).atZone(now.zone)
        val end = today.atTime(WINDOW_END_HOUR, WINDOW_END_MINUTE).atZone(now.zone)
        return !now.isBefore(start) && now.isBefore(end)
    }

    /**
     * Resolves the enforcement plan for Google Play Lock:
     * - Google Play Lock ONLY owns hiding/unhiding `com.android.vending` via `setApplicationHidden`.
     * - Global Install Lock remains the sole owner of `DISALLOW_INSTALL_APPS` and
     *   `DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY`.
     * - During the 04:30-04:45 AM weekly auto-update window, Google Play Lock unhides Play Store
     *   and temporarily lifts `DISALLOW_INSTALL_APPS` for 15 minutes; at 04:45 AM (or outside the
     *   window), it restores `DISALLOW_INSTALL_APPS` if Global Install Lock is armed.
     */
    fun enforcementPlan(
        lockArmed: Boolean,
        inAutoUpdateWindow: Boolean,
        globalInstallLockArmed: Boolean = false
    ): PlayStoreEnforcementPlan = when {
        !lockArmed -> PlayStoreEnforcementPlan(
            hidePlayStore = false,
            protectPlayStoreUserControl = false,
            temporarilyLiftInstallApps = false,
            restoreInstallApps = globalInstallLockArmed,
            inAutoUpdateWindow = false
        )
        inAutoUpdateWindow -> PlayStoreEnforcementPlan(
            hidePlayStore = false,
            protectPlayStoreUserControl = false,
            temporarilyLiftInstallApps = true,
            restoreInstallApps = false,
            inAutoUpdateWindow = true
        )
        else -> PlayStoreEnforcementPlan(
            hidePlayStore = true,
            protectPlayStoreUserControl = true,
            temporarilyLiftInstallApps = false,
            restoreInstallApps = globalInstallLockArmed,
            inAutoUpdateWindow = false
        )
    }

    /**
     * Computes the updated `setUserControlDisabledPackages` list without ever dropping
     * [selfPackage] or any other existing entries.
     */
    fun computeUserControlDisabledPackages(
        existing: Collection<String>,
        selfPackage: String,
        protectPlayStore: Boolean
    ): List<String> {
        val updated = LinkedHashSet<String>(existing)
        updated.add(selfPackage)
        if (protectPlayStore) {
            updated.add(PLAY_STORE_PACKAGE)
        } else {
            updated.remove(PLAY_STORE_PACKAGE)
        }
        return updated.toList()
    }

    /**
     * Evaluates the weekly hidden auto-update window on alarm fire or boot/lifecycle reconcile.
     * Handles online opening, offline retry increment, missed-boot self-healing, and next-week scheduling.
     */
    fun evaluateWindow(
        state: PlayUpdateWindowState,
        now: ZonedDateTime,
        isOnline: Boolean,
        triggeredByStartAlarm: Boolean
    ): WindowEvaluationResult {
        val nowMs = now.toInstant().toEpochMilli()
        if (!state.autoUpdateWindowEnabled) {
            val cleared = if (state.windowActiveUntilEpochMs != 0L) {
                state.copy(windowActiveUntilEpochMs = 0L)
            } else {
                state
            }
            return WindowEvaluationResult(cleared, cleared != state, false, null, null)
        }

        if (isWindowActive(nowMs, state.windowActiveUntilEpochMs)) {
            return WindowEvaluationResult(state, false, false, null, state.windowActiveUntilEpochMs)
        }

        var working = if (state.windowActiveUntilEpochMs != 0L) {
            state.copy(windowActiveUntilEpochMs = 0L)
        } else {
            state
        }

        val today = now.toLocalDate()
        val currentWeekKey = isoWeekKey(today)
        if (working.completedIsoWeekKey == currentWeekKey) {
            val nextWeekAlarm = nextWeekStartAlarmMs(working.secretSeed, today, now.zone)
            return WindowEvaluationResult(working, working != state, false, nextWeekAlarm, null)
        }

        val weekYear = isoWeekYear(today)
        val weekNum = isoWeekNumber(today)
        val resolvedDate = resolveScheduledDate(working.secretSeed, weekYear, weekNum, working.retryCount)

        if (isInsideDailyWindow(now) && (triggeredByStartAlarm || resolvedDate == today)) {
            return handleActiveWindowSlot(state, working, now, today, currentWeekKey, weekYear, weekNum, isOnline)
        }

        return scheduleOrSelfHealMissed(state, working, now, today, weekYear, weekNum, resolvedDate)
    }

    private fun handleActiveWindowSlot(
        original: PlayUpdateWindowState,
        working: PlayUpdateWindowState,
        now: ZonedDateTime,
        today: LocalDate,
        currentWeekKey: String,
        weekYear: Int,
        weekNum: Int,
        isOnline: Boolean
    ): WindowEvaluationResult {
        if (isOnline) {
            val endMs = today.atTime(WINDOW_END_HOUR, WINDOW_END_MINUTE)
                .atZone(now.zone).toInstant().toEpochMilli()
            val opened = working.copy(
                completedIsoWeekKey = currentWeekKey,
                retryCount = 0,
                windowActiveUntilEpochMs = endMs
            )
            return WindowEvaluationResult(opened, opened != original, true, null, endMs)
        }
        val nextRetry = working.retryCount + 1
        val backupDow = computeBackupDayOfWeek(
            working.secretSeed, weekYear, weekNum, nextRetry, today.dayOfWeek.value
        )
        val nextDate = if (backupDow != null) {
            dateForIsoWeek(weekYear, weekNum, backupDow)
        } else {
            today.plusDays(1)
        }
        val retried = working.copy(retryCount = nextRetry, windowActiveUntilEpochMs = 0L)
        val nextAlarmMs = startOfWindowMs(nextDate, now.zone)
        return WindowEvaluationResult(retried, retried != original, false, nextAlarmMs, null)
    }

    private fun scheduleOrSelfHealMissed(
        original: PlayUpdateWindowState,
        working: PlayUpdateWindowState,
        now: ZonedDateTime,
        today: LocalDate,
        weekYear: Int,
        weekNum: Int,
        initialTargetDate: LocalDate
    ): WindowEvaluationResult {
        var targetDate = initialTargetDate
        var retryCount = working.retryCount
        var guard = 0
        while (!now.isBefore(endOfWindow(targetDate, now.zone)) && guard < 8) {
            guard++
            retryCount++
            val floorDow = if (isoWeekKey(targetDate) == isoWeekKey(today)) {
                maxOf(targetDate.dayOfWeek.value, today.dayOfWeek.value - if (now.isBefore(endOfWindow(today, now.zone))) 1 else 0)
            } else {
                7
            }
            val backupDow = computeBackupDayOfWeek(working.secretSeed, weekYear, weekNum, retryCount, floorDow)
            if (backupDow == null) {
                targetDate = today.plusDays(1)
                break
            }
            targetDate = dateForIsoWeek(weekYear, weekNum, backupDow)
        }
        val updated = working.copy(retryCount = retryCount)
        val nextAlarmMs = startOfWindowMs(targetDate, now.zone)
        return WindowEvaluationResult(updated, updated != original, false, nextAlarmMs, null)
    }

    private fun resolveScheduledDate(
        secretSeed: Long,
        isoWeekYear: Int,
        isoWeek: Int,
        retryCount: Int
    ): LocalDate {
        var day = computeHiddenDayOfWeek(secretSeed, isoWeekYear, isoWeek, 0)
        var date = dateForIsoWeek(isoWeekYear, isoWeek, day)
        for (r in 1..retryCount.coerceIn(0, 7)) {
            val next = computeBackupDayOfWeek(secretSeed, isoWeekYear, isoWeek, r, day)
            if (next == null) {
                date = date.plusDays(1)
                break
            }
            day = next
            date = dateForIsoWeek(isoWeekYear, isoWeek, day)
        }
        return date
    }

    private fun nextWeekStartAlarmMs(secretSeed: Long, today: LocalDate, zone: java.time.ZoneId): Long {
        val nextMonday = today.with(DayOfWeek.MONDAY).plusWeeks(1)
        val nextYear = isoWeekYear(nextMonday)
        val nextWeek = isoWeekNumber(nextMonday)
        val hiddenDay = computeHiddenDayOfWeek(secretSeed, nextYear, nextWeek, 0)
        val targetDate = dateForIsoWeek(nextYear, nextWeek, hiddenDay)
        return startOfWindowMs(targetDate, zone)
    }

    private fun startOfWindowMs(date: LocalDate, zone: java.time.ZoneId): Long =
        date.atTime(WINDOW_START_HOUR, WINDOW_START_MINUTE).atZone(zone).toInstant().toEpochMilli()

    private fun endOfWindow(date: LocalDate, zone: java.time.ZoneId): ZonedDateTime =
        date.atTime(WINDOW_END_HOUR, WINDOW_END_MINUTE).atZone(zone)

    private fun sha256Long(input: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        var result = 0L
        for (i in 0 until 8) {
            result = (result shl 8) or (digest[i].toLong() and 0xFFL)
        }
        return result
    }
}
