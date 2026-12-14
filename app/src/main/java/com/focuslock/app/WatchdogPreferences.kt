package com.focuslock.app

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore by preferencesDataStore(name = "focuslock_prefs")

object WatchdogPreferences {
    private val GUARDED_SERVICES_KEY = stringSetPreferencesKey("guarded_services")

    fun guardedServicesFlow(context: Context): Flow<Set<String>> {
        return context.applicationContext.dataStore.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }
            .map { prefs ->
                prefs[GUARDED_SERVICES_KEY] ?: emptySet()
            }
    }

    suspend fun getGuardedServicesOnce(context: Context): Set<String> {
        return guardedServicesFlow(context).first()
    }

    suspend fun toggleService(context: Context, componentString: String) {
        context.applicationContext.dataStore.edit { prefs ->
            val updated = (prefs[GUARDED_SERVICES_KEY] ?: emptySet()).toMutableSet()
            if (updated.contains(componentString)) {
                updated.remove(componentString)
            } else {
                updated.add(componentString)
            }
            prefs[GUARDED_SERVICES_KEY] = updated
        }
    }
}
