package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.QuickBlockEngine
import com.focuslock.app.domain.QuickBlockPerAppMath
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.QuickBlockSession
import com.focuslock.app.domain.QuickBlockSource
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class StoredQuickBlockState(
    val sessions: List<QuickBlockSession>,
    val appliedPackages: Set<String>,
    val savedBootCount: Int
)

/**
 * Direct-Boot storage, `AlarmManager` (`ELAPSED_REALTIME_WAKEUP`) expiry scheduling,
 * and live state-change notifications for [QuickBlockManager].
 */
internal object QuickBlockStorageAlarmHelper {

    private const val TAG = QuickBlockManager.TAG
    private const val DE_PREFS_NAME = "focuslock_quick_block_de"
    internal const val DE_KEY_SESSIONS = "active_sessions_v1"
    private const val DE_KEY_APPLIED_PACKAGES = "applied_packages_v1"
    internal const val DE_KEY_BOOT_COUNT = "saved_boot_count_v1"
    private const val REQUEST_CODE_QUICK_BLOCK_EXPIRE = 11_004
    private const val EXPIRY_WAKE_BUFFER_MS = 250L

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    fun notifyStateChanged() {
        _stateVersion.value = _stateVersion.value + 1L
    }

    internal fun getDirectBootSharedPreferences(appContext: Context): SharedPreferences =
        appContext.applicationContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    internal fun readNextExpiryElapsedMs(prefs: SharedPreferences, currentBootCount: Int): Long {
        val savedBootCount = prefs.getInt(DE_KEY_BOOT_COUNT, QuickBlockReconcileMath.BOOT_COUNT_UNSET)
        val sessions = QuickBlockPerAppMath.toPerPackageSessions(
            QuickBlockEngine.decodeSessions(prefs.getString(DE_KEY_SESSIONS, null))
        )
        if (sessions.isEmpty()) return 0L
        if (savedBootCount >= 0 && currentBootCount >= 0 && savedBootCount != currentBootCount) {
            return 1L // Force immediate reconcile on next check to prune pre-reboot sessions
        }
        return sessions.minOfOrNull { it.endsAtElapsedMs } ?: 0L
    }

    private fun getDeviceProtectedPrefs(appContext: Context): SharedPreferences =
        getDirectBootSharedPreferences(appContext)

    fun readState(appContext: Context): StoredQuickBlockState {
        val prefs = getDeviceProtectedPrefs(appContext)
        val sessions = QuickBlockPerAppMath.toPerPackageSessions(
            QuickBlockEngine.decodeSessions(prefs.getString(DE_KEY_SESSIONS, null))
        )
        val applied = prefs.getStringSet(DE_KEY_APPLIED_PACKAGES, emptySet())
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        val savedBootCount = prefs.getInt(DE_KEY_BOOT_COUNT, QuickBlockReconcileMath.BOOT_COUNT_UNSET)
        return StoredQuickBlockState(sessions, applied, savedBootCount)
    }

    fun writeSessionsAndBootCount(
        appContext: Context,
        sessions: List<QuickBlockSession>,
        bootCount: Int
    ): Boolean {
        val normalized = QuickBlockPerAppMath.toPerPackageSessions(sessions)
        val committed = getDeviceProtectedPrefs(appContext).edit()
            .putString(DE_KEY_SESSIONS, QuickBlockEngine.encodeSessions(normalized))
            .putInt(DE_KEY_BOOT_COUNT, bootCount)
            .commit()
        if (!committed) Log.e(TAG, "Failed to commit Quick Block sessions to Direct-Boot storage")
        return committed
    }

    fun writeState(
        appContext: Context,
        sessions: List<QuickBlockSession>,
        appliedPackages: Set<String>,
        bootCount: Int
    ): Boolean {
        val normalized = QuickBlockPerAppMath.toPerPackageSessions(sessions)
        val committed = getDeviceProtectedPrefs(appContext).edit()
            .putString(DE_KEY_SESSIONS, QuickBlockEngine.encodeSessions(normalized))
            .putStringSet(DE_KEY_APPLIED_PACKAGES, HashSet(appliedPackages))
            .putInt(DE_KEY_BOOT_COUNT, bootCount)
            .commit()
        if (!committed) Log.e(TAG, "Failed to commit Quick Block state to Direct-Boot storage")
        return committed
    }

