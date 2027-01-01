package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.AlarmClock
import android.telecom.TelecomManager
import android.util.Log
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.domain.DigitalDetoxSessionState
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DigitalDetoxConfig(
    val whitelistPackages: Set<String> = emptySet(),
    val allowedNotificationPackages: Set<String> = emptySet(),
    val muteNotificationsEnabled: Boolean = true,
    val allowedNotificationsCustomized: Boolean = false
)

data class DetoxLockSources(
    val manualSuspendedPackages: Set<String> = emptySet(),
    val quickBlockActivePackages: Set<String> = emptySet(),
    val scheduleActivePackages: Set<String> = emptySet(),
    val extraExternalLockedPackages: Set<String> = emptySet()
)

/**
 * Direct-Boot storage, `AlarmManager.RTC_WAKEUP` expiry scheduling, and runtime safety-set
 * resolution for [DigitalDetoxManager] and [SettingsGuardAccessibilityService].
 */
internal object DigitalDetoxStore {

    private const val TAG = DigitalDetoxManager.TAG
    private const val DE_PREFS_NAME = "focuslock_digital_detox_de"
    internal const val DE_KEY_SESSION_STATE = "session_state_v1"
    internal const val DE_KEY_APPLIED_PACKAGES = "applied_packages_v1"
    private const val DE_KEY_CONFIG_WHITELIST = "config_whitelist_v1"
    private const val DE_KEY_CONFIG_ALLOWED_NOTIFS = "config_allowed_notifs_v1"
    private const val DE_KEY_CONFIG_MUTE_ENABLED = "config_mute_enabled_v1"
    private const val DE_KEY_CONFIG_NOTIFS_CUSTOMIZED = "config_notifs_customized_v1"
    internal const val DE_KEY_ORIGINAL_HOME_COMPONENT = "original_home_component_v1"
    internal const val DE_KEY_RESTORED_HOME_PINNED_COMPONENT = "restored_home_pinned_component_v1"

    private const val REQUEST_CODE_DETOX_EXPIRE = 11_005
    private const val EXPIRY_WAKE_BUFFER_MS = 250L

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    fun notifyStateChanged() {
        _stateVersion.value = _stateVersion.value + 1L
    }

    internal fun getDirectBootSharedPreferences(appContext: Context): SharedPreferences =
        appContext.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    fun readSessionState(appContext: Context): DigitalDetoxSessionState {
        val raw = getDirectBootSharedPreferences(appContext).getString(DE_KEY_SESSION_STATE, null)
        return DigitalDetoxMath.decodeSessionState(raw)
    }

    fun writeSessionState(appContext: Context, state: DigitalDetoxSessionState): Boolean {
        val committed = getDirectBootSharedPreferences(appContext).edit()
            .putString(DE_KEY_SESSION_STATE, DigitalDetoxMath.encodeSessionState(state))
            .commit()
        if (!committed) Log.e(TAG, "Failed committing Digital Detox session state to Direct-Boot storage")
        return committed
    }

    fun readAppliedPackages(appContext: Context): Set<String> =
        getDirectBootSharedPreferences(appContext)
            .getStringSet(DE_KEY_APPLIED_PACKAGES, emptySet())
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

    fun writeSessionAndApplied(
        appContext: Context,
        state: DigitalDetoxSessionState,
        appliedPackages: Set<String>
    ): Boolean {
        val committed = getDirectBootSharedPreferences(appContext).edit()
            .putString(DE_KEY_SESSION_STATE, DigitalDetoxMath.encodeSessionState(state))
            .putStringSet(DE_KEY_APPLIED_PACKAGES, HashSet(appliedPackages))
            .commit()
        if (!committed) Log.e(TAG, "Failed committing Digital Detox session + applied packages")
        return committed
    }

    fun readConfig(appContext: Context): DigitalDetoxConfig {
        val prefs = getDirectBootSharedPreferences(appContext)
        val whitelist = readTrimmedSet(prefs, DE_KEY_CONFIG_WHITELIST)
        val customized = prefs.getBoolean(DE_KEY_CONFIG_NOTIFS_CUSTOMIZED, false)
        val allowedNotifs = if (customized) readTrimmedSet(prefs, DE_KEY_CONFIG_ALLOWED_NOTIFS) else whitelist
        val muteEnabled = prefs.getBoolean(DE_KEY_CONFIG_MUTE_ENABLED, true)
        return DigitalDetoxConfig(
            whitelistPackages = whitelist,
            allowedNotificationPackages = allowedNotifs,
            muteNotificationsEnabled = muteEnabled,
            allowedNotificationsCustomized = customized
        )
    }

