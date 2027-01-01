package com.focuslock.app

import android.content.Context
import android.util.Log
import com.focuslock.app.domain.DarkRoomCalibrationMath
import com.focuslock.app.domain.DarkRoomCalibrationState
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.DarkRoomGuardPhase
import com.focuslock.app.domain.DarkRoomOutcomeEvent
import com.focuslock.app.domain.MonitoredPackagesMutationResult
import com.focuslock.app.domain.ShieldMutationDecision

data class DarkRoomGuardStatus(
    val isArmed: Boolean = false,
    val isTimerLockArmed: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val isTimerLocked: Boolean = false,
    val hasLightSensor: Boolean = false,
    val hasUsageAccess: Boolean = false,
    val sensorRegistered: Boolean = false,
    val phase: DarkRoomGuardPhase = DarkRoomGuardPhase.DISARMED,
    val lastSeenLux: Float? = null,
    val dwellRemainingMs: Long = 0L,
    val warningRemainingMs: Long = 0L,
    val lightCancelRemainingMs: Long = 0L,
    val activeForegroundPackage: String? = null,
    val enterLux: Float = DarkRoomCalibrationMath.DEFAULT_ENTER_LUX,
    val exitLux: Float = DarkRoomCalibrationMath.DEFAULT_EXIT_LUX,
    val dwellSeconds: Int = DarkRoomCalibrationMath.DEFAULT_DWELL_SECONDS,
    val nightWindowEnabled: Boolean = true,
    val quickBlockDistractionAppsEnabled: Boolean = false,
    val monitoredPackages: Set<String> = emptySet(),
    val activeQuickBlockRemainingMs: Long = 0L,
    val activeQuickBlockCount: Int = 0,
    val calibrationState: DarkRoomCalibrationState = DarkRoomCalibrationState(),
    val triggerCount: Int = 0
)

data class DarkRoomGuardToggleResult(
    val success: Boolean,
    val status: DarkRoomGuardStatus,
    val message: String
)

/** Legacy M18C standalone suspension snapshot retained read-only for upgrade cleanup. */
data class StoredDarkRoomSuspensionState(
    val suspendedPackages: Set<String> = emptySet(),
    val untilWallMs: Long = 0L,
    val untilElapsedMs: Long = 0L,
    val bootCount: Int = WatchdogPreferences.BOOT_COUNT_UNSET
)

/**
 * Direct-Boot-safe (`focuslock_watchdog_de`) persistent store for M18D Dark-Room Guard
 * settings, add-only distraction apps, tightening-only sub-toggles under Timer Lock,
 * bounded self-calibration state, and legacy M18C suspension cleanup.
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

    /** True while Dark-Room Guard's Timer Lock (armed or cooling down) or Core Timer is active. */
    fun isTimerLocked(context: Context): Boolean {
        val appContext = context.applicationContext
        return WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD) ||
            CooldownManager.getPendingCooldown(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD) != null ||
            WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
    }

    fun isNightWindowEnabled(context: Context): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .getBoolean(DE_KEY_NIGHT_WINDOW_ENABLED, true)
    }

    /** Tightening-only while Timer Lock is active: OFF (24/7) allowed; ON (loosening) rejected. */
    fun setNightWindowEnabled(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): Boolean {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val prefs = WatchdogPreferences.getDirectBootSharedPreferences(appContext)
            val current = prefs.getBoolean(DE_KEY_NIGHT_WINDOW_ENABLED, true)
            val decision = DarkRoomGuardMath.evaluateNightWindowSubToggle(
                currentlyEnabled = current,
                requestedEnabled = enabled,
                isTimerLocked = isTimerLocked(appContext),
                forceEmergencyClear = forceEmergencyClear
            )
            if (decision == ShieldMutationDecision.REJECT_LOCKED) return false
            return prefs.edit().putBoolean(DE_KEY_NIGHT_WINDOW_ENABLED, enabled).commit()
        }
    }

    fun isSuspendDistractionAppsEnabled(context: Context): Boolean = synchronized(storeLock) {
        WatchdogPreferences.getDirectBootSharedPreferences(context.applicationContext)
            .getBoolean(DE_KEY_SUSPEND_ON_ENFORCE, false)
    }

    /** Tightening-only while Timer Lock is active: ON allowed; OFF rejected until Timer Lock expires. */
    fun setSuspendDistractionAppsEnabled(context: Context, enabled: Boolean, forceEmergencyClear: Boolean = false): Boolean {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val prefs = WatchdogPreferences.getDirectBootSharedPreferences(appContext)
            val current = prefs.getBoolean(DE_KEY_SUSPEND_ON_ENFORCE, false)
            val decision = DarkRoomGuardMath.evaluateQuickBlockSubToggle(
                currentlyEnabled = current,
                requestedEnabled = enabled,
                isTimerLocked = isTimerLocked(appContext),
                forceEmergencyClear = forceEmergencyClear
            )
            if (decision == ShieldMutationDecision.REJECT_LOCKED) return false
            return prefs.edit().putBoolean(DE_KEY_SUSPEND_ON_ENFORCE, enabled).commit()
        }
    }

    fun getMonitoredPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val prefs = WatchdogPreferences.getDirectBootSharedPreferences(appContext)
            if (prefs.getBoolean(DE_KEY_MONITORED_INITIALIZED, false)) {
                return DarkRoomGuardMath.sanitizeMonitoredPackages(prefs.getStringSet(DE_KEY_MONITORED_PACKAGES, null).orEmpty())
            }
            return DarkRoomGuardMath.sanitizeMonitoredPackages(WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext))
        }
    }

    /** Add-only while Timer Lock is active: additions apply immediately, removals are ignored & rejected. */
    fun setMonitoredPackages(
        context: Context,
        packages: Set<String>,
        forceEmergencyClear: Boolean = false
    ): MonitoredPackagesMutationResult {
        val appContext = context.applicationContext
        synchronized(storeLock) {
            val current = getMonitoredPackages(appContext)
            val result = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(
                currentPackages = current,
                requestedPackages = packages,
                isTimerLocked = isTimerLocked(appContext),
                forceEmergencyClear = forceEmergencyClear
            )
            if (result.allowed || result.resultingPackages != current) {
                WatchdogPreferences.getDirectBootSharedPreferences(appContext)
                    .edit()
                    .putStringSet(DE_KEY_MONITORED_PACKAGES, HashSet(result.resultingPackages))
                    .putBoolean(DE_KEY_MONITORED_INITIALIZED, true)
                    .commit()
            }
            return result
        }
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
            extraBenignPackages = extraBenign,
            warningLightCancelSeconds = DarkRoomGuardMath.GUARD_WARNING_LIGHT_CANCEL_SECONDS
        )
    }
}
