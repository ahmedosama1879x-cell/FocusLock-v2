package com.focuslock.app

import android.content.Context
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
    private const val DE_KEY_DNS_LOCK_ENABLED = "dns_lock_enabled"
    private const val DE_KEY_DNS_PROVIDER_HOSTNAME = "dns_provider_hostname"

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

    suspend fun toggleService(context: Context, componentString: String) {
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            migrateLegacyIfNeeded(appContext)
            synchronized(prefsLock) {
                val updated = readDeSetLocked(appContext).toMutableSet()
                if (updated.contains(componentString)) {
                    updated.remove(componentString)
                } else {
                    updated.add(componentString)
                }
                val immutable = updated.toSet()
                val dePrefs = getDeviceProtectedContext(appContext)
                    .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
                val committed = dePrefs.edit()
                    .putStringSet(DE_KEY_GUARDED_SERVICES, HashSet(immutable))
                    .commit()
                if (committed) {
                    guardedStateFlow.value = immutable
                    loadedFromDisk = true
                } else {
                    Log.e(TAG, "Failed to persist toggled guarded service to DE storage")
                }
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
}