    fun writeConfig(appContext: Context, config: DigitalDetoxConfig): Boolean {
        val committed = getDirectBootSharedPreferences(appContext).edit()
            .putStringSet(DE_KEY_CONFIG_WHITELIST, HashSet(config.whitelistPackages))
            .putStringSet(DE_KEY_CONFIG_ALLOWED_NOTIFS, HashSet(config.allowedNotificationPackages))
            .putBoolean(DE_KEY_CONFIG_MUTE_ENABLED, config.muteNotificationsEnabled)
            .putBoolean(DE_KEY_CONFIG_NOTIFS_CUSTOMIZED, config.allowedNotificationsCustomized)
            .commit()
        if (!committed) Log.e(TAG, "Failed committing Digital Detox config")
        return committed
    }

    fun readOriginalHomeComponent(appContext: Context): String? =
        getDirectBootSharedPreferences(appContext)
            .getString(DE_KEY_ORIGINAL_HOME_COMPONENT, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun writeOriginalHomeComponent(appContext: Context, flattenedComponent: String?): Boolean {
        val editor = getDirectBootSharedPreferences(appContext).edit()
        val value = flattenedComponent?.trim()?.takeIf { it.isNotEmpty() }
        if (value == null) editor.remove(DE_KEY_ORIGINAL_HOME_COMPONENT)
        else editor.putString(DE_KEY_ORIGINAL_HOME_COMPONENT, value)
        return editor.commit()
    }

    fun readRestoredHomePinnedComponent(appContext: Context): String? =
        getDirectBootSharedPreferences(appContext)
            .getString(DE_KEY_RESTORED_HOME_PINNED_COMPONENT, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun writeRestoredHomePinnedComponent(appContext: Context, flattenedComponent: String?): Boolean {
        val editor = getDirectBootSharedPreferences(appContext).edit()
        val value = flattenedComponent?.trim()?.takeIf { it.isNotEmpty() }
        if (value == null) editor.remove(DE_KEY_RESTORED_HOME_PINNED_COMPONENT)
        else editor.putString(DE_KEY_RESTORED_HOME_PINNED_COMPONENT, value)
        return editor.commit()
    }

    fun syncExpiryAlarm(appContext: Context, endTimeMs: Long) {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildExpiryPendingIntent(appContext)
        am.cancel(pi)
        if (endTimeMs <= 0L) return
        val triggerAtMs = if (Long.MAX_VALUE - endTimeMs < EXPIRY_WAKE_BUFFER_MS) {
            Long.MAX_VALUE
        } else {
            endTimeMs + EXPIRY_WAKE_BUFFER_MS
        }
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact) {
            val ok = runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }.isSuccess
            if (ok) {
                Log.i(TAG, "Scheduled exact Digital Detox expiry alarm at wall=$triggerAtMs")
                return
            }
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            Log.i(TAG, "Scheduled inexact Digital Detox expiry alarm at wall=$triggerAtMs")
        }.onFailure { Log.w(TAG, "Failed scheduling Digital Detox expiry alarm", it) }
    }

    fun cancelExpiryAlarm(appContext: Context) {
        runCatching {
            appContext.getSystemService(AlarmManager::class.java)?.cancel(buildExpiryPendingIntent(appContext))
        }
    }

    fun collectDynamicProtectedPackages(appContext: Context): Set<String> {
        val protected = HashSet<String>(DigitalDetoxMath.STATIC_PROTECTED_PACKAGES)
        protected.add(appContext.packageName)
        runCatching { protected.addAll(AppSuspensionManager.getProtectedFromFreezePackages(appContext)) }
        protected.addAll(collectDynamicCallAndAlarmPackages(appContext))
        return protected
    }

