package com.focuslock.app

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.focuslock.app.domain.ResetTimerMath
import com.focuslock.app.domain.ResetTimerPreset
import com.focuslock.app.domain.ResetTimerState
import com.focuslock.app.domain.ScheduleCodec
import com.focuslock.app.domain.ScheduleRule
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.legacyDataStore by preferencesDataStore(name = "focuslock_prefs")

object WatchdogPreferences {
    private const val TAG = "FocusLockPrefs"
    private const val SHIELD_TAG = "FocusLock"
    private const val DE_PREFS_NAME = "focuslock_watchdog_de"
    private const val DE_KEY_GUARDED_SERVICES = "guarded_services"
    private const val DE_KEY_MIGRATED_V1 = "migrated_from_datastore_v1"
    private const val DE_KEY_BOOT_SHIELD_ENABLED = "boot_shield_enabled"
    private const val DE_KEY_LAST_SHIELDED_BOOT_COUNT = "last_shielded_boot_count"
    private const val DE_KEY_HIDDEN_PACKAGES = "hidden_packages"
    private const val DE_KEY_TIME_TAMPER_LOCK_ENABLED = "time_tamper_lock_enabled"
    private const val DE_KEY_PROFILE_BLOCK_ENABLED = "profile_block_enabled"
    private const val DE_KEY_UNLOCK_COOLDOWN_MS = "unlock_cooldown_ms"
    private const val DE_KEY_PENDING_COOLDOWNS_JSON = "pending_cooldowns_json"
    private const val DE_KEY_ARMED_LOCK_DURATIONS_JSON = "armed_lock_durations_json"
    private const val DE_KEY_USER_CONTROL_LOCK_ENABLED = "user_control_lock_enabled"
    private const val DE_KEY_HIDE_BOOT_SHIELD_EXIT = "hide_boot_shield_exit_button"
    private const val DE_KEY_ADB_LOCK_ENABLED = "adb_lock_enabled"
    private const val DE_KEY_SAFE_BOOT_LOCK_ENABLED = "safe_boot_lock_enabled"
    private const val DE_KEY_PREFERRED_LOCK_DURATIONS_JSON = "preferred_lock_durations_json"
    private const val DE_KEY_INSTALL_LOCK_ENABLED = "install_lock_enabled"
    private const val DE_KEY_UNINSTALL_LOCK_ENABLED = "uninstall_lock_enabled"
    private const val DE_KEY_LAUNCHER_LOCK_ENABLED = "launcher_lock_enabled"
    private const val DE_KEY_DEFAULT_APPS_LOCK_ENABLED = "default_apps_lock_enabled"
    private const val DE_KEY_RECENTS_LOCK_ENABLED = "recents_lock_enabled"
    private const val DE_KEY_BROWSER_LOCK_ENABLED = "browser_lock_enabled"
    private const val DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES = "browser_lock_suspended_packages"
    private const val DE_KEY_USER_SUSPENDED_PACKAGES = "user_suspended_packages"
    private const val DE_KEY_CHROME_POLICY_LOCK_ENABLED = "chrome_policy_lock_enabled"
    private const val DE_KEY_CHROME_POLICY_CONFIG_JSON = "chrome_policy_config_json"
    private const val DE_KEY_CHROME_ACCOUNT_GUARD_LOCK_ENABLED = "chrome_account_guard_lock_enabled"
    internal const val DE_KEY_HISTORY_ACCOUNTABILITY_LOCK_ENABLED = "history_accountability_lock_enabled"
    internal const val DE_KEY_HISTORY_LOCK_BOOT_COUNT = "history_accountability_lock_boot_count"
    internal const val DE_KEY_HISTORY_LOCK_TARGET_ELAPSED_MS = "history_accountability_lock_target_elapsed_ms"
    internal const val DE_KEY_HISTORY_LOCK_TARGET_WALL_MS = "history_accountability_lock_target_wall_ms"
    internal const val DE_KEY_HISTORY_LOCK_STARTED_WALL_MS = "history_accountability_lock_started_wall_ms"
    internal const val DE_KEY_HISTORY_LOCK_DURATION_MS = "history_accountability_lock_duration_ms"
    private const val DE_KEY_DNS_LOCK_ENABLED = "dns_lock_enabled"
    private const val DE_KEY_DNS_PROVIDER_HOSTNAME = "dns_provider_hostname"
    private const val DE_KEY_DEFAULT_APP_LOCK_DURATION_MS = "default_app_lock_duration_ms"
    private const val DE_KEY_COMPANION_SHIELD_LOCK_ENABLED = "companion_shield_lock_enabled"
    internal const val DE_KEY_PROTECTED_COMPANION_PACKAGES = "protected_companion_packages"
    internal const val DE_KEY_WATCHDOG_LOCK_ENABLED = "watchdog_lock_enabled"
    internal const val DE_KEY_OVERLAY_GUARD_LOCK_ENABLED = "overlay_guard_lock_enabled"
    internal const val DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN = "overlay_guard_block_entire_screen"
    private const val DE_KEY_UNKNOWN_SOURCES_LOCK_ENABLED = "unknown_sources_lock_enabled"
    private const val DE_KEY_APPS_CONTROL_LOCK_ENABLED = "apps_control_lock_enabled"
    private const val DE_KEY_WEBVIEW_SHIELD_LOCK_ENABLED = "webview_shield_lock_enabled"
    private const val DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES = "webview_shield_synced_packages"
    private const val DE_KEY_ASSIST_KEYGUARD_LOCK_ENABLED = "assist_keyguard_lock_enabled"
    private const val DE_KEY_OEM_ESCAPE_LOCK_ENABLED = "oem_escape_lock_enabled"
    private const val DE_KEY_OEM_ESCAPE_SELECTED_PACKAGES = "oem_escape_selected_packages"
    private const val DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES = "oem_escape_hidden_packages"
    private const val DE_KEY_RECOVERY_ENABLED = "recovery_enabled"
    private const val DE_KEY_RECOVERY_SALT_HEX = "recovery_salt_hex"
    private const val DE_KEY_RECOVERY_HASH_HEX = "recovery_hash_hex"
    private const val DE_KEY_RECOVERY_ALGO = "recovery_algo"
    private const val DE_KEY_RECOVERY_FAILED_ATTEMPTS = "recovery_failed_attempts"
    private const val DE_KEY_RECOVERY_LOCKOUT_BOOT_COUNT = "recovery_lockout_boot_count"
    private const val DE_KEY_RECOVERY_LOCKOUT_TARGET_ELAPSED_MS = "recovery_lockout_target_elapsed_ms"
    private const val DE_KEY_RECOVERY_LOCKOUT_TARGET_WALL_MS = "recovery_lockout_target_wall_ms"
    private const val DE_KEY_SCHEDULE_RULES_SERIALIZED = "schedule_rules_serialized"
    private const val DE_KEY_SCHEDULE_TARGET_PACKAGES = "schedule_target_packages"
    private const val DE_KEY_SCHEDULE_APPLIED_ACTIVE = "schedule_applied_active"
    internal const val DE_KEY_RESET_TIMER_STATE_JSON = "reset_timer_state_json"
    internal const val DE_KEY_GRAYSCALE_ENABLED = "grayscale_shield_enabled"
    internal const val DE_KEY_ZEN_SHIELD_ENABLED = "zen_shield_enabled"
    internal const val DE_KEY_ADULT_GAME_HUBS_ENABLED = "adult_game_hubs_enabled"
    internal const val DE_KEY_PROXY_TRANSLATE_BYPASS_ENABLED = "proxy_translate_bypass_enabled"
    internal const val DE_KEY_AI_ADULT_HUBS_ENABLED = "ai_adult_hubs_enabled"
    internal const val DE_KEY_CUSTOM_URL_BLOCKLIST_JSON = "custom_url_blocklist_json"
    internal const val DE_KEY_SELF_UNINSTALL_LOCK_ENABLED = "self_uninstall_lock_enabled"
    internal const val DE_KEY_SELF_UPDATE_LOCK_ENABLED = "self_update_lock_enabled"
    internal const val DE_KEY_APP_STORES_LOCK_ENABLED = "app_stores_lock_enabled"
    internal const val DE_KEY_APP_STORES_LOCK_SUSPENDED_PACKAGES = "app_stores_lock_suspended_packages"
    internal const val DE_KEY_APP_STORES_LOCK_HIDDEN_PACKAGES = "app_stores_lock_hidden_packages"
    internal const val DE_KEY_HISTORY_CARD_LOCK_ARMED = "history_card_lock_armed"
    internal const val DE_KEY_URL_BLOCKLIST_CARD_LOCK_ARMED = "url_blocklist_card_lock_armed"
    internal const val DE_KEY_ZEN_GRAYSCALE_CARD_LOCK_ARMED = "zen_grayscale_card_lock_armed"
    internal const val DE_KEY_PRIVATE_DNS_CARD_LOCK_ARMED = "private_dns_card_lock_armed"
    internal const val DE_KEY_CONTENT_SHIELD_LOCK_ARMED = "content_shield_lock_armed"
    internal const val DE_KEY_PLAY_STORE_LOCK_ARMED = "play_store_lock_armed"
    internal const val DE_KEY_CHROME_POLICIES_LOCK_ARMED = "chrome_policies_lock_armed"
    internal const val DE_KEY_WEBSITE_BLOCKS_LOCK_ARMED = "website_blocks_lock_armed"
    internal const val DE_KEY_EXPLICIT_SEARCH_LOCK_ARMED = "explicit_search_lock_armed"
    internal const val DE_KEY_DETOX_SCHEDULES_LOCK_ARMED = "detox_schedules_lock_armed"
    internal const val DE_KEY_WEBSITE_BLOCKS_PERMANENT_ENABLED = "website_blocks_permanent_enabled"
    internal const val DE_KEY_DARK_ROOM_GUARD_ENABLED = "dark_room_guard_enabled"
    internal const val DE_KEY_DARK_ROOM_CARD_LOCK_ARMED = "dark_room_card_lock_armed"
    internal const val DE_KEY_BINGE_VELOCITY_ENABLED = "binge_velocity_enabled"
    internal const val DE_KEY_BINGE_VELOCITY_CARD_LOCK_ARMED = "binge_velocity_card_lock_armed"
    internal const val DE_KEY_USAGE_ACCESS_EXEMPT_UNTIL_ELAPSED_MS = "usage_access_exempt_until_elapsed_ms"

