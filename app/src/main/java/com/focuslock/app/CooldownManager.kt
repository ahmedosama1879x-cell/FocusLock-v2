package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import org.json.JSONObject

@Immutable
data class PendingCooldown(
    val lockKey: String,
    val bootCount: Int,
    val targetElapsedMs: Long,
    val targetWallMs: Long,
    val durationMs: Long,
    val startedWallMs: Long
)

object CooldownManager {

    private const val TAG = "FocusLock"

    const val LOCK_KEY_TIME_TAMPER = "time_lock"
    const val LOCK_KEY_USER_CONTROL = "user_control_lock"
    const val LOCK_KEY_BOOT_SHIELD_EXIT = "boot_shield_exit_lock"
    const val LOCK_KEY_ADB = "adb_lock"
    const val LOCK_KEY_SAFE_BOOT = "safe_boot_lock"
    const val LOCK_KEY_PROFILE = "profile_lock"

    const val TEST_DURATION_MS = 30_000L
    const val TWELVE_HOURS_MS = 12L * 60L * 60L * 1_000L
    const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1_000L
    const val MINIMUM_HIGH_SECURITY_DURATION_MS = TWELVE_HOURS_MS

    val HIGH_SECURITY_LOCK_KEYS: Set<String> = setOf(
        LOCK_KEY_ADB,
        LOCK_KEY_SAFE_BOOT
    )

    private const val FIELD_BOOT_COUNT = "bootCount"
    private const val FIELD_TARGET_ELAPSED_MS = "targetElapsedMs"
    private const val FIELD_TARGET_WALL_MS = "targetWallMs"
    private const val FIELD_DURATION_MS = "durationMs"
    private const val FIELD_STARTED_WALL_MS = "startedWallMs"

    private val cooldownLock = Any()
    private val loggedRebootFallbacks = HashSet<String>()

    fun minimumDurationForLockKey(lockKey: String): Long {
        return if (HIGH_SECURITY_LOCK_KEYS.contains(lockKey)) {
            MINIMUM_HIGH_SECURITY_DURATION_MS
        } else {
            0L
        }
    }

    fun resolveLockDurationMs(lockKey: String, selectedDurationMs: Long): Long {
        val safeSelectedMs = selectedDurationMs.coerceAtLeast(1_000L)
        return maxOf(safeSelectedMs, minimumDurationForLockKey(lockKey))
    }

    fun recordArmedDuration(
        context: Context,
        lockKey: String,
        durationMs: Long
    ): Boolean {
        val appContext = context.applicationContext
        val safeDurationMs = resolveLockDurationMs(lockKey, durationMs)
        synchronized(cooldownLock) {
            val all = readArmedDurationsLocked(appContext).toMutableMap()
            all[lockKey] = safeDurationMs
            val saved = writeArmedDurationsLocked(appContext, all)
            Log.i(
                TAG,
                "Cooldown [$lockKey]: recorded armed duration snapshot (durationMs=$safeDurationMs, saved=$saved)"
            )
            return saved
        }
    }

    fun getArmedDurationMs(
        context: Context,
        lockKey: String,
        fallbackMs: Long
    ): Long {
        val appContext = context.applicationContext
        val safeFallbackMs = resolveLockDurationMs(lockKey, fallbackMs)
        synchronized(cooldownLock) {
            val recorded = readArmedDurationsLocked(appContext)[lockKey]
            return if (recorded != null && recorded > 0L) {
                resolveLockDurationMs(lockKey, recorded)
            } else {
                safeFallbackMs
            }
        }
    }

