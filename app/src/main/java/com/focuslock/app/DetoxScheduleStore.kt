package com.focuslock.app

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import com.focuslock.app.domain.DetoxScheduleMath
import com.focuslock.app.domain.DetoxScheduleRule
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Direct-Boot-safe runtime bookkeeping for scheduled Digital Detox windows,
 * stored alongside schedule rules in Device-Encrypted storage.
 */
data class DetoxScheduleRuntimeState(
    val scheduledActive: Boolean = false,
    val scheduledWindowEndMs: Long = 0L,
    val suppressedUntilMs: Long = 0L
)

/**
 * Crash-safe Device-Encrypted (`AtomicFile`) store for recurring weekly Digital Detox schedules.
 *
 * Uses `createDeviceProtectedStorageContext()` so scheduled Detox rules and emergency suppression
 * state are readable immediately at Direct Boot before credential unlock.
 */
object DetoxScheduleStore {

    private const val TAG = "FocusLockDetoxSched"
    private const val RULES_FILE_NAME = "m19b_detox_schedules.dat"
    private const val RUNTIME_FILE_NAME = "m19b_detox_schedule_runtime.dat"
    private const val RUNTIME_PREFIX = "dsr1"

    private val ioLock = Any()

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    fun notifyStateChanged() {
        _stateVersion.value = _stateVersion.value + 1L
    }

    private fun deFilesDir(context: Context): File =
        context.applicationContext.createDeviceProtectedStorageContext().filesDir

    private fun rulesAtomicFile(context: Context): AtomicFile =
        AtomicFile(File(deFilesDir(context), RULES_FILE_NAME))

    private fun runtimeAtomicFile(context: Context): AtomicFile =
        AtomicFile(File(deFilesDir(context), RUNTIME_FILE_NAME))

    fun loadRules(context: Context): List<DetoxScheduleRule> = synchronized(ioLock) {
        readRulesLocked(context)
    }

    fun saveRules(context: Context, rules: List<DetoxScheduleRule>): List<DetoxScheduleRule> = synchronized(ioLock) {
        val sanitized = DetoxScheduleMath.decode(DetoxScheduleMath.encode(rules))
        writeTextLocked(rulesAtomicFile(context), DetoxScheduleMath.encode(sanitized))
        notifyStateChanged()
        sanitized
    }

    fun upsertRule(context: Context, rule: DetoxScheduleRule): List<DetoxScheduleRule> = synchronized(ioLock) {
        if (!DetoxScheduleMath.isValidRule(rule)) return readRulesLocked(context)
        val normalized = DetoxScheduleMath.normalizeRule(rule)
        val current = readRulesLocked(context)
        val updated = ArrayList<DetoxScheduleRule>(current.size + 1)
        var replaced = false
        for (existing in current) {
            if (existing.id == normalized.id) {
                updated.add(normalized)
                replaced = true
            } else {
                updated.add(existing)
            }
        }
        if (!replaced && updated.size < DetoxScheduleMath.MAX_RULES) {
            updated.add(normalized)
        }
        val persisted = DetoxScheduleMath.decode(DetoxScheduleMath.encode(updated))
        writeTextLocked(rulesAtomicFile(context), DetoxScheduleMath.encode(persisted))
        notifyStateChanged()
        persisted
    }

    fun deleteRule(context: Context, ruleId: String): List<DetoxScheduleRule> = synchronized(ioLock) {
        val current = readRulesLocked(context)
        val updated = current.filterNot { it.id == ruleId }
        if (updated.size == current.size) return current
        writeTextLocked(rulesAtomicFile(context), DetoxScheduleMath.encode(updated))
        notifyStateChanged()
        updated
    }

    fun toggleRule(context: Context, ruleId: String, enabled: Boolean): List<DetoxScheduleRule> = synchronized(ioLock) {
        val current = readRulesLocked(context)
        var changed = false
        val updated = current.map { rule ->
            if (rule.id == ruleId && rule.enabled != enabled) {
                changed = true
                rule.copy(enabled = enabled)
            } else {
                rule
            }
        }
        if (!changed) return current
        writeTextLocked(rulesAtomicFile(context), DetoxScheduleMath.encode(updated))
        notifyStateChanged()
        updated
    }

    fun loadRuntimeState(context: Context): DetoxScheduleRuntimeState = synchronized(ioLock) {
        val file = runtimeAtomicFile(context)
        if (!file.baseFile.exists()) return DetoxScheduleRuntimeState()
        runCatching {
            decodeRuntimeState(String(file.readFully(), Charsets.UTF_8))
        }.onFailure {
            Log.w(TAG, "Failed reading detox schedule runtime state; using defaults", it)
        }.getOrDefault(DetoxScheduleRuntimeState())
    }

    fun saveRuntimeState(context: Context, state: DetoxScheduleRuntimeState) = synchronized(ioLock) {
        writeTextLocked(runtimeAtomicFile(context), encodeRuntimeState(state))
        notifyStateChanged()
    }

    private fun readRulesLocked(context: Context): List<DetoxScheduleRule> {
        val file = rulesAtomicFile(context)
        if (!file.baseFile.exists()) return emptyList()
        return runCatching {
            DetoxScheduleMath.decode(String(file.readFully(), Charsets.UTF_8))
        }.onFailure {
            Log.w(TAG, "Failed reading detox schedules AtomicFile; returning empty list", it)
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

    private fun encodeRuntimeState(state: DetoxScheduleRuntimeState): String = listOf(
        RUNTIME_PREFIX,
        if (state.scheduledActive) "1" else "0",
        state.scheduledWindowEndMs.coerceAtLeast(0L).toString(),
        state.suppressedUntilMs.coerceAtLeast(0L).toString()
    ).joinToString("|")

    private fun decodeRuntimeState(raw: String?): DetoxScheduleRuntimeState {
        if (raw.isNullOrBlank()) return DetoxScheduleRuntimeState()
        val parts = raw.trim().split("|")
        if (parts.size < 4 || parts[0] != RUNTIME_PREFIX) return DetoxScheduleRuntimeState()
        return DetoxScheduleRuntimeState(
            scheduledActive = parts[1] == "1",
            scheduledWindowEndMs = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            suppressedUntilMs = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        )
    }
}