    const val BOOT_COUNT_UNSET = -1
    const val DEFAULT_UNLOCK_COOLDOWN_MS = 30_000L
    const val DEFAULT_DNS_PROVIDER_HOSTNAME = "family.adguard-dns.com"

    private val LEGACY_GUARDED_SERVICES_KEY = stringSetPreferencesKey("guarded_services")

    private val prefsLock = Any()
    private val migrationMutex = Mutex()
    private val guardedStateFlow = MutableStateFlow<Set<String>>(emptySet())
    private val bootShieldEnabledStateFlow = MutableStateFlow(false)
    private val hiddenPackagesStateFlow = MutableStateFlow<Set<String>>(emptySet())
    private val unlockCooldownMsStateFlow = MutableStateFlow(DEFAULT_UNLOCK_COOLDOWN_MS)
    private val hideBootShieldExitStateFlow = MutableStateFlow(false)
    private val watchdogLockEnabledStateFlow = MutableStateFlow(false)

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var bootShieldLoadedFromDisk = false

    @Volatile
    private var hiddenPackagesLoadedFromDisk = false

    @Volatile
    private var unlockCooldownLoadedFromDisk = false

    @Volatile
    private var hideBootShieldExitLoadedFromDisk = false

    @Volatile
    private var watchdogLockLoadedFromDisk = false

    @Volatile
    private var cachedDeContext: Context? = null

    fun isUserUnlocked(context: Context): Boolean {
        val um = context.applicationContext.getSystemService(UserManager::class.java)
        return um?.isUserUnlocked == true
    }

    private fun getDeviceProtectedContext(context: Context): Context {
        cachedDeContext?.let { return it }
        val appContext = context.applicationContext
        val resolved = if (appContext.isDeviceProtectedStorage) {
            appContext
        } else {
            appContext.createDeviceProtectedStorageContext()
        }
        cachedDeContext = resolved
        return resolved
    }

    internal fun getDirectBootSharedPreferences(context: Context): SharedPreferences {
        return getDeviceProtectedContext(context.applicationContext)
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * Checks pending cooldown JSON directly under [prefsLock] without invoking CooldownManager
     * to prevent AB-BA lock-order deadlocks with CooldownManager.cooldownLock.
     */
    private fun hasPendingCooldownKeyLocked(dePrefs: SharedPreferences, lockKey: String): Boolean {
        val raw = dePrefs.getString(DE_KEY_PENDING_COOLDOWNS_JSON, "{}") ?: "{}"
        if (raw.isBlank() || raw == "{}") return false
        return runCatching {
            val root = JSONObject(raw)
            root.has(lockKey) && root.optJSONObject(lockKey) != null
        }.getOrDefault(false)
    }

    private fun readDeSetLocked(context: Context): Set<String> {
        val dePrefs = getDeviceProtectedContext(context)
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        // Copy into an immutable Set to avoid Android's SharedPreferences mutable-reference quirk
        return dePrefs.getStringSet(DE_KEY_GUARDED_SERVICES, null)?.toSet() ?: emptySet()
    }

    private fun isMigratedLocked(context: Context): Boolean {
        val dePrefs = getDeviceProtectedContext(context)
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        return dePrefs.getBoolean(DE_KEY_MIGRATED_V1, false)
    }

    fun getGuardedServicesDirectBoot(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val current = readDeSetLocked(appContext)
            guardedStateFlow.value = current
            loadedFromDisk = true
            return current
        }
    }

    suspend fun migrateLegacyIfNeeded(context: Context) {
        val appContext = context.applicationContext
        if (appContext.isDeviceProtectedStorage || !isUserUnlocked(appContext)) return
        if (synchronized(prefsLock) { isMigratedLocked(appContext) }) return

        withContext(Dispatchers.IO) {
            migrationMutex.withLock {
                if (appContext.isDeviceProtectedStorage || !isUserUnlocked(appContext)) return@withLock
                if (synchronized(prefsLock) { isMigratedLocked(appContext) }) return@withLock

                val legacySet = try {
                    appContext.legacyDataStore.data
                        .catch { exception ->
                            if (exception is IOException) {
                                emit(emptyPreferences())
                            } else {
                                throw exception
                            }
                        }
                        .map { prefs -> prefs[LEGACY_GUARDED_SERVICES_KEY] ?: emptySet() }
                        .first()
                } catch (e: Exception) {
                    // Do not mark migrated if CE storage was temporarily unavailable
                    Log.w(TAG, "Deferring legacy preference migration until CE storage is ready", e)
                    return@withLock
                }

                synchronized(prefsLock) {
                    if (isMigratedLocked(appContext)) return@synchronized
                    val existingDe = readDeSetLocked(appContext)
                    val merged = existingDe + legacySet
                    val dePrefs = getDeviceProtectedContext(appContext)
                        .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
                    val committed = dePrefs.edit()
                        .putStringSet(DE_KEY_GUARDED_SERVICES, HashSet(merged))
                        .putBoolean(DE_KEY_MIGRATED_V1, true)
                        .commit()
                    if (committed) {
                        guardedStateFlow.value = merged
                        loadedFromDisk = true
                    } else {
                        Log.e(TAG, "Failed to commit migrated guarded services to DE storage")
                    }
                }
            }
        }
    }

