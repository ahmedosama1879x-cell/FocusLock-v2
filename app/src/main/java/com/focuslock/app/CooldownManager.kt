package com.focuslock.app

import android.content.Context
import com.focuslock.app.domain.CooldownMath
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

@Immutable
data class CooldownPreset(
    val durationMs: Long,
    val label: String
)

@Immutable
data class RatchetResult(
    val success: Boolean,
    val previousDurationMs: Long = 0L,
    val newDurationMs: Long = 0L,
    val cancelledPendingCooldown: Boolean = false,
    val errorMessage: String? = null
)

object CooldownManager {

    private const val TAG = "FocusLock"

    private val lockStateVersionCounter = AtomicLong(0L)
    private val _lockStateVersion = MutableStateFlow(0L)
    val lockStateVersion: StateFlow<Long> = _lockStateVersion.asStateFlow()

    fun notifyLockStateChanged() {
        _lockStateVersion.value = lockStateVersionCounter.incrementAndGet()
    }

    const val LOCK_KEY_INSTALL = "install_lock"
    const val LOCK_KEY_SELF_UPDATE = "self_update_lock"
    const val LOCK_KEY_APP_STORES = "app_stores_lock"
    const val LOCK_KEY_UNINSTALL = "uninstall_lock"
    const val LOCK_KEY_SELF_UNINSTALL = "self_uninstall_lock"
    const val LOCK_KEY_BOOT_SHIELD = "boot_shield_lock"
    const val LOCK_KEY_TIME_TAMPER = "time_lock"
    const val LOCK_KEY_USER_CONTROL = "user_control_lock"
    const val LOCK_KEY_COMPANION_SHIELD = "companion_shield_lock"
    const val LOCK_KEY_WATCHDOG = "watchdog_lock"
    const val LOCK_KEY_OVERLAY_GUARD = "overlay_guard_lock"
    const val LOCK_KEY_BOOT_SHIELD_EXIT = "boot_shield_exit_lock"
    const val LOCK_KEY_PROFILE = "profile_lock"
    const val LOCK_KEY_SAFE_BOOT = "safe_boot_lock"
    const val LOCK_KEY_ADB = "adb_lock"
    const val LOCK_KEY_UNKNOWN_SOURCES = "unknown_sources_lock"
    const val LOCK_KEY_APPS_CONTROL = "apps_control_lock"
    const val LOCK_KEY_LAUNCHER = "launcher_lock"
    const val LOCK_KEY_DEFAULT_APPS = "default_apps_lock"
    const val LOCK_KEY_RECENTS = "recents_lock"
    const val LOCK_KEY_BROWSER = "browser_lock"
    const val LOCK_KEY_CHROME_POLICY = "chrome_policy_lock"
    const val LOCK_KEY_CHROME_ACCOUNT_GUARD = "chrome_account_guard_lock"
    const val LOCK_KEY_WEBVIEW_SHIELD = "webview_shield_lock"
    const val LOCK_KEY_DNS = "dns_lock"
    const val LOCK_KEY_ASSIST_KEYGUARD = "assist_keyguard_lock"
    const val LOCK_KEY_OEM_ESCAPE = "oem_escape_lock"
    const val LOCK_KEY_RECOVERY_KEY = "recovery_key_lock"
    const val LOCK_KEY_HISTORY_ACCOUNTABILITY = "history_accountability_lock"
    const val LOCK_KEY_URL_BLOCKLIST = "url_blocklist_lock"
    const val LOCK_KEY_ZEN_GRAYSCALE = "zen_grayscale_lock"
    const val LOCK_KEY_PRIVATE_DNS_CARD = "private_dns_card_lock"
    const val LOCK_KEY_DARK_ROOM_GUARD = "dark_room_guard_lock"
    const val LOCK_KEY_BINGE_VELOCITY = "binge_velocity_lock"
    const val LOCK_KEY_CONTENT_SHIELD = "content_shield_lock"
    const val LOCK_KEY_PLAY_STORE = "play_store_lock"
    const val LOCK_KEY_CHROME_POLICIES = "chrome_policies_lock"
    const val LOCK_KEY_WEBSITE_BLOCKS = "website_blocks_lock"
    const val LOCK_KEY_EXPLICIT_SEARCH = "explicit_search_lock"
    const val LOCK_KEY_DETOX_SCHEDULES = "detox_schedules_lock"

