package com.focuslock.app

import android.content.Context
import android.os.UserManager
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
    private const val DE_PREFS_NAME = "focuslock_watchdog_de"
    private const val DE_KEY_GUARDED_SERVICES = "guarded_services"
    private const val DE_KEY_MIGRATED_V1 = "migrated_from_datastore_v1"

    private val LEGACY_GUARDED_SERVICES_KEY = stringSetPreferencesKey("guarded_services")

    private val prefsLock = Any()
    private val migrationMutex = Mutex()
    private val guardedStateFlow = MutableStateFlow<Set<String>>(emptySet())

    @Volatile
    private var loadedFromDisk = false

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
}
