package com.focuslock.app

import android.content.Context
import android.util.Log
import com.focuslock.app.domain.DarkRoomCalibrationMath
import com.focuslock.app.domain.DarkRoomCalibrationState
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.DarkRoomGuardPhase
import com.focuslock.app.domain.DarkRoomOutcomeEvent

data class DarkRoomGuardStatus(
    val isArmed: Boolean = false,
    val isCardLockArmed: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val isEffectivelyLocked: Boolean = false,
    val hasLightSensor: Boolean = false,
    val hasUsageAccess: Boolean = false,
    val sensorRegistered: Boolean = false,
    val phase: DarkRoomGuardPhase = DarkRoomGuardPhase.DISARMED,
    val lastSeenLux: Float? = null,
    val dwellRemainingMs: Long = 0L,
    val warningRemainingMs: Long = 0L,
    val activeForegroundPackage: String? = null,
    val enterLux: Float = DarkRoomCalibrationMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomCalibrationMath.DEFAULT_EXIT_LUX,
    val dwellSeconds: Int = DarkRoomCalibrationMath.DEFAULT_DWELL_SECONDS,
    val nightWindowEnabled: Boolean = true,
    val suspendDistractionAppsEnabled: Boolean = false,
    val monitoredPackages: Set<String> = emptySet(),
    val activeSuspensionRemainingMs: Long = 0L,
    val activeSuspendedCount: Int = 0,
    val calibrationState: DarkRoomCalibrationState = DarkRoomCalibrationState(),
    val triggerCount: Int = 0
)

data class DarkRoomGuardToggleResult(
    val success: Boolean,
    val status: DarkRoomGuardStatus,
    val message: String
)

data class StoredDarkRoomSuspensionState(
    val suspendedPackages: Set<String> = emptySet(),
    val untilWallMs: Long = 0L,
    val untilElapsedMs: Long = 0L,
    val bootCount: Int = WatchdogPreferences.BOOT_COUNT_UNSET
) {
    fun remainingMs(nowWallMs: Long, nowElapsedMs: Long, currentBootCount: Int): Long {
        if (suspendedPackages.isEmpty() || untilWallMs <= 0L) return 0L
        val sameBoot = bootCount >= 0 && currentBootCount >= 0 && bootCount == currentBootCount && untilElapsedMs > 0L
        return if (sameBoot) (untilElapsedMs - nowElapsedMs).coerceAtLeast(0L) else (untilWallMs - nowWallMs).coerceAtLeast(0L)
    }

    fun isExpired(nowWallMs: Long, nowElapsedMs: Long, currentBootCount: Int): Boolean =
        suspendedPackages.isNotEmpty() && remainingMs(nowWallMs, nowElapsedMs, currentBootCount) <= 0L
}

/**
 * Direct-Boot-safe (`focuslock_watchdog_de`) persistent store for M18C Dark-Room Guard
 * settings, distraction-app set, bounded self-calibration state, and active 15m suspensions.
 */
object DarkRoomGuardStore {

    private const val TAG = "FocusLockDarkRoom"
    private const val DE_KEY_NIGHT_WINDOW_ENABLED = "dark_room_night_window_enabled_v1"
    private const val DE_KEY_SUSPEND_ON_ENFORCE = "dark_room_suspend_on_enforce_v1"
    private const val DE_KEY_MONITORED_PACKAGES = "dark_room_monitored_packages_v1"
    private const val DE_KEY_MONITORED_INITIALIZED = "dark_room_monitored_initialized_v1"
    private const val DE_KEY_CALIBRATION_WIRE = "dark_room_calibration_wire_v1"
    private const val DE_KEY_SUSPENDED_PACKAGES = "dark_room_suspended_packages_v1"
    private const val DE_KEY_SUSPEND_UNTIL_WALL_MS = "dark_room_suspend_until_wall_ms_v1"
    private const val DE_KEY_SUSPEND_UNTIL_ELAPSED_MS = "dark_room_suspend_until_elapsed_ms_v1"
    private const val DE_KEY_SUSPEND_BOOT_COUNT = "dark_room_suspend_boot_count_v1"

    private val storeLock = Any()