    fun guardedServicesFlow(context: Context): Flow<Set<String>> {
        val appContext = context.applicationContext
        return guardedStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!loadedFromDisk) {
                    getGuardedServicesDirectBoot(appContext)
                }
                migrateLegacyIfNeeded(appContext)
            }
        }
    }

    suspend fun getGuardedServicesOnce(context: Context): Set<String> {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            migrateLegacyIfNeeded(appContext)
            getGuardedServicesDirectBoot(appContext)
        }
    }

    fun addGuardedServiceDirectBoot(context: Context, componentString: String): Boolean {
        val trimmed = componentString.trim()
        if (trimmed.isEmpty()) return false
        val appContext = context.applicationContext
        val targetComponent = ComponentName.unflattenFromString(trimmed)
        synchronized(prefsLock) {
            val current = readDeSetLocked(appContext)
            val alreadyPresent = current.any { existing ->
                val eTrim = existing.trim()
                if (eTrim == trimmed) {
                    true
                } else if (targetComponent != null) {
                    ComponentName.unflattenFromString(eTrim) == targetComponent
                } else {
                    false
                }
            }
            if (alreadyPresent) {
                guardedStateFlow.value = current
                loadedFromDisk = true
                return true
            }
            val updated = current + trimmed
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(DE_KEY_GUARDED_SERVICES, HashSet(updated))
                .commit()
            if (committed) {
                guardedStateFlow.value = updated
                loadedFromDisk = true
                Log.i(SHIELD_TAG, "Watchdog auto-guarded service added: $trimmed")
            } else {
                Log.e(TAG, "Failed to auto-guard service $trimmed in DE storage")
            }
            return committed
        }
    }

    suspend fun toggleService(context: Context, componentString: String): Boolean {
        val appContext = context.applicationContext
        val trimmed = componentString.trim()
        if (trimmed.isEmpty()) return false
        val targetComponent = ComponentName.unflattenFromString(trimmed)
        val guardComponent = SettingsGuardAccessibilityService.componentName(appContext)
        return withContext(Dispatchers.IO) {
            migrateLegacyIfNeeded(appContext)
            synchronized(prefsLock) {
                val dePrefs = getDeviceProtectedContext(appContext)
                    .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
                val current = readDeSetLocked(appContext)
                val matchingEntries = current.filter { existing ->
                    val eTrim = existing.trim()
                    if (eTrim == trimmed) {
                        true
                    } else if (targetComponent != null) {
                        ComponentName.unflattenFromString(eTrim) == targetComponent
                    } else {
                        false
                    }
                }
                val isRemoving = matchingEntries.isNotEmpty()
                if (isRemoving) {
                    val watchdogLocked = dePrefs.getBoolean(DE_KEY_WATCHDOG_LOCK_ENABLED, false) ||
                        hasPendingCooldownKeyLocked(dePrefs, CooldownManager.LOCK_KEY_WATCHDOG)
                    if (watchdogLocked) {
                        Log.w(SHIELD_TAG, "Watchdog lock active; refused removing guarded service: $trimmed")
                        return@withContext false
                    }
                    val isGuardTarget = targetComponent == guardComponent
                    val overlayLocked = isGuardTarget && (
                        dePrefs.getBoolean(DE_KEY_OVERLAY_GUARD_LOCK_ENABLED, false) ||
                            hasPendingCooldownKeyLocked(dePrefs, CooldownManager.LOCK_KEY_OVERLAY_GUARD)
                        )
                    if (overlayLocked) {
                        Log.w(SHIELD_TAG, "Overlay guard lock active; refused removing FocusLock Guard: $trimmed")
                        return@withContext false
                    }
                }
                val updated = current.toMutableSet()
                if (isRemoving) {
                    updated.removeAll(matchingEntries.toSet())
                } else {
                    updated.add(trimmed)
                }
                val immutable = updated.toSet()
                val committed = dePrefs.edit()
                    .putStringSet(DE_KEY_GUARDED_SERVICES, HashSet(immutable))
                    .commit()
                if (committed) {
                    guardedStateFlow.value = immutable
                    loadedFromDisk = true
                } else {
                    Log.e(TAG, "Failed to persist toggled guarded service to DE storage")
                }
                committed
            }
        }
    }

    fun getCurrentBootCount(context: Context): Int {
        return try {
            Settings.Global.getInt(
                context.applicationContext.contentResolver,
                Settings.Global.BOOT_COUNT,
                BOOT_COUNT_UNSET
            )
        } catch (e: Exception) {
            Log.e(SHIELD_TAG, "Failed to read Settings.Global.BOOT_COUNT", e)
            BOOT_COUNT_UNSET
        }
    }

    fun isBootShieldEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val enabled = dePrefs.getBoolean(DE_KEY_BOOT_SHIELD_ENABLED, false)
            bootShieldEnabledStateFlow.value = enabled
            bootShieldLoadedFromDisk = true
            return enabled
        }
    }

    fun bootShieldEnabledFlow(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext
        return bootShieldEnabledStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!bootShieldLoadedFromDisk) {
                    isBootShieldEnabledDirectBoot(appContext)
                }
            }
        }
    }

    fun setBootShieldEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_BOOT_SHIELD_ENABLED, enabled)
                .commit()
            if (committed) {
                bootShieldEnabledStateFlow.value = enabled
                bootShieldLoadedFromDisk = true
                Log.i(SHIELD_TAG, "BootShield preference updated: enabled=$enabled")
            } else {
                Log.e(SHIELD_TAG, "Failed to persist bootShieldEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    suspend fun setBootShieldEnabled(context: Context, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            setBootShieldEnabledDirectBoot(context, enabled)
        }
    }

    fun getLastShieldedBootCountDirectBoot(context: Context): Int {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getInt(DE_KEY_LAST_SHIELDED_BOOT_COUNT, BOOT_COUNT_UNSET)
        }
    }

    fun setLastShieldedBootCountDirectBoot(context: Context, bootCount: Int): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putInt(DE_KEY_LAST_SHIELDED_BOOT_COUNT, bootCount)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist lastShieldedBootCount=$bootCount to DE storage")
            }
            return committed
        }
    }

    private fun readHiddenPackagesLocked(context: Context): Set<String> {
        val dePrefs = getDeviceProtectedContext(context)
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        // Copy into an immutable Set to avoid Android's SharedPreferences mutable-reference quirk
        return dePrefs.getStringSet(DE_KEY_HIDDEN_PACKAGES, null)?.toSet() ?: emptySet()
    }

    fun getHiddenPackagesDirectBoot(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val current = readHiddenPackagesLocked(appContext)
            hiddenPackagesStateFlow.value = current
            hiddenPackagesLoadedFromDisk = true
            return current
        }
    }

    fun hiddenPackagesFlow(context: Context): Flow<Set<String>> {
        val appContext = context.applicationContext
        return hiddenPackagesStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!hiddenPackagesLoadedFromDisk) {
                    getHiddenPackagesDirectBoot(appContext)
                }
            }
        }
    }

    fun addHiddenPackageDirectBoot(context: Context, packageName: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readHiddenPackagesLocked(appContext).toMutableSet()
            updated.add(packageName)
            val immutable = updated.toSet()
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(DE_KEY_HIDDEN_PACKAGES, HashSet(immutable))
                .commit()
            if (committed) {
                hiddenPackagesStateFlow.value = immutable
                hiddenPackagesLoadedFromDisk = true
            } else {
                Log.e(SHIELD_TAG, "Failed to add $packageName to hiddenPackages in DE storage")
            }
            return committed
        }
    }

    fun removeHiddenPackageDirectBoot(context: Context, packageName: String): Boolean {
        return removeHiddenPackagesDirectBoot(context, listOf(packageName))
    }

    fun removeHiddenPackagesDirectBoot(context: Context, packagesToRemove: Collection<String>): Boolean {
        if (packagesToRemove.isEmpty()) return true
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readHiddenPackagesLocked(appContext).toMutableSet()
            updated.removeAll(packagesToRemove.toSet())
            val immutable = updated.toSet()
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(DE_KEY_HIDDEN_PACKAGES, HashSet(immutable))
                .commit()
            if (committed) {
                hiddenPackagesStateFlow.value = immutable
                hiddenPackagesLoadedFromDisk = true
            } else {
                Log.e(SHIELD_TAG, "Failed to remove ${packagesToRemove.size} package(s) from hiddenPackages in DE storage")
            }
            return committed
        }
    }

    fun isTimeTamperLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_TIME_TAMPER_LOCK_ENABLED, false)
        }
    }

    fun setTimeTamperLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_TIME_TAMPER_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist timeTamperLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun isProfileBlockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_PROFILE_BLOCK_ENABLED, false)
        }
    }

    fun setProfileBlockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_PROFILE_BLOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist profileBlockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun getUnlockCooldownMsDirectBoot(context: Context): Long {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val value = dePrefs.getLong(DE_KEY_UNLOCK_COOLDOWN_MS, DEFAULT_UNLOCK_COOLDOWN_MS)
                .coerceAtLeast(1_000L)
            unlockCooldownMsStateFlow.value = value
            unlockCooldownLoadedFromDisk = true
            return value
        }
    }

    fun unlockCooldownMsFlow(context: Context): Flow<Long> {
        val appContext = context.applicationContext
        return unlockCooldownMsStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!unlockCooldownLoadedFromDisk) {
                    getUnlockCooldownMsDirectBoot(appContext)
                }
            }
        }
    }

    suspend fun setUnlockCooldownMs(context: Context, durationMs: Long) {
        val safeDuration = durationMs.coerceAtLeast(1_000L)
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            synchronized(prefsLock) {
                val dePrefs = getDeviceProtectedContext(appContext)
                    .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
                val committed = dePrefs.edit()
                    .putLong(DE_KEY_UNLOCK_COOLDOWN_MS, safeDuration)
                    .commit()
                if (committed) {
                    unlockCooldownMsStateFlow.value = safeDuration
                    unlockCooldownLoadedFromDisk = true
                    Log.i(SHIELD_TAG, "Cooldown duration preference updated: durationMs=$safeDuration")
                } else {
                    Log.e(SHIELD_TAG, "Failed to persist unlockCooldownMs=$safeDuration to DE storage")
                }
            }
        }
    }

    fun getPendingCooldownsJsonDirectBoot(context: Context): String {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getString(DE_KEY_PENDING_COOLDOWNS_JSON, "{}") ?: "{}"
        }
    }

    fun setPendingCooldownsJsonDirectBoot(context: Context, json: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_PENDING_COOLDOWNS_JSON, json)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist pending cooldowns JSON to DE storage")
            }
            return committed
        }
    }

    fun getArmedLockDurationsJsonDirectBoot(context: Context): String {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getString(DE_KEY_ARMED_LOCK_DURATIONS_JSON, "{}") ?: "{}"
        }
    }

    fun setArmedLockDurationsJsonDirectBoot(context: Context, json: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_ARMED_LOCK_DURATIONS_JSON, json)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist armed lock durations JSON to DE storage")
            }
            return committed
        }
    }

    fun isUserControlLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_USER_CONTROL_LOCK_ENABLED, false)
        }
    }

    fun setUserControlLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_USER_CONTROL_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist userControlLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun isHideBootShieldExitButtonDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val hidden = dePrefs.getBoolean(DE_KEY_HIDE_BOOT_SHIELD_EXIT, false)
            hideBootShieldExitStateFlow.value = hidden
            hideBootShieldExitLoadedFromDisk = true
            return hidden
        }
    }

    fun hideBootShieldExitButtonFlow(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext
        return hideBootShieldExitStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!hideBootShieldExitLoadedFromDisk) {
                    isHideBootShieldExitButtonDirectBoot(appContext)
                }
            }
        }
    }

    fun setHideBootShieldExitButtonDirectBoot(context: Context, hide: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_HIDE_BOOT_SHIELD_EXIT, hide)
                .commit()
            if (committed) {
                hideBootShieldExitStateFlow.value = hide
                hideBootShieldExitLoadedFromDisk = true
                Log.i(SHIELD_TAG, "BootShield exit hide preference updated: hide=$hide")
            } else {
                Log.e(SHIELD_TAG, "Failed to persist hideBootShieldExitButton=$hide to DE storage")
            }
            return committed
        }
    }

    fun isAdbLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_ADB_LOCK_ENABLED, false)
        }
    }

    fun setAdbLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_ADB_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist adbLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun isSafeBootLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_SAFE_BOOT_LOCK_ENABLED, false)
        }
    }

    fun setSafeBootLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_SAFE_BOOT_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist safeBootLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun getPreferredLockDurationsJsonDirectBoot(context: Context): String {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getString(DE_KEY_PREFERRED_LOCK_DURATIONS_JSON, "{}") ?: "{}"
        }
    }

    fun setPreferredLockDurationsJsonDirectBoot(context: Context, json: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_PREFERRED_LOCK_DURATIONS_JSON, json)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist preferred lock durations JSON to DE storage")
            }
            return committed
        }
    }

    fun isInstallLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_INSTALL_LOCK_ENABLED, false)
        }
    }

    fun setInstallLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_INSTALL_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist installLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun isUninstallLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_UNINSTALL_LOCK_ENABLED, false)
        }
    }

    fun setUninstallLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_UNINSTALL_LOCK_ENABLED, enabled)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist uninstallLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    private fun readBooleanDirectBoot(context: Context, key: String, defaultValue: Boolean = false): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(key, defaultValue)
        }
    }

    private fun writeBooleanDirectBoot(context: Context, key: String, value: Boolean, label: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(key, value)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist $label=$value to DE storage")
            }
            return committed
        }
    }

    private fun readStringSetDirectBoot(context: Context, key: String): Set<String> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getStringSet(key, null)?.toSet() ?: emptySet()
        }
    }

    private fun writeStringSetDirectBoot(
        context: Context,
        key: String,
        values: Set<String>,
        label: String
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(key, HashSet(values))
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist $label (size=${values.size}) to DE storage")
            }
            return committed
        }
    }

    fun isLauncherLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_LAUNCHER_LOCK_ENABLED)

    fun setLauncherLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_LAUNCHER_LOCK_ENABLED, enabled, "launcherLockEnabled")

    fun isDefaultAppsLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_DEFAULT_APPS_LOCK_ENABLED)

    fun setDefaultAppsLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_DEFAULT_APPS_LOCK_ENABLED, enabled, "defaultAppsLockEnabled")

    fun isRecentsLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_RECENTS_LOCK_ENABLED)

    fun setRecentsLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_RECENTS_LOCK_ENABLED, enabled, "recentsLockEnabled")

    fun isBrowserLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_BROWSER_LOCK_ENABLED)

    fun setBrowserLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_BROWSER_LOCK_ENABLED, enabled, "browserLockEnabled")

    fun getBrowserLockSuspendedPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES)

    fun setBrowserLockSuspendedPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES,
            packages,
            "browserLockSuspendedPackages"
        )

    fun addBrowserLockSuspendedPackagesDirectBoot(
        context: Context,
        packages: Collection<String>
    ): Boolean {
        if (packages.isEmpty()) return true
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES)
                .toMutableSet()
            updated.addAll(packages)
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES,
                updated.toSet(),
                "browserLockSuspendedPackages"
            )
        }
    }

    fun clearBrowserLockSuspendedPackagesDirectBoot(context: Context): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_BROWSER_LOCK_SUSPENDED_PACKAGES,
            emptySet(),
            "browserLockSuspendedPackages"
        )

    fun getUserSuspendedPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_USER_SUSPENDED_PACKAGES)

    fun addUserSuspendedPackageDirectBoot(context: Context, packageName: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_USER_SUSPENDED_PACKAGES)
                .toMutableSet()
            updated.add(packageName)
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_USER_SUSPENDED_PACKAGES,
                updated.toSet(),
                "userSuspendedPackages"
            )
        }
    }

    fun removeUserSuspendedPackageDirectBoot(context: Context, packageName: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_USER_SUSPENDED_PACKAGES)
                .toMutableSet()
            if (!updated.remove(packageName)) return true
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_USER_SUSPENDED_PACKAGES,
                updated.toSet(),
                "userSuspendedPackages"
            )
        }
    }

    fun isChromePolicyLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_CHROME_POLICY_LOCK_ENABLED)

    fun setChromePolicyLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_CHROME_POLICY_LOCK_ENABLED, enabled, "chromePolicyLockEnabled")

    fun getChromePolicyConfigJsonDirectBoot(context: Context): String {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getString(DE_KEY_CHROME_POLICY_CONFIG_JSON, "{}") ?: "{}"
        }
    }

    fun setChromePolicyConfigJsonDirectBoot(context: Context, json: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_CHROME_POLICY_CONFIG_JSON, json)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist chromePolicyConfigJson to DE storage")
            }
            return committed
        }
    }

    fun isDnsLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_DNS_LOCK_ENABLED)

    fun setDnsLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_DNS_LOCK_ENABLED, enabled, "dnsLockEnabled")

    fun getDnsProviderHostnameDirectBoot(context: Context): String {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getString(DE_KEY_DNS_PROVIDER_HOSTNAME, DEFAULT_DNS_PROVIDER_HOSTNAME)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_DNS_PROVIDER_HOSTNAME
        }
    }

    fun setDnsProviderHostnameDirectBoot(context: Context, hostname: String): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_DNS_PROVIDER_HOSTNAME, hostname)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist dnsProviderHostname=$hostname to DE storage")
            }
            return committed
        }
    }

    fun addUserSuspendedPackagesDirectBoot(
        context: Context,
        packages: Collection<String>
    ): Boolean {
        if (packages.isEmpty()) return true
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_USER_SUSPENDED_PACKAGES)
                .toMutableSet()
            updated.addAll(packages)
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_USER_SUSPENDED_PACKAGES,
                updated.toSet(),
                "userSuspendedPackages"
            )
        }
    }

    fun getDefaultAppLockDurationMsDirectBoot(context: Context): Long {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getLong(DE_KEY_DEFAULT_APP_LOCK_DURATION_MS, DEFAULT_UNLOCK_COOLDOWN_MS)
                .coerceAtLeast(1_000L)
        }
    }

    fun setDefaultAppLockDurationMsDirectBoot(context: Context, durationMs: Long): Boolean {
        val safeDurationMs = durationMs.coerceAtLeast(1_000L)
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putLong(DE_KEY_DEFAULT_APP_LOCK_DURATION_MS, safeDurationMs)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist defaultAppLockDurationMs=$safeDurationMs to DE storage")
            }
            return committed
        }
    }

    fun isCompanionShieldLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_COMPANION_SHIELD_LOCK_ENABLED)

    fun setCompanionShieldLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_COMPANION_SHIELD_LOCK_ENABLED,
            enabled,
            "companionShieldLockEnabled"
        )

    fun getProtectedCompanionPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_PROTECTED_COMPANION_PACKAGES)

    fun setProtectedCompanionPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_PROTECTED_COMPANION_PACKAGES,
            packages,
            "protectedCompanionPackages"
        )

    fun isUnknownSourcesLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_UNKNOWN_SOURCES_LOCK_ENABLED)

    fun setUnknownSourcesLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_UNKNOWN_SOURCES_LOCK_ENABLED,
            enabled,
            "unknownSourcesLockEnabled"
        )

    fun isAppsControlLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_APPS_CONTROL_LOCK_ENABLED)

    fun setAppsControlLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_APPS_CONTROL_LOCK_ENABLED,
            enabled,
            "appsControlLockEnabled"
        )

    fun isChromeAccountGuardLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_CHROME_ACCOUNT_GUARD_LOCK_ENABLED)

    fun setChromeAccountGuardLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_CHROME_ACCOUNT_GUARD_LOCK_ENABLED,
            enabled,
            "chromeAccountGuardLockEnabled"
        )

    data class StoredRecoveryState(
        val enabled: Boolean = false,
        val saltHex: String = "",
        val hashHex: String = "",
        val algo: String = "",
        val failedAttempts: Int = 0,
        val lockoutBootCount: Int = BOOT_COUNT_UNSET,
        val lockoutTargetElapsedMs: Long = 0L,
        val lockoutTargetWallMs: Long = 0L
    )

    fun getRecoveryStateDirectBoot(context: Context): StoredRecoveryState {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return StoredRecoveryState(
                enabled = dePrefs.getBoolean(DE_KEY_RECOVERY_ENABLED, false),
                saltHex = dePrefs.getString(DE_KEY_RECOVERY_SALT_HEX, "") ?: "",
                hashHex = dePrefs.getString(DE_KEY_RECOVERY_HASH_HEX, "") ?: "",
                algo = dePrefs.getString(DE_KEY_RECOVERY_ALGO, "") ?: "",
                failedAttempts = dePrefs.getInt(DE_KEY_RECOVERY_FAILED_ATTEMPTS, 0).coerceAtLeast(0),
                lockoutBootCount = dePrefs.getInt(DE_KEY_RECOVERY_LOCKOUT_BOOT_COUNT, BOOT_COUNT_UNSET),
                lockoutTargetElapsedMs = dePrefs.getLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_ELAPSED_MS, 0L),
                lockoutTargetWallMs = dePrefs.getLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_WALL_MS, 0L)
            )
        }
    }

    fun saveActivatedRecoveryVerifierDirectBoot(
        context: Context,
        saltHex: String,
        hashHex: String,
        algo: String
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_RECOVERY_ENABLED, true)
                .putString(DE_KEY_RECOVERY_SALT_HEX, saltHex)
                .putString(DE_KEY_RECOVERY_HASH_HEX, hashHex)
                .putString(DE_KEY_RECOVERY_ALGO, algo)
                .putInt(DE_KEY_RECOVERY_FAILED_ATTEMPTS, 0)
                .putInt(DE_KEY_RECOVERY_LOCKOUT_BOOT_COUNT, BOOT_COUNT_UNSET)
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_ELAPSED_MS, 0L)
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_WALL_MS, 0L)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist emergency recovery verifier to DE storage")
            }
            return committed
        }
    }

    fun clearRecoveryVerifierDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_RECOVERY_ENABLED, false)
                .remove(DE_KEY_RECOVERY_SALT_HEX)
                .remove(DE_KEY_RECOVERY_HASH_HEX)
                .remove(DE_KEY_RECOVERY_ALGO)
                .putInt(DE_KEY_RECOVERY_FAILED_ATTEMPTS, 0)
                .putInt(DE_KEY_RECOVERY_LOCKOUT_BOOT_COUNT, BOOT_COUNT_UNSET)
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_ELAPSED_MS, 0L)
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_WALL_MS, 0L)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to clear emergency recovery verifier in DE storage")
            }
            return committed
        }
    }

    fun updateRecoveryAttemptStateDirectBoot(
        context: Context,
        failedAttempts: Int,
        lockoutBootCount: Int,
        targetElapsedMs: Long,
        targetWallMs: Long
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putInt(DE_KEY_RECOVERY_FAILED_ATTEMPTS, failedAttempts.coerceAtLeast(0))
                .putInt(DE_KEY_RECOVERY_LOCKOUT_BOOT_COUNT, lockoutBootCount)
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_ELAPSED_MS, targetElapsedMs.coerceAtLeast(0L))
                .putLong(DE_KEY_RECOVERY_LOCKOUT_TARGET_WALL_MS, targetWallMs.coerceAtLeast(0L))
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist emergency recovery attempt/lockout state to DE storage")
            }
            return committed
        }
    }

    fun isWatchdogLockEnabledDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val enabled = dePrefs.getBoolean(DE_KEY_WATCHDOG_LOCK_ENABLED, false)
            watchdogLockEnabledStateFlow.value = enabled
            watchdogLockLoadedFromDisk = true
            return enabled
        }
    }

    fun watchdogLockEnabledFlow(context: Context): Flow<Boolean> {
        val appContext = context.applicationContext
        return watchdogLockEnabledStateFlow.onStart {
            withContext(Dispatchers.IO) {
                if (!watchdogLockLoadedFromDisk) {
                    isWatchdogLockEnabledDirectBoot(appContext)
                }
            }
        }
    }

    fun setWatchdogLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_WATCHDOG_LOCK_ENABLED, enabled)
                .commit()
            if (committed) {
                watchdogLockEnabledStateFlow.value = enabled
                watchdogLockLoadedFromDisk = true
                Log.i(SHIELD_TAG, "Watchdog lock preference updated: enabled=$enabled")
            } else {
                Log.e(SHIELD_TAG, "Failed to persist watchdogLockEnabled=$enabled to DE storage")
            }
            return committed
        }
    }

    fun isOverlayGuardLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_OVERLAY_GUARD_LOCK_ENABLED, defaultValue = false)

    fun setOverlayGuardLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_OVERLAY_GUARD_LOCK_ENABLED,
            enabled,
            "overlayGuardLockEnabled"
        )

    fun isOverlayGuardBlockEntireScreenDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN, defaultValue = true)

    fun setOverlayGuardBlockEntireScreenDirectBoot(
        context: Context,
        blockEntireScreen: Boolean
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            if (!blockEntireScreen) {
                val overlayLocked = dePrefs.getBoolean(DE_KEY_OVERLAY_GUARD_LOCK_ENABLED, false) ||
                    hasPendingCooldownKeyLocked(dePrefs, CooldownManager.LOCK_KEY_OVERLAY_GUARD)
                if (overlayLocked) {
                    Log.w(
                        SHIELD_TAG,
                        "Overlay guard lock active; refused weakening scope from Block Entire Screen to Protected Apps Only"
                    )
                    return false
                }
            }
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN, blockEntireScreen)
                .commit()
            if (committed) {
                Log.i(
                    SHIELD_TAG,
                    "Overlay guard scope updated: blockEntireScreen=$blockEntireScreen"
                )
            } else {
                Log.e(
                    SHIELD_TAG,
                    "Failed to persist overlayGuardBlockEntireScreen=$blockEntireScreen to DE storage"
                )
            }
            return committed
        }
    }

    fun isWatchdogLockLockedOrCoolingDownDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_WATCHDOG_LOCK_ENABLED, false) ||
                hasPendingCooldownKeyLocked(dePrefs, CooldownManager.LOCK_KEY_WATCHDOG)
        }
    }

    fun isWebViewShieldLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_WEBVIEW_SHIELD_LOCK_ENABLED, defaultValue = false)

    fun setWebViewShieldLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_WEBVIEW_SHIELD_LOCK_ENABLED,
            enabled,
            "webViewShieldLockEnabled"
        )

    fun isWebViewShieldLockedOrCoolingDownDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getBoolean(DE_KEY_WEBVIEW_SHIELD_LOCK_ENABLED, false) ||
                hasPendingCooldownKeyLocked(dePrefs, CooldownManager.LOCK_KEY_WEBVIEW_SHIELD)
        }
    }

    fun getWebViewShieldSyncedPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES)

    fun setWebViewShieldSyncedPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES,
            packages,
            "webViewShieldSyncedPackages"
        )

    fun addWebViewShieldSyncedPackagesDirectBoot(
        context: Context,
        packages: Collection<String>
    ): Boolean {
        if (packages.isEmpty()) return true
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES)
                .toMutableSet()
            updated.addAll(packages)
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES,
                updated.toSet(),
                "webViewShieldSyncedPackages"
            )
        }
    }

    fun clearWebViewShieldSyncedPackagesDirectBoot(context: Context): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_WEBVIEW_SHIELD_SYNCED_PACKAGES,
            emptySet(),
            "webViewShieldSyncedPackages"
        )

    fun isAssistKeyguardLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_ASSIST_KEYGUARD_LOCK_ENABLED, defaultValue = false)

    fun setAssistKeyguardLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_ASSIST_KEYGUARD_LOCK_ENABLED,
            enabled,
            "assistKeyguardLockEnabled"
        )

    fun isOemEscapeLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_OEM_ESCAPE_LOCK_ENABLED, defaultValue = false)

    fun setOemEscapeLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_OEM_ESCAPE_LOCK_ENABLED,
            enabled,
            "oemEscapeLockEnabled"
        )

    fun getOemEscapeSelectedPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_OEM_ESCAPE_SELECTED_PACKAGES)

    fun setOemEscapeSelectedPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_OEM_ESCAPE_SELECTED_PACKAGES,
            packages,
            "oemEscapeSelectedPackages"
        )

    fun getOemEscapeHiddenPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES)

    fun setOemEscapeHiddenPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES,
            packages,
            "oemEscapeHiddenPackages"
        )

    fun addOemEscapeHiddenPackagesDirectBoot(
        context: Context,
        packages: Collection<String>
    ): Boolean {
        if (packages.isEmpty()) return true
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val updated = readStringSetDirectBoot(appContext, DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES)
                .toMutableSet()
            updated.addAll(packages)
            return writeStringSetDirectBoot(
                appContext,
                DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES,
                updated.toSet(),
                "oemEscapeHiddenPackages"
            )
        }
    }

    fun clearOemEscapeHiddenPackagesDirectBoot(context: Context): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_OEM_ESCAPE_HIDDEN_PACKAGES,
            emptySet(),
            "oemEscapeHiddenPackages"
        )

    fun getScheduleRulesDirectBoot(context: Context): List<ScheduleRule> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = dePrefs.getString(DE_KEY_SCHEDULE_RULES_SERIALIZED, "") ?: ""
            return ScheduleCodec.decode(raw)
        }
    }

    fun setScheduleRulesDirectBoot(context: Context, rules: List<ScheduleRule>): Boolean {
        val appContext = context.applicationContext
        val encoded = ScheduleCodec.encode(rules)
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_SCHEDULE_RULES_SERIALIZED, encoded)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist scheduleRules to DE storage")
            }
            return committed
        }
    }

    fun getScheduleTargetPackagesDirectBoot(context: Context): Set<String> =
        readStringSetDirectBoot(context, DE_KEY_SCHEDULE_TARGET_PACKAGES)

    fun setScheduleTargetPackagesDirectBoot(context: Context, packages: Set<String>): Boolean =
        writeStringSetDirectBoot(
            context,
            DE_KEY_SCHEDULE_TARGET_PACKAGES,
            packages,
            "scheduleTargetPackages"
        )

    fun isScheduleAppliedActiveDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_SCHEDULE_APPLIED_ACTIVE, defaultValue = false)

    fun setScheduleAppliedActiveDirectBoot(context: Context, active: Boolean): Boolean =
        writeBooleanDirectBoot(
            context,
            DE_KEY_SCHEDULE_APPLIED_ACTIVE,
            active,
            "scheduleAppliedActive"
        )

    fun parseResetTimerStateJson(raw: String?): ResetTimerState? {
        if (raw.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(raw)
            val presetName = obj.optString("preset", "")
            val preset = ResetTimerPreset.entries.firstOrNull { it.name == presetName }
                ?: return null
            val durationMs = obj.optLong("durationMs", preset.durationMs)
            if (durationMs <= 0L) return null
            ResetTimerState(
                preset = preset,
                durationMs = durationMs,
                startedElapsedMs = obj.optLong("startedElapsedMs", 0L),
                startedWallMs = obj.optLong("startedWallMs", 0L),
                startedBootCount = obj.optInt("startedBootCount", BOOT_COUNT_UNSET),
                active = obj.optBoolean("active", false)
            )
        } catch (e: Exception) {
            Log.w(SHIELD_TAG, "Failed to parse resetTimerState from DE storage", e)
            null
        }
    }

    fun getResetTimerStateDirectBoot(context: Context): ResetTimerState? {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return parseResetTimerStateJson(dePrefs.getString(DE_KEY_RESET_TIMER_STATE_JSON, null))
        }
    }

    fun getCoreTimerRemainingMsDirectBoot(context: Context): Long {
        val appContext = context.applicationContext
        val state = getResetTimerStateDirectBoot(appContext) ?: return 0L
        return ResetTimerMath.remainingMs(
            state = state,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            nowWallMs = System.currentTimeMillis(),
            currentBootCount = getCurrentBootCount(appContext)
        )
    }

    fun isCoreTimerArmedDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        val state = getResetTimerStateDirectBoot(appContext)
        return ResetTimerMath.isCoreTimerArmed(
            state = state,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            nowWallMs = System.currentTimeMillis(),
            currentBootCount = getCurrentBootCount(appContext)
        )
    }

    fun isGrayscaleEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_GRAYSCALE_ENABLED, defaultValue = false)

    fun setGrayscaleEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_GRAYSCALE_ENABLED, enabled, "grayscaleEnabled")

    fun isZenShieldEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_ZEN_SHIELD_ENABLED, defaultValue = false)

    fun setZenShieldEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_ZEN_SHIELD_ENABLED, enabled, "zenShieldEnabled")

    fun clearLegacyHistoryLockTimerDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val hasStale = dePrefs.contains(DE_KEY_HISTORY_LOCK_BOOT_COUNT) ||
                dePrefs.contains(DE_KEY_HISTORY_LOCK_TARGET_ELAPSED_MS) ||
                dePrefs.contains(DE_KEY_HISTORY_LOCK_TARGET_WALL_MS) ||
                dePrefs.contains(DE_KEY_HISTORY_LOCK_STARTED_WALL_MS) ||
                dePrefs.contains(DE_KEY_HISTORY_LOCK_DURATION_MS)
            if (!hasStale) return true
            return dePrefs.edit()
                .remove(DE_KEY_HISTORY_LOCK_BOOT_COUNT)
                .remove(DE_KEY_HISTORY_LOCK_TARGET_ELAPSED_MS)
                .remove(DE_KEY_HISTORY_LOCK_TARGET_WALL_MS)
                .remove(DE_KEY_HISTORY_LOCK_STARTED_WALL_MS)
                .remove(DE_KEY_HISTORY_LOCK_DURATION_MS)
                .commit()
        }
    }

    fun saveResetTimerStateDirectBoot(context: Context, state: ResetTimerState): Boolean {
        val appContext = context.applicationContext
        val json = JSONObject().apply {
            put("preset", state.preset.name)
            put("durationMs", state.durationMs)
            put("startedElapsedMs", state.startedElapsedMs)
            put("startedWallMs", state.startedWallMs)
            put("startedBootCount", state.startedBootCount)
            put("active", state.active)
        }.toString()
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_RESET_TIMER_STATE_JSON, json)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist resetTimerState to DE storage")
            }
            return committed
        }
    }

    fun clearResetTimerStateDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .remove(DE_KEY_RESET_TIMER_STATE_JSON)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to clear resetTimerState from DE storage")
            }
            return committed
        }
    }

    fun isAdultGameHubsEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_ADULT_GAME_HUBS_ENABLED, defaultValue = false)

    fun setAdultGameHubsEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_ADULT_GAME_HUBS_ENABLED, enabled, "adultGameHubsEnabled")

    fun isProxyTranslateBypassEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_PROXY_TRANSLATE_BYPASS_ENABLED, defaultValue = false)

    fun setProxyTranslateBypassEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_PROXY_TRANSLATE_BYPASS_ENABLED, enabled, "proxyTranslateBypassEnabled")

    fun isAiAdultHubsEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_AI_ADULT_HUBS_ENABLED, defaultValue = false)

    fun setAiAdultHubsEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_AI_ADULT_HUBS_ENABLED, enabled, "aiAdultHubsEnabled")

    fun getCustomUrlBlocklistDirectBoot(context: Context): List<String> {
        val appContext = context.applicationContext
        val raw = synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            dePrefs.getString(DE_KEY_CUSTOM_URL_BLOCKLIST_JSON, null)
        } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val entry = arr.optString(i, "").trim()
                if (entry.isNotEmpty()) out.add(entry)
            }
            out
        }.getOrDefault(emptyList())
    }

    fun setCustomUrlBlocklistDirectBoot(context: Context, entries: List<String>): Boolean {
        val appContext = context.applicationContext
        val arr = JSONArray()
        for (entry in entries) {
            val trimmed = entry.trim()
            if (trimmed.isNotEmpty()) arr.put(trimmed)
        }
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putString(DE_KEY_CUSTOM_URL_BLOCKLIST_JSON, arr.toString())
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist customUrlBlocklist to DE storage")
            }
            return committed
        }
    }

    fun clearCustomUrlBlocklistDirectBoot(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putBoolean(DE_KEY_ADULT_GAME_HUBS_ENABLED, false)
                .putBoolean(DE_KEY_PROXY_TRANSLATE_BYPASS_ENABLED, false)
                .putBoolean(DE_KEY_AI_ADULT_HUBS_ENABLED, false)
                .remove(DE_KEY_CUSTOM_URL_BLOCKLIST_JSON)
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to clear customUrlBlocklist from DE storage")
            }
            return committed
        }
    }

    fun isSelfUninstallLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_SELF_UNINSTALL_LOCK_ENABLED, defaultValue = false)

    fun setSelfUninstallLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_SELF_UNINSTALL_LOCK_ENABLED, enabled, "selfUninstallLockEnabled")

    fun isSelfUpdateLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_SELF_UPDATE_LOCK_ENABLED, defaultValue = false)

    fun setSelfUpdateLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_SELF_UPDATE_LOCK_ENABLED, enabled, "selfUpdateLockEnabled")

    fun isAppStoresLockEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_APP_STORES_LOCK_ENABLED, defaultValue = false)

    fun setAppStoresLockEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_APP_STORES_LOCK_ENABLED, enabled, "appStoresLockEnabled")

    fun getAppStoresLockSuspendedPackagesDirectBoot(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getStringSet(DE_KEY_APP_STORES_LOCK_SUSPENDED_PACKAGES, null)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                .orEmpty()
        }
    }

    fun setAppStoresLockSuspendedPackagesDirectBoot(context: Context, packages: Set<String>): Boolean {
        val appContext = context.applicationContext
        val sanitized = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(DE_KEY_APP_STORES_LOCK_SUSPENDED_PACKAGES, HashSet(sanitized))
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist appStoresLockSuspendedPackages to DE storage")
            }
            return committed
        }
    }

    fun getAppStoresLockHiddenPackagesDirectBoot(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getStringSet(DE_KEY_APP_STORES_LOCK_HIDDEN_PACKAGES, null)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                .orEmpty()
        }
    }

    fun setAppStoresLockHiddenPackagesDirectBoot(context: Context, packages: Set<String>): Boolean {
        val appContext = context.applicationContext
        val sanitized = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            val committed = dePrefs.edit()
                .putStringSet(DE_KEY_APP_STORES_LOCK_HIDDEN_PACKAGES, HashSet(sanitized))
                .commit()
            if (!committed) {
                Log.e(SHIELD_TAG, "Failed to persist appStoresLockHiddenPackages to DE storage")
            }
            return committed
        }
    }

    fun isDarkRoomGuardEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_DARK_ROOM_GUARD_ENABLED, defaultValue = false)

    fun setDarkRoomGuardEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_DARK_ROOM_GUARD_ENABLED, enabled, "darkRoomGuardEnabled")

    fun isBingeVelocityEnabledDirectBoot(context: Context): Boolean =
        readBooleanDirectBoot(context, DE_KEY_BINGE_VELOCITY_ENABLED, defaultValue = false)

    fun setBingeVelocityEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_BINGE_VELOCITY_ENABLED, enabled, "bingeVelocityEnabled")

    fun isShieldCardLockArmedDirectBoot(context: Context, lockKey: String): Boolean {
        val prefKey = shieldCardLockPrefKey(lockKey) ?: return false
        return readBooleanDirectBoot(context, prefKey, defaultValue = false)
    }

    fun setShieldCardLockArmedDirectBoot(context: Context, lockKey: String, armed: Boolean): Boolean {
        val prefKey = shieldCardLockPrefKey(lockKey) ?: return false
        return writeBooleanDirectBoot(context, prefKey, armed, "shieldCardLock:$lockKey")
    }

    private fun shieldCardLockPrefKey(lockKey: String): String? = when (lockKey) {
        CooldownManager.LOCK_KEY_HISTORY_ACCOUNTABILITY -> DE_KEY_HISTORY_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_URL_BLOCKLIST -> DE_KEY_URL_BLOCKLIST_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_ZEN_GRAYSCALE -> DE_KEY_ZEN_GRAYSCALE_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD -> DE_KEY_PRIVATE_DNS_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_DARK_ROOM_GUARD -> DE_KEY_DARK_ROOM_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_BINGE_VELOCITY -> DE_KEY_BINGE_VELOCITY_CARD_LOCK_ARMED
        CooldownManager.LOCK_KEY_CONTENT_SHIELD -> DE_KEY_CONTENT_SHIELD_LOCK_ARMED
        CooldownManager.LOCK_KEY_PLAY_STORE -> DE_KEY_PLAY_STORE_LOCK_ARMED
        CooldownManager.LOCK_KEY_CHROME_POLICIES -> DE_KEY_CHROME_POLICIES_LOCK_ARMED
        CooldownManager.LOCK_KEY_WEBSITE_BLOCKS -> DE_KEY_WEBSITE_BLOCKS_LOCK_ARMED
        CooldownManager.LOCK_KEY_EXPLICIT_SEARCH -> DE_KEY_EXPLICIT_SEARCH_LOCK_ARMED
        CooldownManager.LOCK_KEY_DETOX_SCHEDULES -> DE_KEY_DETOX_SCHEDULES_LOCK_ARMED
        else -> null
    }

    fun isWebsiteBlocksPermanentEnabledDirectBoot(context: Context): Boolean {
        val dePrefs = getDeviceProtectedContext(context.applicationContext)
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
        return if (dePrefs.contains(DE_KEY_WEBSITE_BLOCKS_PERMANENT_ENABLED)) {
            dePrefs.getBoolean(DE_KEY_WEBSITE_BLOCKS_PERMANENT_ENABLED, false)
        } else {
            isAdultGameHubsEnabledDirectBoot(context) ||
                isProxyTranslateBypassEnabledDirectBoot(context) ||
                isAiAdultHubsEnabledDirectBoot(context) ||
                getCustomUrlBlocklistDirectBoot(context).isNotEmpty()
        }
    }

    fun setWebsiteBlocksPermanentEnabledDirectBoot(context: Context, enabled: Boolean): Boolean =
        writeBooleanDirectBoot(context, DE_KEY_WEBSITE_BLOCKS_PERMANENT_ENABLED, enabled, "websiteBlocksPermanent")

    fun setUsageAccessExemptUntilElapsedMsDirectBoot(context: Context, untilElapsedMs: Long): Boolean {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.edit()
                .putLong(DE_KEY_USAGE_ACCESS_EXEMPT_UNTIL_ELAPSED_MS, untilElapsedMs.coerceAtLeast(0L))
                .commit()
        }
    }

    fun getUsageAccessExemptUntilElapsedMsDirectBoot(context: Context): Long {
        val appContext = context.applicationContext
        synchronized(prefsLock) {
            val dePrefs = getDeviceProtectedContext(appContext)
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            return dePrefs.getLong(DE_KEY_USAGE_ACCESS_EXEMPT_UNTIL_ELAPSED_MS, 0L)
        }
    }
}