    val SHIELD_CARD_LOCK_KEYS: Set<String> = setOf(
        LOCK_KEY_HISTORY_ACCOUNTABILITY,
        LOCK_KEY_URL_BLOCKLIST,
        LOCK_KEY_ZEN_GRAYSCALE,
        LOCK_KEY_PRIVATE_DNS_CARD,
        LOCK_KEY_DARK_ROOM_GUARD,
        LOCK_KEY_BINGE_VELOCITY,
        LOCK_KEY_CONTENT_SHIELD,
        LOCK_KEY_PLAY_STORE,
        LOCK_KEY_CHROME_POLICIES,
        LOCK_KEY_WEBSITE_BLOCKS,
        LOCK_KEY_EXPLICIT_SEARCH,
        LOCK_KEY_DETOX_SCHEDULES
    )

    fun isShieldCardLockKey(lockKey: String): Boolean = SHIELD_CARD_LOCK_KEYS.contains(lockKey)

    const val APP_SUSPEND_KEY_PREFIX = "app_suspend:"
    const val APP_FREEZE_KEY_PREFIX = "app_freeze:"

    fun appSuspendLockKey(packageName: String): String = "$APP_SUSPEND_KEY_PREFIX$packageName"

    fun appFreezeLockKey(packageName: String): String = "$APP_FREEZE_KEY_PREFIX$packageName"

    fun isAppLockKey(lockKey: String): Boolean =
        lockKey.startsWith(APP_SUSPEND_KEY_PREFIX) || lockKey.startsWith(APP_FREEZE_KEY_PREFIX)

    val ALL_LOCK_KEYS: List<String> = listOf(
        LOCK_KEY_INSTALL,
        LOCK_KEY_SELF_UPDATE,
        LOCK_KEY_UNINSTALL,
        LOCK_KEY_SELF_UNINSTALL,
        LOCK_KEY_BOOT_SHIELD,
        LOCK_KEY_TIME_TAMPER,
        LOCK_KEY_USER_CONTROL,
        LOCK_KEY_COMPANION_SHIELD,
        LOCK_KEY_WATCHDOG,
        LOCK_KEY_OVERLAY_GUARD,
        LOCK_KEY_ASSIST_KEYGUARD,
        LOCK_KEY_OEM_ESCAPE,
        LOCK_KEY_BOOT_SHIELD_EXIT,
        LOCK_KEY_PROFILE,
        LOCK_KEY_SAFE_BOOT,
        LOCK_KEY_ADB,
        LOCK_KEY_UNKNOWN_SOURCES,
        LOCK_KEY_APPS_CONTROL,
        LOCK_KEY_LAUNCHER,
        LOCK_KEY_DEFAULT_APPS,
        LOCK_KEY_RECENTS,
        LOCK_KEY_BROWSER,
        LOCK_KEY_CHROME_POLICY,
        LOCK_KEY_CHROME_ACCOUNT_GUARD,
        LOCK_KEY_WEBVIEW_SHIELD,
        LOCK_KEY_DNS
    )

    const val DURATION_30S_MS = 30_000L
    const val DURATION_1H_MS = 1L * 60L * 60L * 1_000L
    const val DURATION_6H_MS = 6L * 60L * 60L * 1_000L
    const val DURATION_12H_MS = 12L * 60L * 60L * 1_000L
    const val DURATION_24H_MS = 24L * 60L * 60L * 1_000L
    const val DURATION_2D_MS = 2L * 24L * 60L * 60L * 1_000L
    const val DURATION_3D_MS = 3L * 24L * 60L * 60L * 1_000L
    const val DURATION_5D_MS = 5L * 24L * 60L * 60L * 1_000L
    const val DURATION_7D_MS = 7L * 24L * 60L * 60L * 1_000L