    fun isNightWindowEnabled(context: Context): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .getBoolean(DE_KEY_NIGHT_WINDOW_ENABLED, true)
    }

    fun setNightWindowEnabled(context: Context, enabled: Boolean): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .edit().putBoolean(DE_KEY_NIGHT_WINDOW_ENABLED, enabled).commit()
    }

    fun isSuspendDistractionAppsEnabled(context: Context): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .getBoolean(DE_KEY_SUSPEND_ON_ENFORCE, false)
    }

    fun setSuspendDistractionAppsEnabled(context: Context, enabled: Boolean): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .edit().putBoolean(DE_KEY_SUSPEND_ON_ENFORCE, enabled).commit()
    }

    fun getMonitoredPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val prefs = WatchdogPreferences.getDirectBootSharedPreferences(appContext)
            if (prefs.getBoolean(DE_KEY_MONITORED_INITIALIZED, false)) {
                return sanitizeMonitored(prefs.getStringSet(DE_KEY_MONITORED_PACKAGES, null).orEmpty())
            }
            return sanitizeMonitored(WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext))
        }
    }

    fun setMonitoredPackages(context: Context, packages: Set<String>): Set<String> {
        val appContext = context.applicationContext
        val sanitized = sanitizeMonitored(packages)
        synchronized(storeLock) {
            WatchdogPreferences.getDirectBootSharedPreferences(appContext)
                .edit()
                .putStringSet(DE_KEY_MONITORED_PACKAGES, HashSet(sanitized))
                .putBoolean(DE_KEY_MONITORED_INITIALIZED, true)
                .commit()
        }
        return sanitized
    }

    fun readCalibrationState(context: Context, nowWallMs: Long = System.currentTimeMillis()): DarkRoomCalibrationState =
        synchronized(storeLock) {
            val raw = WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
                .getString(DE_KEY_CALIBRATION_WIRE, null)
            DarkRoomCalibrationMath.decodeState(raw, nowMs = nowWallMs)
        }

    fun writeCalibrationState(context: Context, state: DarkRoomCalibrationState): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .edit().putString(DE_KEY_CALIBRATION_WIRE, DarkRoomCalibrationMath.encodeState(state)).commit()
    }

    fun recordCalibrationOutcome(context: Context, event: DarkRoomOutcomeEvent) {
        runCatching {
            val appContext = context.applicationContext
            synchronized(storeLock) {
                val raw = WatchdogPreferences.getDirectBootSharedPreferences(appContext).getString(DE_KEY_CALIBRATION_WIRE, null)
                val current = DarkRoomCalibrationMath.decodeState(raw, nowMs = event.timestampMs)
                val updated = DarkRoomCalibrationMath.recordOutcome(current, event, event.timestampMs)
                WatchdogPreferences.getDirectBootSharedPreferences(appContext)
                    .edit().putString(DE_KEY_CALIBRATION_WIRE, DarkRoomCalibrationMath.encodeState(updated)).commit()
            }
        }.onFailure { Log.w(TAG, "Failed persisting Dark-Room calibration outcome", it) }
    }

    fun applyPendingCalibration(context: Context): Pair<Boolean, String> {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val current = readCalibrationState(appContext)
            if (current.pendingSuggestion == null) return false to "No pending calibration suggestion."
            val updated = DarkRoomCalibrationMath.applySuggestion(current)
            writeCalibrationState(appContext, updated)
            val p = updated.active
            return true to "Applied calibration: ${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s."
        }
    }

    fun rollbackCalibration(context: Context): Pair<Boolean, String> {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val current = readCalibrationState(appContext)
            if (current.previous == null) return false to "No previous calibration snapshot to rollback."
            val updated = DarkRoomCalibrationMath.rollback(current)
            writeCalibrationState(appContext, updated)
            val p = updated.active
            return true to "Rolled back to ${p.enterLux} lx / ${p.exitLux} lx / ${p.dwellSeconds}s."
        }
    }

    fun resetCalibrationToDefaults(context: Context): Pair<Boolean, String> {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val updated = DarkRoomCalibrationMath.resetToDefaults(readCalibrationState(appContext))
            writeCalibrationState(appContext, updated)
            return true to "Reset to Galaxy A14 defaults: 2.0 lx / 6.0 lx / 20s."
        }
    }

    fun readSuspensionState(context: Context): StoredDarkRoomSuspensionState = synchronized(storeLock) {
        val prefs = WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
        val pkgs = prefs.getStringSet(DE_KEY_SUSPENDED_PACKAGES, null)
            ?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        StoredDarkRoomSuspensionState(
            suspendedPackages = pkgs,
            untilWallMs = prefs.getLong(DE_KEY_SUSPEND_UNTIL_WALL_MS, 0L),
            untilElapsedMs = prefs.getLong(DE_KEY_SUSPEND_UNTIL_ELAPSED_MS, 0L),
            bootCount = prefs.getInt(DE_KEY_SUSPEND_BOOT_COUNT, WatchdogPreferences.BOOT_COUNT_UNSET)
        )
    }

    fun writeSuspensionState(context: Context, state: StoredDarkRoomSuspensionState): Boolean = synchronized(storeLock) {
        val sanitized = state.suspendedPackages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .edit()
            .putStringSet(DE_KEY_SUSPENDED_PACKAGES, HashSet(sanitized))
            .putLong(DE_KEY_SUSPEND_UNTIL_WALL_MS, state.untilWallMs.coerceAtLeast(0L))
            .putLong(DE_KEY_SUSPEND_UNTIL_ELAPSED_MS, state.untilElapsedMs.coerceAtLeast(0L))
            .putInt(DE_KEY_SUSPEND_BOOT_COUNT, state.bootCount)
            .commit()
    }

    fun clearSuspensionState(context: Context): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .edit()
            .remove(DE_KEY_SUSPENDED_PACKAGES)
            .remove(DE_KEY_SUSPEND_UNTIL_WALL_MS)
            .remove(DE_KEY_SUSPEND_UNTIL_ELAPSED_MS)
            .remove(DE_KEY_SUSPEND_BOOT_COUNT)
            .commit()
    }

    internal fun buildRuntimeConfig(
        appContext: Context,
        calState: DarkRoomCalibrationState = readCalibrationState(appContext)
    ): com.focuslock.app.domain.DarkRoomGuardConfig {
        val params = DarkRoomCalibrationMath.clampParameters(calState.active)
        val extraBenign = runCatching { AppSuspensionManager.getProtectedFromFreezePackages(appContext) }.getOrDefault(emptySet())
        return com.focuslock.app.domain.DarkRoomGuardConfig(
            enterLux = params.enterLux, exitLux = params.exitLux, dwellSeconds = params.dwellSeconds,
            warningSeconds = DarkRoomGuardMath.GUARD_WARNING_SECONDS,
            nightWindowEnabled = isNightWindowEnabled(appContext),
            monitoredPackages = getMonitoredPackages(appContext),
            extraBenignPackages = extraBenign
        )
    }

    private fun sanitizeMonitored(raw: Set<String>): Set<String> = raw
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it !in DarkRoomGuardMath.BENIGN_ALWAYS_EXCLUDED_PACKAGES && !it.startsWith("com.sec.android.") }
        .toSet()
}