    fun syncExpiryAlarm(appContext: Context, activeSessions: List<QuickBlockSession>) {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildExpiryPendingIntent(appContext)
        am.cancel(pi)
        val nextExpiryElapsedMs = activeSessions.minOfOrNull { it.endsAtElapsedMs } ?: return
        val triggerAtElapsedMs = if (Long.MAX_VALUE - nextExpiryElapsedMs < EXPIRY_WAKE_BUFFER_MS) {
            Long.MAX_VALUE
        } else {
            nextExpiryElapsedMs + EXPIRY_WAKE_BUFFER_MS
        }
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact) {
            val ok = runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pi)
            }.isSuccess
            if (ok) {
                Log.i(TAG, "Scheduled exact Quick Block expiry alarm at elapsed=$triggerAtElapsedMs")
                return
            }
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pi)
            Log.i(TAG, "Scheduled inexact Quick Block expiry alarm at elapsed=$triggerAtElapsedMs")
        }.onFailure { Log.w(TAG, "Failed scheduling Quick Block expiry alarm", it) }
    }

    fun cancelExpiryAlarm(appContext: Context) {
        runCatching {
            appContext.getSystemService(AlarmManager::class.java)?.cancel(buildExpiryPendingIntent(appContext))
        }
    }

    internal fun parseExternalSource(raw: String): QuickBlockSource = when (raw.trim().uppercase()) {
        "DARK_ROOM", "DARK_ROOM_GUARD" -> QuickBlockSource.DARK_ROOM_GUARD
        "RESET_TIMER" -> QuickBlockSource.RESET_TIMER
        else -> QuickBlockSource.MANUAL
    }

    internal fun collectExtraProtectedPackages(appContext: Context, includeDarkRoomBenign: Boolean = false): Set<String> {
        val protected = HashSet<String>().apply { add(appContext.packageName) }
        if (includeDarkRoomBenign) protected.addAll(DarkRoomGuardMath.BENIGN_ALWAYS_EXCLUDED_PACKAGES)
        runCatching { protected.addAll(AppSuspensionManager.getProtectedFromFreezePackages(appContext)) }
        return protected
    }

    internal fun collectExternalLockReasons(appContext: Context, browserLockArmed: Boolean): Map<String, Set<String>> {
        val reasons = HashMap<String, MutableSet<String>>()
        fun addReason(pkgs: Collection<String>, tag: String) {
            for (pkg in pkgs) pkg.trim().takeIf { it.isNotEmpty() }?.let { reasons.getOrPut(it) { LinkedHashSet() }.add(tag) }
        }
        addReason(WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext), "manual")
        addReason(WatchdogPreferences.getHiddenPackagesDirectBoot(appContext), "manual")
        val scheduleApplied = WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)
        val scheduleWindowActive = runCatching {
            ScheduleMath.isAnyRuleActiveAt(WatchdogPreferences.getScheduleRulesDirectBoot(appContext), ZonedDateTime.now())
        }.getOrDefault(false)
        if (scheduleApplied || scheduleWindowActive) addReason(WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext), "overnight_schedule")
        if (browserLockArmed) {
            addReason(listOf(QuickBlockReconcileMath.CHROME_PACKAGE), "browser_lock")
            addReason(WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext), "browser_lock")
        }
        if (WatchdogPreferences.isOemEscapeLockEnabledDirectBoot(appContext)) {
            addReason(WatchdogPreferences.getOemEscapeHiddenPackagesDirectBoot(appContext), "oem_escape_lock")
            addReason(WatchdogPreferences.getOemEscapeSelectedPackagesDirectBoot(appContext), "oem_escape_lock")
        }
        val detoxOwned = runCatching { DigitalDetoxManager.getActiveOwnedPackages(appContext) }.getOrDefault(emptySet())
        if (detoxOwned.isNotEmpty()) {
            addReason(detoxOwned, "digital_detox")
        }
        return reasons
    }

    private fun buildExpiryPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
            action = QuickBlockManager.ACTION_QUICK_BLOCK_EXPIRE
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE_QUICK_BLOCK_EXPIRE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