    // Backwards-compatible aliases
    const val TEST_DURATION_MS = DURATION_30S_MS
    const val TWELVE_HOURS_MS = DURATION_12H_MS
    const val TWENTY_FOUR_HOURS_MS = DURATION_24H_MS
    const val MINIMUM_HIGH_SECURITY_DURATION_MS = DURATION_12H_MS
    const val INSTALL_LOCK_CONFIRM_MIN_DURATION_MS = DURATION_12H_MS
    const val UNKNOWN_SOURCES_CONFIRM_MIN_DURATION_MS = DURATION_12H_MS
    const val DNS_LOCK_CONFIRM_MIN_DURATION_MS = DURATION_12H_MS
    const val MULTI_DAY_MIN_DURATION_MS = DURATION_2D_MS

    val HIGH_SECURITY_LOCK_KEYS: Set<String> = setOf(
        LOCK_KEY_ADB,
        LOCK_KEY_SAFE_BOOT,
        LOCK_KEY_RECOVERY_KEY
    )

    val SAFE_BATCH_EXCLUDED_LOCK_KEYS: Set<String> = setOf(
        LOCK_KEY_ADB,
        LOCK_KEY_INSTALL,
        LOCK_KEY_SELF_UPDATE,
        LOCK_KEY_APP_STORES,
        LOCK_KEY_UNKNOWN_SOURCES,
        LOCK_KEY_APPS_CONTROL,
        LOCK_KEY_RECENTS,
        LOCK_KEY_DEFAULT_APPS,
        LOCK_KEY_DNS,
        LOCK_KEY_OEM_ESCAPE,
        LOCK_KEY_CHROME_ACCOUNT_GUARD
    )

    val STANDARD_PRESETS: List<CooldownPreset> = listOf(
        CooldownPreset(DURATION_30S_MS, "30s"),
        CooldownPreset(DURATION_1H_MS, "1h"),
        CooldownPreset(DURATION_6H_MS, "6h"),
        CooldownPreset(DURATION_12H_MS, "12h"),
        CooldownPreset(DURATION_24H_MS, "24h"),
        CooldownPreset(DURATION_2D_MS, "2d"),
        CooldownPreset(DURATION_3D_MS, "3d"),
        CooldownPreset(DURATION_5D_MS, "5d"),
        CooldownPreset(DURATION_7D_MS, "7d")
    )

    val HIGH_SECURITY_PRESETS: List<CooldownPreset> = listOf(
        CooldownPreset(DURATION_12H_MS, "12h"),
        CooldownPreset(DURATION_24H_MS, "24h"),
        CooldownPreset(DURATION_2D_MS, "2d"),
        CooldownPreset(DURATION_3D_MS, "3d"),
        CooldownPreset(DURATION_5D_MS, "5d"),
        CooldownPreset(DURATION_7D_MS, "7d")
    )

    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3_600L
    private const val SECONDS_PER_DAY = 86_400L

    private const val FIELD_BOOT_COUNT = "bootCount"
    private const val FIELD_TARGET_ELAPSED_MS = "targetElapsedMs"
    private const val FIELD_TARGET_WALL_MS = "targetWallMs"
    private const val FIELD_DURATION_MS = "durationMs"
    private const val FIELD_STARTED_WALL_MS = "startedWallMs"

    private val cooldownLock = Any()
    private val loggedRebootFallbacks = HashSet<String>()

    fun presetsForLockKey(lockKey: String): List<CooldownPreset> {
        return if (HIGH_SECURITY_LOCK_KEYS.contains(lockKey)) {
            HIGH_SECURITY_PRESETS
        } else {
            STANDARD_PRESETS
        }
    }

    fun minimumDurationForLockKey(lockKey: String): Long {
        return if (HIGH_SECURITY_LOCK_KEYS.contains(lockKey)) {
            MINIMUM_HIGH_SECURITY_DURATION_MS
        } else {
            0L
        }
    }

    fun defaultDurationForLockKey(lockKey: String): Long {
        return if (HIGH_SECURITY_LOCK_KEYS.contains(lockKey)) {
            MINIMUM_HIGH_SECURITY_DURATION_MS
        } else {
            DURATION_30S_MS
        }
    }

    fun isMultiDayDuration(durationMs: Long): Boolean {
        return durationMs >= MULTI_DAY_MIN_DURATION_MS
    }

    fun resolveLockDurationMs(lockKey: String, selectedDurationMs: Long): Long {
        val safeSelectedMs = selectedDurationMs.coerceAtLeast(1_000L)
        return maxOf(safeSelectedMs, minimumDurationForLockKey(lockKey))
    }

