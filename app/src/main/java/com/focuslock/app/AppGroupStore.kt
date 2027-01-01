package com.focuslock.app

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import com.focuslock.app.domain.AppGroup
import com.focuslock.app.domain.AppGroupMath
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Crash-safe Device-Encrypted (`AtomicFile`) store for reusable named [AppGroup] lists.
 *
 * Uses `createDeviceProtectedStorageContext()` so saved groups remain readable across
 * Direct Boot and process restarts without relying on SharedPreferences XML fragmentation.
 */
object AppGroupStore {

    private const val TAG = "FocusLockAppGroups"
    private const val GROUPS_FILE_NAME = "m19b1_app_groups.dat"

    private val ioLock = Any()

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    fun notifyStateChanged() {
        _stateVersion.value = _stateVersion.value + 1L
    }

    private fun groupsAtomicFile(context: Context): AtomicFile {
        val deFilesDir = context.applicationContext.createDeviceProtectedStorageContext().filesDir
        return AtomicFile(File(deFilesDir, GROUPS_FILE_NAME))
    }

    fun loadGroups(context: Context): List<AppGroup> = synchronized(ioLock) {
        readGroupsLocked(context)
    }

    fun upsertGroup(context: Context, group: AppGroup): List<AppGroup> = synchronized(ioLock) {
        val selfPkg = context.applicationContext.packageName
        val normalized = AppGroupMath.normalizeGroup(group, selfPkg) ?: return readGroupsLocked(context)
        val current = readGroupsLocked(context)
        val updated = ArrayList<AppGroup>(current.size + 1)
        var replaced = false
        for (existing in current) {
            if (existing.id == normalized.id) {
                updated.add(normalized)
                replaced = true
            } else {
                updated.add(existing)
            }
        }
        if (!replaced && updated.size < AppGroupMath.MAX_GROUPS) {
            updated.add(normalized)
        }
        val encoded = AppGroupMath.encode(updated, selfPkg)
        writeTextLocked(groupsAtomicFile(context), encoded)
        val persisted = AppGroupMath.decode(encoded, selfPkg)
        notifyStateChanged()
        persisted
    }

    fun deleteGroup(context: Context, groupId: String): List<AppGroup> = synchronized(ioLock) {
        val selfPkg = context.applicationContext.packageName
        val current = readGroupsLocked(context)
        val updated = current.filterNot { it.id == groupId }
        if (updated.size == current.size) return current
        writeTextLocked(groupsAtomicFile(context), AppGroupMath.encode(updated, selfPkg))
        notifyStateChanged()
        updated
    }

    private fun readGroupsLocked(context: Context): List<AppGroup> {
        val file = groupsAtomicFile(context)
        if (!file.baseFile.exists()) return emptyList()
        val selfPkg = context.applicationContext.packageName
        return runCatching {
            AppGroupMath.decode(String(file.readFully(), Charsets.UTF_8), selfPkg)
        }.onFailure {
            Log.w(TAG, "Failed reading app groups AtomicFile; returning empty list", it)
        }.getOrDefault(emptyList())
    }

    private fun writeTextLocked(file: AtomicFile, payload: String) {
        val out = file.startWrite()
        try {
            out.write(payload.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (t: Throwable) {
            file.failWrite(out)
            Log.e(TAG, "AtomicFile write failed for ${file.baseFile.name}", t)
            throw t
        }
    }
}