    fun collectDynamicCallAndAlarmPackages(appContext: Context): Set<String> {
        val exempt = HashSet<String>(DigitalDetoxMath.CALL_AND_EMERGENCY_PACKAGES)
        exempt.addAll(DigitalDetoxMath.CLOCK_AND_ALARM_PACKAGES)
        val pm = appContext.packageManager
        runCatching {
            val tm = appContext.getSystemService(TelecomManager::class.java)
            tm?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let { exempt.add(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tm?.systemDialerPackage?.takeIf { it.isNotBlank() }?.let { exempt.add(it) }
            }
        }
        exempt.addAll(queryActivityPackages(pm, Intent(Intent.ACTION_DIAL)))
        exempt.addAll(queryActivityPackages(pm, Intent(AlarmClock.ACTION_SHOW_ALARMS)))
        exempt.addAll(queryActivityPackages(pm, Intent(AlarmClock.ACTION_SET_ALARM)))
        return exempt
    }

    fun collectDynamicHomeLauncherPackages(appContext: Context): Set<String> {
        val launchers = HashSet<String>(DigitalDetoxMath.DEFAULT_HOME_LAUNCHER_PACKAGES)
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        launchers.addAll(queryActivityPackages(appContext.packageManager, homeIntent))
        launchers.remove(appContext.packageName)
        launchers.remove("com.sec.android.emergencylauncher")
        return launchers
    }

    fun collectLaunchableUserPackages(appContext: Context): Set<String> {
        val protected = collectDynamicProtectedPackages(appContext)
        return runCatching {
            AppSuspensionManager.loadLaunchableApps(appContext)
                .asSequence()
                .map { it.packageName }
                .filter { !DigitalDetoxMath.isProtectedPackage(it, protected) }
                .toSet()
        }.getOrDefault(emptySet())
    }

    fun loadSelectableLaunchableApps(appContext: Context): List<InstalledAppItem> {
        val protected = collectDynamicProtectedPackages(appContext)
        return runCatching {
            AppSuspensionManager.loadLaunchableApps(appContext)
                .filter {
                    (!it.isProtectedFromFreeze || DigitalDetoxMath.isSuspendableSamsungMediaOrBrowser(it.packageName)) &&
                        !DigitalDetoxMath.isProtectedPackage(it.packageName, protected)
                }
                .sortedBy { it.label.lowercase(Locale.ROOT) }
        }.getOrDefault(emptyList())
    }

    fun collectLockSources(appContext: Context): DetoxLockSources {
        val manual = LinkedHashSet<String>()
        manual.addAll(WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext))
        manual.addAll(WatchdogPreferences.getHiddenPackagesDirectBoot(appContext))

        val quickBlock = runCatching { QuickBlockManager.getActivePackages(appContext) }.getOrDefault(emptySet())

        val scheduleApplied = WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)
        val scheduleWindowActive = runCatching {
            ScheduleMath.isAnyRuleActiveAt(WatchdogPreferences.getScheduleRulesDirectBoot(appContext), ZonedDateTime.now())
        }.getOrDefault(false)
        val schedule = if (scheduleApplied || scheduleWindowActive) {
            WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
        } else {
            emptySet()
        }

        val extraExternal = LinkedHashSet<String>()
        if (WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)) {
            extraExternal.add(QuickBlockReconcileMath.CHROME_PACKAGE)
            extraExternal.addAll(WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext))
        }
        if (WatchdogPreferences.isOemEscapeLockEnabledDirectBoot(appContext)) {
            extraExternal.addAll(WatchdogPreferences.getOemEscapeHiddenPackagesDirectBoot(appContext))
            extraExternal.addAll(WatchdogPreferences.getOemEscapeSelectedPackagesDirectBoot(appContext))
        }
        return DetoxLockSources(
            manualSuspendedPackages = manual,
            quickBlockActivePackages = quickBlock,
            scheduleActivePackages = schedule,
            extraExternalLockedPackages = extraExternal
        )
    }

    private fun queryActivityPackages(pm: PackageManager, intent: Intent): Set<String> = runCatching {
        val flags = PackageManager.MATCH_ALL
        val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, flags)
        }
        infos.mapNotNull { it.activityInfo?.packageName?.takeIf { pkg -> pkg.isNotBlank() } }.toSet()
    }.getOrDefault(emptySet())

    private fun readTrimmedSet(prefs: SharedPreferences, key: String): Set<String> =
        prefs.getStringSet(key, emptySet())
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

    private fun buildExpiryPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, ScheduleAlarmReceiver::class.java).apply {
            action = DigitalDetoxManager.ACTION_DIGITAL_DETOX_EXPIRE
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE_DETOX_EXPIRE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