    fun getPreferredDurationMs(context: Context, lockKey: String): Long {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val stored = readPreferredDurationsLocked(appContext)[lockKey]
            val candidate = when {
                stored != null && stored > 0L -> stored
                isAppLockKey(lockKey) -> WatchdogPreferences.getDefaultAppLockDurationMsDirectBoot(appContext)
                else -> defaultDurationForLockKey(lockKey)
            }
            return resolveLockDurationMs(lockKey, candidate)
        }
    }

    fun getAllPreferredDurations(context: Context): Map<String, Long> {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val stored = readPreferredDurationsLocked(appContext)
            val resolved = LinkedHashMap<String, Long>(ALL_LOCK_KEYS.size + SHIELD_CARD_LOCK_KEYS.size + stored.size + 1)
            for (lockKey in ALL_LOCK_KEYS + SHIELD_CARD_LOCK_KEYS + LOCK_KEY_RECOVERY_KEY) {
                val raw = stored[lockKey]
                val candidate = if (raw != null && raw > 0L) raw else defaultDurationForLockKey(lockKey)
                resolved[lockKey] = resolveLockDurationMs(lockKey, candidate)
            }
            for ((extraKey, raw) in stored) {
                if (!resolved.containsKey(extraKey) && raw > 0L) {
                    resolved[extraKey] = resolveLockDurationMs(extraKey, raw)
                }
            }
            return resolved
        }
    }

    fun setPreferredDurationMs(
        context: Context,
        lockKey: String,
        durationMs: Long
    ): Boolean {
        val appContext = context.applicationContext
        val safeDurationMs = resolveLockDurationMs(lockKey, durationMs)
        synchronized(cooldownLock) {
            val all = readPreferredDurationsLocked(appContext).toMutableMap()
            all[lockKey] = safeDurationMs
            val saved = writePreferredDurationsLocked(appContext, all)
            Log.i(
                TAG,
                "Cooldown [$lockKey]: updated preferred duration (durationMs=$safeDurationMs, saved=$saved)"
            )
            return saved
        }
    }

    fun applyDefaultAppLockDurationMs(context: Context, durationMs: Long): Boolean {
        val appContext = context.applicationContext
        val safeDurationMs = durationMs.coerceAtLeast(1_000L)
        synchronized(cooldownLock) {
            val savedDefault = WatchdogPreferences.setDefaultAppLockDurationMsDirectBoot(appContext, safeDurationMs)
            val armed = readArmedDurationsLocked(appContext)
            val pending = readAllLocked(appContext)
            val preferred = readPreferredDurationsLocked(appContext).toMutableMap()
            val keysToReset = preferred.keys.filter { key ->
                isAppLockKey(key) && !armed.containsKey(key) && !pending.containsKey(key)
            }
            var prefsUpdated = true
            if (keysToReset.isNotEmpty()) {
                for (key in keysToReset) {
                    preferred.remove(key)
                }
                prefsUpdated = writePreferredDurationsLocked(appContext, preferred)
            }
            Log.i(
                TAG,
                "Cooldown [app_default]: applied default app timer=${formatDurationShort(safeDurationMs)} (resetOverrides=${keysToReset.size}, saved=$savedDefault)"
            )
            return savedDefault && prefsUpdated
        }
    }

    fun hasRecordedArmedDuration(context: Context, lockKey: String): Boolean {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val recorded = readArmedDurationsLocked(appContext)[lockKey]
            return recorded != null && recorded > 0L
        }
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

    fun ratchetArmedDurationUp(
        context: Context,
        lockKey: String,
        requestedDurationMs: Long
    ): RatchetResult {
        val appContext = context.applicationContext
        val minRequired = minimumDurationForLockKey(lockKey)
        if (requestedDurationMs <= 0L || requestedDurationMs < minRequired) {
            return RatchetResult(
                success = false,
                errorMessage = "Requested duration (${formatDurationShort(requestedDurationMs.coerceAtLeast(1_000L))}) violates minimum requirement for $lockKey."
            )
        }
        val effectiveRequested = resolveLockDurationMs(lockKey, requestedDurationMs)

        synchronized(cooldownLock) {
            val allArmed = readArmedDurationsLocked(appContext).toMutableMap()
            val rawArmed = allArmed[lockKey]
            if (rawArmed == null || rawArmed <= 0L) {
                Log.w(TAG, "Cooldown [$lockKey]: ratchet rejected (no active armed duration snapshot)")
                return RatchetResult(
                    success = false,
                    errorMessage = "Lock has no active armed timer snapshot."
                )
            }

            val allPending = readAllLocked(appContext).toMutableMap()
            val pendingRecord = allPending[lockKey]
            val existingArmedMs = maxOf(
                resolveLockDurationMs(lockKey, rawArmed),
                pendingRecord?.durationMs ?: 0L
            )
            if (!CooldownMath.isUpwardRatchet(effectiveRequested, existingArmedMs)) {
                Log.w(
                    TAG,
                    "Cooldown [$lockKey]: ratchet rejected (${formatDurationShort(effectiveRequested)} <= ${formatDurationShort(existingArmedMs)})"
                )
                return RatchetResult(
                    success = false,
                    previousDurationMs = existingArmedMs,
                    newDurationMs = existingArmedMs,
                    errorMessage = "Timer can only be extended upward above ${formatDurationShort(existingArmedMs)}."
                )
            }

            val previousPendingSnapshot = if (pendingRecord != null) allPending.toMap() else null
            var cancelledPending = false
            if (pendingRecord != null) {
                allPending.remove(lockKey)
                if (!writeAllLocked(appContext, allPending)) {
                    return RatchetResult(
                        success = false,
                        previousDurationMs = existingArmedMs,
                        newDurationMs = existingArmedMs,
                        errorMessage = "Failed to cancel active unlock countdown atomically."
                    )
                }
                loggedRebootFallbacks.remove(lockKey)
                cancelledPending = true
            }

            allArmed[lockKey] = effectiveRequested
            if (!writeArmedDurationsLocked(appContext, allArmed)) {
                if (previousPendingSnapshot != null) {
                    writeAllLocked(appContext, previousPendingSnapshot)
                }
                return RatchetResult(
                    success = false,
                    previousDurationMs = existingArmedMs,
                    newDurationMs = existingArmedMs,
                    errorMessage = "Failed to persist upgraded armed duration snapshot."
                )
            }

            val allPreferred = readPreferredDurationsLocked(appContext).toMutableMap()
            allPreferred[lockKey] = effectiveRequested
            writePreferredDurationsLocked(appContext, allPreferred)

            val oldLabel = formatDurationShort(existingArmedMs)
            val newLabel = formatDurationShort(effectiveRequested)
            Log.i(TAG, "Ratcheted $lockKey upward: $oldLabel -> $newLabel (cancelledCooldown=$cancelledPending)")
            return RatchetResult(
                success = true,
                previousDurationMs = existingArmedMs,
                newDurationMs = effectiveRequested,
                cancelledPendingCooldown = cancelledPending
            )
        }
    }

    /**
     * Upgrade migration helper: ensures any lock that is already active on launch (e.g. armed in an
     * earlier milestone before per-feature snapshots existed) receives a deterministic snapshot
     * without ever overwriting an existing armed snapshot.
     */
    fun backfillMissingArmedDurations(
        context: Context,
        activeLockKeys: Set<String>
    ): Map<String, Long> {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val armed = readArmedDurationsLocked(appContext).toMutableMap()
            if (activeLockKeys.isEmpty()) {
                return armed.mapValues { (k, v) -> resolveLockDurationMs(k, v) }
            }
            val preferred = readPreferredDurationsLocked(appContext)
            var changed = false
            for (lockKey in activeLockKeys) {
                val existing = armed[lockKey]
                if (existing == null || existing <= 0L) {
                    val prefCandidate = preferred[lockKey]?.takeIf { it > 0L }
                        ?: defaultDurationForLockKey(lockKey)
                    val backfilledMs = resolveLockDurationMs(lockKey, prefCandidate)
                    armed[lockKey] = backfilledMs
                    changed = true
                    Log.i(
                        TAG,
                        "Cooldown [$lockKey]: backfilled missing armed snapshot on active lock (durationMs=$backfilledMs)"
                    )
                } else {
                    val enforcedMs = resolveLockDurationMs(lockKey, existing)
                    if (enforcedMs != existing) {
                        armed[lockKey] = enforcedMs
                        changed = true
                    }
                }
            }
            if (changed) {
                writeArmedDurationsLocked(appContext, armed)
            }
            return armed.mapValues { (k, v) -> resolveLockDurationMs(k, v) }
        }
    }

    fun getArmedDurationMs(
        context: Context,
        lockKey: String,
        fallbackMs: Long? = null
    ): Long {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            val recorded = readArmedDurationsLocked(appContext)[lockKey]
            if (recorded != null && recorded > 0L) {
                return resolveLockDurationMs(lockKey, recorded)
            }
            val preferred = readPreferredDurationsLocked(appContext)[lockKey]
            val candidate = when {
                fallbackMs != null && fallbackMs > 0L -> fallbackMs
                preferred != null && preferred > 0L -> preferred
                isAppLockKey(lockKey) -> WatchdogPreferences.getDefaultAppLockDurationMsDirectBoot(appContext)
                else -> defaultDurationForLockKey(lockKey)
            }
            return resolveLockDurationMs(lockKey, candidate)
        }
    }

    fun getAllArmedDurations(context: Context): Map<String, Long> {
        val appContext = context.applicationContext
        synchronized(cooldownLock) {
            return readArmedDurationsLocked(appContext)
                .mapValues { (key, value) -> resolveLockDurationMs(key, value) }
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
        fallbackDurationMs: Long? = null,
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

    /**
     * Clock model: targets are stored as SystemClock.elapsedRealtime() paired with
     * Settings.Global.BOOT_COUNT. Wall-clock is used only after a reboot or when BOOT_COUNT is unavailable.
     */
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

    fun computeRemainingMap(
        context: Context,
        records: Map<String, PendingCooldown>
    ): Map<String, Long> {
        if (records.isEmpty()) return emptyMap()
        val appContext = context.applicationContext
        val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val nowWallMs = System.currentTimeMillis()
        synchronized(cooldownLock) {
            val out = LinkedHashMap<String, Long>(records.size)
            for ((key, record) in records) {
                out[key] = remainingForRecordLocked(record, currentBootCount, nowElapsedMs, nowWallMs)
            }
            return out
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
        return when {
            totalSeconds >= SECONDS_PER_DAY -> {
                val days = totalSeconds / SECONDS_PER_DAY
                val remAfterDays = totalSeconds % SECONDS_PER_DAY
                val hours = remAfterDays / SECONDS_PER_HOUR
                val minutes = (remAfterDays % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
                val seconds = remAfterDays % SECONDS_PER_MINUTE
                String.format(java.util.Locale.US, "%dd %02d:%02d:%02d", days, hours, minutes, seconds)
            }

            totalSeconds >= SECONDS_PER_HOUR -> {
                val hours = totalSeconds / SECONDS_PER_HOUR
                val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
                val seconds = totalSeconds % SECONDS_PER_MINUTE
                String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
            }

            else -> {
                val minutes = totalSeconds / SECONDS_PER_MINUTE
                val seconds = totalSeconds % SECONDS_PER_MINUTE
                String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }

    fun formatDurationShort(durationMs: Long): String {
        val safeMs = durationMs.coerceAtLeast(1_000L)
        return when {
            safeMs == DURATION_30S_MS -> "30s"
            safeMs == DURATION_1H_MS -> "1h"
            safeMs == DURATION_6H_MS -> "6h"
            safeMs == DURATION_12H_MS -> "12h"
            safeMs == DURATION_24H_MS -> "24h"
            safeMs == DURATION_2D_MS -> "2d"
            safeMs == DURATION_3D_MS -> "3d"
            safeMs == DURATION_5D_MS -> "5d"
            safeMs == DURATION_7D_MS -> "7d"
            safeMs >= 2L * DURATION_24H_MS && safeMs % DURATION_24H_MS == 0L ->
                "${safeMs / DURATION_24H_MS}d"
            safeMs % DURATION_1H_MS == 0L -> "${safeMs / DURATION_1H_MS}h"
            safeMs < 60_000L && safeMs % 1_000L == 0L -> "${safeMs / 1_000L}s"
            safeMs % 60_000L == 0L -> "${safeMs / 60_000L}m"
            else -> formatRemainingTime(safeMs)
        }
    }

    private fun remainingForRecordLocked(
        record: PendingCooldown,
        currentBootCount: Int,
        nowElapsedMs: Long,
        nowWallMs: Long
    ): Long {
        val maxDurationMs = resolveLockDurationMs(record.lockKey, record.durationMs)
        val sameBoot = record.bootCount != WatchdogPreferences.BOOT_COUNT_UNSET &&
            currentBootCount == record.bootCount &&
            record.targetElapsedMs > 0L
        val result = CooldownMath.remainingMs(
            recordBootCount = record.bootCount,
            currentBootCount = currentBootCount,
            bootCountUnset = WatchdogPreferences.BOOT_COUNT_UNSET,
            targetElapsedMs = record.targetElapsedMs,
            targetWallMs = record.targetWallMs,
            startedWallMs = record.startedWallMs,
            durationMs = record.durationMs,
            maxDurationMs = maxDurationMs,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs
        )
        if (sameBoot) return result
        val wallRemaining = result
        val rawWallRemaining = when {
            record.targetWallMs > 0L -> record.targetWallMs
            record.startedWallMs > 0L -> record.startedWallMs + record.durationMs
            else -> 0L
        } - nowWallMs
        if (loggedRebootFallbacks.add(record.lockKey)) {
            Log.i(
                TAG,
                "Cooldown [${record.lockKey}]: reboot fallback active (savedBootCount=${record.bootCount}, currentBootCount=$currentBootCount, rawWallRemainingMs=$rawWallRemaining, clampedRemainingMs=$wallRemaining)"
            )
        }
        return wallRemaining
    }

    private fun computeRemainingMsLocked(appContext: Context, record: PendingCooldown): Long {
        return remainingForRecordLocked(
            record,
            WatchdogPreferences.getCurrentBootCount(appContext),
            SystemClock.elapsedRealtime(),
            System.currentTimeMillis()
        )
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
                val storedDuration = obj.optLong(FIELD_DURATION_MS, defaultDurationForLockKey(key))
                result[key] = PendingCooldown(
                    lockKey = key,
                    bootCount = obj.optInt(FIELD_BOOT_COUNT, WatchdogPreferences.BOOT_COUNT_UNSET),
                    targetElapsedMs = obj.optLong(FIELD_TARGET_ELAPSED_MS, 0L),
                    targetWallMs = obj.optLong(FIELD_TARGET_WALL_MS, 0L),
                    durationMs = resolveLockDurationMs(key, storedDuration),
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
            .also { saved -> if (saved) notifyLockStateChanged() }
    }

    private fun readArmedDurationsLocked(appContext: Context): Map<String, Long> {
        return parseDurationMapJson(
            raw = WatchdogPreferences.getArmedLockDurationsJsonDirectBoot(appContext),
            label = "armed lock durations"
        )
    }

    private fun writeArmedDurationsLocked(appContext: Context, records: Map<String, Long>): Boolean {
        return WatchdogPreferences.setArmedLockDurationsJsonDirectBoot(
            appContext,
            serializeDurationMapJson(records)
        ).also { saved -> if (saved) notifyLockStateChanged() }
    }

    private fun readPreferredDurationsLocked(appContext: Context): Map<String, Long> {
        return parseDurationMapJson(
            raw = WatchdogPreferences.getPreferredLockDurationsJsonDirectBoot(appContext),
            label = "preferred lock durations"
        )
    }

    private fun writePreferredDurationsLocked(appContext: Context, records: Map<String, Long>): Boolean {
        return WatchdogPreferences.setPreferredLockDurationsJsonDirectBoot(
            appContext,
            serializeDurationMapJson(records)
        ).also { saved -> if (saved) notifyLockStateChanged() }
    }

    private fun parseDurationMapJson(raw: String, label: String): Map<String, Long> {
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
            Log.e(TAG, "CooldownManager: failed to parse $label JSON", e)
            emptyMap()
        }
    }

    private fun serializeDurationMapJson(records: Map<String, Long>): String {
        val root = JSONObject()
        for ((key, durationMs) in records) {
            if (durationMs > 0L) {
                root.put(key, durationMs)
            }
        }
        return root.toString()
    }
}