    fun getAllArmedDurations(context: Context): Map<String, Long> {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            return readArmedDurationsLocked(appContext)
        }
    }

    fun clearArmedDuration(context: Context, lockKey: String): Boolean {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val all = readArmedDurationsLocked(appContext).toMutableMap()
            if (all.remove(lockKey) == null) return true
            val saved = writeArmedDurationsLocked(appContext, all)
            Log.i(TAG, "Cooldown [$lockKey]: cleared armed duration snapshot (saved=$saved)")
            return saved
        }
    }

    fun startSnapshottedUnlockCooldown(
        context: Context,
        lockKey: String,
        fallbackDurationMs: Long,
        minDurationMs: Long = 0L
    ): PendingCooldown {
        val enforcedMinMs = maxOf(minDurationMs.coerceAtLeast(0L), minimumDurationForLockKey(lockKey))
        val resolvedDurationMs = getArmedDurationMs(context, lockKey, fallbackDurationMs)
        return startUnlockCooldown(
            context = context,
            lockKey = lockKey,
            durationMs = resolvedDurationMs,
            minDurationMs = enforcedMinMs
        )
    }

    fun startUnlockCooldown(
        context: Context,
        lockKey: String,
        durationMs: Long,
        minDurationMs: Long = 0L
    ): PendingCooldown {
        val appContext = context.applicationContext
        val enforcedMinMs = maxOf(minDurationMs.coerceAtLeast(0L), minimumDurationForLockKey(lockKey))
        val safeDurationMs = maxOf(durationMs.coerceAtLeast(1_000L), enforcedMinMs)
        synchronized(cooldownLock) {
            val all = readAllLocked(appContext).toMutableMap()
            val existing = all[lockKey]
            if (existing != null) {
                val existingRemaining = computeRemainingMsLocked(appContext, existing)
                if (existingRemaining > 0L) {
                    Log.i(
                        TAG,
                        "Cooldown [$lockKey]: already running (remainingMs=$existingRemaining, originalDurationMs=${existing.durationMs}); ignoring requested durationMs=$safeDurationMs"
                    )
                    return existing
                }
            }

            val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val nowWallMs = System.currentTimeMillis()
            val record = PendingCooldown(
                lockKey = lockKey,
                bootCount = currentBootCount,
                targetElapsedMs = nowElapsedMs + safeDurationMs,
                targetWallMs = nowWallMs + safeDurationMs,
                durationMs = safeDurationMs,
                startedWallMs = nowWallMs
            )
            all[lockKey] = record
            writeAllLocked(appContext, all)
            loggedRebootFallbacks.remove(lockKey)
            Log.i(
                TAG,
                "Cooldown [$lockKey]: started (durationMs=$safeDurationMs, enforcedMinMs=$enforcedMinMs, bootCount=$currentBootCount, targetElapsedMs=${record.targetElapsedMs}, targetWallMs=${record.targetWallMs})"
            )
            return record
        }
    }

    fun getPendingCooldown(context: Context, lockKey: String): PendingCooldown? {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            return readAllLocked(appContext)[lockKey]
        }
    }

    fun getRemainingMs(context: Context, lockKey: String): Long {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val record = readAllLocked(appContext)[lockKey] ?: return 0L
            return computeRemainingMsLocked(appContext, record)
        }
    }

    fun isReadyToUnlock(context: Context, lockKey: String): Boolean {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val record = readAllLocked(appContext)[lockKey] ?: return false
            return computeRemainingMsLocked(appContext, record) <= 0L
        }
    }

    fun cancelCooldown(context: Context, lockKey: String): Boolean {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val all = readAllLocked(appContext).toMutableMap()
            val removed = all.remove(lockKey) ?: return false
            val saved = writeAllLocked(appContext, all)
            loggedRebootFallbacks.remove(lockKey)
            Log.i(
                TAG,
                "Cooldown [$lockKey]: cancelled (saved=$saved, originalDurationMs=${removed.durationMs})"
            )
            return saved
        }
    }

    /**
     * Consumes and clears a pending cooldown.
     * [bypassVerified] allows M6 external recovery-code verification to clear an active cooldown
     * cleanly without altering the stored record schema.
     */
    fun consumeAndClearCooldown(
        context: Context,
        lockKey: String,
        bypassVerified: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val all = readAllLocked(appContext).toMutableMap()
            val record = all[lockKey]
            if (record == null) {
                if (bypassVerified) {
                    Log.i(TAG, "Cooldown [$lockKey]: bypass verified with no pending cooldown")
                    return true
                }
                return false
            }

            val remainingMs = computeRemainingMsLocked(appContext, record)
            if (!bypassVerified && remainingMs > 0L) {
                Log.w(
                    TAG,
                    "Cooldown [$lockKey]: consume refused (remainingMs=$remainingMs > 0)"
                )
                return false
            }

            all.remove(lockKey)
            val saved = writeAllLocked(appContext, all)
            loggedRebootFallbacks.remove(lockKey)
            Log.i(
                TAG,
                "Cooldown [$lockKey]: consumed and cleared (bypassVerified=$bypassVerified, saved=$saved)"
            )
            return saved
        }
    }

    fun getAllPendingCooldowns(context: Context): Map<String, PendingCooldown> {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            return readAllLocked(appContext)
        }
    }

    fun formatRemainingTime(remainingMs: Long): String {
        val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatDurationShort(durationMs: Long): String {
        val safeMs = durationMs.coerceAtLeast(1_000L)
        return when {
            safeMs % 3_600_000L == 0L -> "${safeMs / 3_600_000L}h"
            safeMs < 60_000L -> "${safeMs / 1_000L}s"
            safeMs % 60_000L == 0L -> "${safeMs / 60_000L}m"
            else -> formatRemainingTime(safeMs)
        }
    }

    private fun computeRemainingMsLocked(appContext: Context, record: PendingCooldown): Long {
        val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
        val sameBoot = record.bootCount != WatchdogPreferences.BOOT_COUNT_UNSET &&
            currentBootCount == record.bootCount

        return if (sameBoot) {
            (record.targetElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        } else {
            val wallRemaining = (record.targetWallMs - System.currentTimeMillis()).coerceAtLeast(0L)
            if (loggedRebootFallbacks.add(record.lockKey)) {
                Log.i(
                    TAG,
                    "Cooldown [${record.lockKey}]: reboot fallback active (savedBootCount=${record.bootCount}, currentBootCount=$currentBootCount, wallRemainingMs=$wallRemaining)"
                )
            }
            wallRemaining
        }
    }

    private fun readAllLocked(appContext: Context): Map<String, PendingCooldown> {
        val raw = WatchdogPreferences.getPendingCooldownsJsonDirectBoot(appContext)
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, PendingCooldown>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                result[key] = PendingCooldown(
                    lockKey = key,
                    bootCount = obj.optInt(FIELD_BOOT_COUNT, WatchdogPreferences.BOOT_COUNT_UNSET),
                    targetElapsedMs = obj.optLong(FIELD_TARGET_ELAPSED_MS, 0L),
                    targetWallMs = obj.optLong(FIELD_TARGET_WALL_MS, 0L),
                    durationMs = obj.optLong(FIELD_DURATION_MS, TEST_DURATION_MS),
                    startedWallMs = obj.optLong(FIELD_STARTED_WALL_MS, 0L)
                )
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "CooldownManager: failed to parse pending cooldowns JSON", e)
            emptyMap()
        }
    }

    private fun writeAllLocked(appContext: Context, records: Map<String, PendingCooldown>): Boolean {
        val root = JSONObject()
        for ((key, record) in records) {
            val obj = JSONObject().apply {
                put(FIELD_BOOT_COUNT, record.bootCount)
                put(FIELD_TARGET_ELAPSED_MS, record.targetElapsedMs)
                put(FIELD_TARGET_WALL_MS, record.targetWallMs)
                put(FIELD_DURATION_MS, record.durationMs)
                put(FIELD_STARTED_WALL_MS, record.startedWallMs)
            }
            root.put(key, obj)
        }
        return WatchdogPreferences.setPendingCooldownsJsonDirectBoot(appContext, root.toString())
    }

    private fun readArmedDurationsLocked(appContext: Context): Map<String, Long> {
        val raw = WatchdogPreferences.getArmedLockDurationsJsonDirectBoot(appContext)
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, Long>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = root.optLong(key, 0L)
                if (value > 0L) {
                    result[key] = value
                }
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "CooldownManager: failed to parse armed lock durations JSON", e)
            emptyMap()
        }
    }

    private fun writeArmedDurationsLocked(appContext: Context, records: Map<String, Long>): Boolean {
        val root = JSONObject()
        for ((key, durationMs) in records) {
            if (durationMs > 0L) {
                root.put(key, durationMs)
            }
        }
        return WatchdogPreferences.setArmedLockDurationsJsonDirectBoot(appContext, root.toString())
    }
}
