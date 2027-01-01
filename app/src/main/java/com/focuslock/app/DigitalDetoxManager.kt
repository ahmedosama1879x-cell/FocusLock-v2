package com.focuslock.app

import android.content.Context
import android.content.Intent
import android.util.Log
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.domain.DigitalDetoxSessionState
import kotlinx.coroutines.flow.StateFlow

data class DigitalDetoxActionResult(
    val applied: Boolean,
    val session: DigitalDetoxSessionState,
    val suspendedCount: Int = 0,
    val unsuspendedCount: Int = 0,
    val preservedExternalCount: Int = 0,
    val failedCount: Int = 0,
    val message: String
)

/**
 * Direct-Boot-safe Digital Detox Mode runtime manager.
 *
 * - Enforces strict Union-of-Locks (`ManualShield || QuickBlock || Schedule || DetoxNonWhitelisted`).
 * - Routes all DPM suspension/unsuspension strictly through [AppSuspensionManager.applyDpmSuspensionOnly].
 * - Zero-Mercy once active: no on-device early cancel; additive extend capped at 24h; tightening-only edits.
 * - Survives reboots via Direct-Boot wall-clock persistence and auto-unblocks cleanly on `00:00`.
 */
object DigitalDetoxManager {

    const val TAG = "FocusLockDetox"
    const val ACTION_DIGITAL_DETOX_EXPIRE = "com.focuslock.app.action.DIGITAL_DETOX_EXPIRE"

    val stateVersion: StateFlow<Long>
        get() = DigitalDetoxStore.stateVersion

    private val managerLock = Any()

    fun getSessionState(context: Context): DigitalDetoxSessionState =
        DigitalDetoxStore.readSessionState(context.applicationContext)

    fun getSavedConfig(context: Context): DigitalDetoxConfig =
        DigitalDetoxStore.readConfig(context.applicationContext)

    fun isActive(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        DigitalDetoxMath.isActiveAt(getSessionState(context), nowMs)

    fun getAppliedPackages(context: Context): Set<String> =
        DigitalDetoxStore.readAppliedPackages(context.applicationContext)

    fun getActiveOwnedPackages(context: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        val appContext = context.applicationContext
        val state = DigitalDetoxStore.readSessionState(appContext)
        return if (DigitalDetoxMath.isActiveAt(state, nowMs)) DigitalDetoxStore.readAppliedPackages(appContext) else emptySet()
    }

    fun getLockSourcesSnapshot(context: Context): DetoxLockSources =
        DigitalDetoxStore.collectLockSources(context.applicationContext)

    fun getEffectiveWhitelistPackages(context: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        val appContext = context.applicationContext
        val state = DigitalDetoxStore.readSessionState(appContext)
        if (!DigitalDetoxMath.isActiveAt(state, nowMs)) return emptySet()
        val locks = DigitalDetoxStore.collectLockSources(appContext)
        return DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            state.whitelistPackages, locks.manualSuspendedPackages,
            locks.quickBlockActivePackages, locks.scheduleActivePackages
        )
    }

    fun saveConfig(
        context: Context,
        whitelistPackages: Set<String>,
        allowedNotificationPackages: Set<String>,
        muteNotificationsEnabled: Boolean,
        allowedNotificationsCustomized: Boolean
    ): DigitalDetoxConfig {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val session = DigitalDetoxStore.readSessionState(appContext)
            val active = DigitalDetoxMath.isActiveAt(session, System.currentTimeMillis())
            val safeWhitelist = DigitalDetoxMath.applyMidSessionWhitelistEdit(
                if (active) session.whitelistPackages else whitelistPackages, whitelistPackages, active
            )
            val effectiveNotifs = if (allowedNotificationsCustomized) {
                allowedNotificationPackages.mapNotNullTo(LinkedHashSet()) { it.trim().takeIf { s -> s.isNotEmpty() } }
            } else {
                safeWhitelist
            }
            val cfg = DigitalDetoxConfig(safeWhitelist, effectiveNotifs, muteNotificationsEnabled, allowedNotificationsCustomized)
            DigitalDetoxStore.writeConfig(appContext, cfg)
            DigitalDetoxStore.notifyStateChanged()
            return cfg
        }
    }

    fun startDetoxSession(
        context: Context,
        durationMs: Long,
        whitelist: Set<String>,
        allowedNotifPackages: Set<String>,
        muteEnabled: Boolean
    ): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val nowMs = System.currentTimeMillis()
            val existing = DigitalDetoxStore.readSessionState(appContext)
            if (DigitalDetoxMath.isActiveAt(existing, nowMs)) {
                return DigitalDetoxActionResult(false, existing, message = "Digital Detox is already active — use +Extend to add time.")
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return DigitalDetoxActionResult(false, existing, message = "FocusLock is not set as Device Owner.")
            }
            val cleanNotifs = allowedNotifPackages.mapNotNullTo(LinkedHashSet()) { it.trim().takeIf { s -> s.isNotEmpty() } }
            val endMs = nowMs + DigitalDetoxMath.clampInitialDurationMs(durationMs)
            return activateSessionLocked(appContext, nowMs, endMs, whitelist, cleanNotifs, muteEnabled, saveConfig = true)
        }
    }

    fun extendDetoxSession(context: Context, deltaMs: Long): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val nowMs = System.currentTimeMillis()
            val current = DigitalDetoxStore.readSessionState(appContext)
            if (!DigitalDetoxMath.isActiveAt(current, nowMs)) {
                return DigitalDetoxActionResult(false, current, message = "No active Digital Detox session to extend.")
            }
            val nextEndMs = DigitalDetoxMath.extendDetoxEndMs(current.endTimeMs, nowMs, deltaMs)
            val updated = current.copy(endTimeMs = nextEndMs)
            DigitalDetoxStore.writeSessionState(appContext, updated)
            DigitalDetoxStore.syncExpiryAlarm(appContext, nextEndMs)
            DigitalDetoxStore.notifyStateChanged()
            Log.i(TAG, "extendDetoxSession: +${deltaMs}ms -> endTimeMs=$nextEndMs")
            return DigitalDetoxActionResult(true, updated, message = "Extended Detox (+${CooldownManager.formatDurationShort(deltaMs)}).")
        }
    }

    fun removeWhitelistPackageMidSession(context: Context, packageName: String): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        val pkg = packageName.trim()
        synchronized(managerLock) {
            val current = DigitalDetoxStore.readSessionState(appContext)
            if (!DigitalDetoxMath.isActiveAt(current, System.currentTimeMillis())) {
                return DigitalDetoxActionResult(false, current, message = "Digital Detox is not active.")
            }
            if (pkg.isEmpty() || pkg !in current.whitelistPackages) {
                return DigitalDetoxActionResult(false, current, message = "Package is not on the active whitelist.")
            }
            val tightened = DigitalDetoxMath.applyMidSessionWhitelistEdit(current.whitelistPackages, current.whitelistPackages - pkg, true)
            val updated = current.copy(whitelistPackages = tightened)
            val toSuspend = DigitalDetoxMath.computeDetoxTargetsToSuspend(
                setOf(pkg), DigitalDetoxStore.collectDynamicProtectedPackages(appContext), tightened
            )
            val batch = if (AppSuspensionManager.isDeviceOwner(appContext)) {
                AppSuspensionManager.applyDpmSuspensionOnly(appContext, toSuspend, suspended = true)
            } else {
                DpmSuspensionBatchResult(isDeviceOwner = false)
            }
            val nextApplied = LinkedHashSet<String>(DigitalDetoxStore.readAppliedPackages(appContext)).apply {
                addAll(batch.succeededPackages)
            }
            DigitalDetoxStore.writeSessionAndApplied(appContext, updated, nextApplied)
            DigitalDetoxStore.notifyStateChanged()
            Log.i(TAG, "removeWhitelistPackageMidSession: removed $pkg (suspended=${batch.succeededPackages.size})")
            return DigitalDetoxActionResult(
                applied = true, session = updated,
                suspendedCount = batch.succeededPackages.size, failedCount = batch.failedPackages.size,
                message = "Removed from whitelist and locked until Detox ends."
            )
        }
    }

    fun reconcile(context: Context, nowMs: Long = System.currentTimeMillis()): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val state = DigitalDetoxStore.readSessionState(appContext)
            val applied = DigitalDetoxStore.readAppliedPackages(appContext)
            if (!state.active && applied.isEmpty()) {
                if (DigitalDetoxLauncherHelper.isDetoxHomeAliasEnabled(appContext)) {
                    DigitalDetoxLauncherHelper.restoreOriginalLauncher(appContext, launchHomeIfOverlayVisible = true)
                    DigitalDetoxStore.notifyStateChanged()
                }
                return DigitalDetoxActionResult(false, state, message = "Digital Detox idle")
            }

            val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
            val protected = DigitalDetoxStore.collectDynamicProtectedPackages(appContext)
            if (DigitalDetoxMath.isActiveAt(state, nowMs)) {
                val installedUser = DigitalDetoxStore.collectLaunchableUserPackages(appContext)
                val targets = DigitalDetoxMath.computeDetoxTargetsToSuspend(installedUser, protected, state.whitelistPackages)
                val batch = if (isOwner) {
                    AppSuspensionManager.applyDpmSuspensionOnly(appContext, targets, suspended = true)
                } else {
                    DpmSuspensionBatchResult(isDeviceOwner = false)
                }
                val nextApplied = LinkedHashSet<String>(applied).apply { addAll(batch.succeededPackages) }
                if (nextApplied != applied) DigitalDetoxStore.writeSessionAndApplied(appContext, state, nextApplied)
                if (isOwner && !DigitalDetoxLauncherHelper.isDetoxHomePinActive(appContext)) {
                    DigitalDetoxLauncherHelper.reassertTemporaryDetoxLauncher(appContext)
                }
                DigitalDetoxStore.syncExpiryAlarm(appContext, state.endTimeMs)
                DigitalDetoxStore.notifyStateChanged()
                Log.i(TAG, "reconcile[active]: re-asserted=${batch.succeededPackages.size}, totalApplied=${nextApplied.size}")
                return DigitalDetoxActionResult(true, state, suspendedCount = batch.succeededPackages.size, failedCount = batch.failedPackages.size, message = "Digital Detox active")
            }

            val locks = DigitalDetoxStore.collectLockSources(appContext)
            val toUnsuspend = DigitalDetoxMath.computeDetoxAutoUnblockTargets(
                applied, locks.manualSuspendedPackages, locks.quickBlockActivePackages,
                locks.scheduleActivePackages, locks.extraExternalLockedPackages, protected
            )
            val preservedCount = (applied - toUnsuspend).size
            val batch = if (isOwner) {
                AppSuspensionManager.applyDpmSuspensionOnly(appContext, toUnsuspend, suspended = false)
            } else {
                DpmSuspensionBatchResult(isDeviceOwner = false)
            }
            val clearedSession = DigitalDetoxSessionState(muteNotificationsEnabled = state.muteNotificationsEnabled)
            DigitalDetoxStore.writeSessionAndApplied(appContext, clearedSession, batch.failedPackages)
            DigitalDetoxStore.cancelExpiryAlarm(appContext)
            DigitalDetoxLauncherHelper.restoreOriginalLauncher(appContext, launchHomeIfOverlayVisible = true)
            DigitalDetoxStore.notifyStateChanged()
            Log.i(TAG, "reconcile[expired]: autoUnsuspended=${batch.succeededPackages.size}, preservedExternal=$preservedCount, failed=${batch.failedPackages.size}")
            return DigitalDetoxActionResult(
                applied = true, session = clearedSession,
                unsuspendedCount = batch.succeededPackages.size, preservedExternalCount = preservedCount,
                failedCount = batch.failedPackages.size,
                message = "Digital Detox ended — auto-unblocked ${batch.succeededPackages.size} app(s)."
            )
        }
    }

    fun recordMutedNotification(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val state = DigitalDetoxStore.readSessionState(appContext)
            if (!DigitalDetoxMath.isActiveAt(state, nowMs) || !state.muteNotificationsEnabled) return
            DigitalDetoxStore.writeSessionState(appContext, state.copy(mutedNotificationCount = (state.mutedNotificationCount + 1).coerceAtLeast(1)))
            DigitalDetoxStore.notifyStateChanged()
        }
    }

    internal fun ensureScheduledDetoxActive(
        context: Context,
        targetEndMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val cappedEndMs = minOf(targetEndMs, nowMs + DigitalDetoxMath.MAX_DURATION_MS)
            val existing = DigitalDetoxStore.readSessionState(appContext)
            if (cappedEndMs <= nowMs) return DigitalDetoxActionResult(false, existing, message = "Scheduled window already ended.")
            if (!AppSuspensionManager.isDeviceOwner(appContext)) return DigitalDetoxActionResult(false, existing, message = "FocusLock is not set as Device Owner.")
            if (DigitalDetoxMath.isActiveAt(existing, nowMs)) {
                val mergedEndMs = maxOf(existing.endTimeMs, cappedEndMs)
                val updated = if (mergedEndMs != existing.endTimeMs) existing.copy(endTimeMs = mergedEndMs) else existing
                if (updated != existing) DigitalDetoxStore.writeSessionState(appContext, updated)
                if (!DigitalDetoxLauncherHelper.isDetoxHomePinActive(appContext)) DigitalDetoxLauncherHelper.reassertTemporaryDetoxLauncher(appContext)
                DigitalDetoxStore.syncExpiryAlarm(appContext, updated.endTimeMs)
                DigitalDetoxStore.notifyStateChanged()
                return DigitalDetoxActionResult(true, updated, message = "Scheduled Digital Detox active.")
            }
            val cfg = DigitalDetoxStore.readConfig(appContext)
            return activateSessionLocked(appContext, nowMs, cappedEndMs, cfg.whitelistPackages, cfg.allowedNotificationPackages, cfg.muteNotificationsEnabled, false)
        }
    }

    private fun activateSessionLocked(
        appContext: Context, nowMs: Long, endMs: Long, whitelist: Set<String>,
        allowedNotifs: Set<String>, muteEnabled: Boolean, saveConfig: Boolean
    ): DigitalDetoxActionResult {
        val locks = DigitalDetoxStore.collectLockSources(appContext)
        val cleanWhitelist = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelist, locks.manualSuspendedPackages, locks.quickBlockActivePackages, locks.scheduleActivePackages
        )
        val nextSession = DigitalDetoxSessionState(true, nowMs, endMs, cleanWhitelist, allowedNotifs, muteEnabled, 0)
        val targets = DigitalDetoxMath.computeDetoxTargetsToSuspend(
            DigitalDetoxStore.collectLaunchableUserPackages(appContext),
            DigitalDetoxStore.collectDynamicProtectedPackages(appContext), cleanWhitelist
        )
        val batch = AppSuspensionManager.applyDpmSuspensionOnly(appContext, targets, suspended = true)
        val applied = LinkedHashSet<String>(DigitalDetoxStore.readAppliedPackages(appContext)).apply { addAll(batch.succeededPackages) }
        if (saveConfig) {
            val prevCfg = DigitalDetoxStore.readConfig(appContext)
            DigitalDetoxStore.writeConfig(appContext, prevCfg.copy(cleanWhitelist, allowedNotifs, muteEnabled))
        }
        DigitalDetoxStore.writeSessionAndApplied(appContext, nextSession, applied)
        DigitalDetoxStore.syncExpiryAlarm(appContext, endMs)
        DigitalDetoxLauncherHelper.activateTemporaryDetoxLauncher(appContext)
        DigitalDetoxStore.notifyStateChanged()
        Log.i(TAG, "activateSession: endMs=$endMs, whitelist=${cleanWhitelist.size}, suspended=${batch.succeededPackages.size}, failed=${batch.failedPackages.size}, mute=$muteEnabled")
        return DigitalDetoxActionResult(true, nextSession, suspendedCount = batch.succeededPackages.size, failedCount = batch.failedPackages.size, message = "Digital Detox active (${batch.succeededPackages.size} apps locked, ${cleanWhitelist.size} whitelisted).")
    }

    internal fun endScheduledDetoxNow(context: Context, nowMs: Long = System.currentTimeMillis()): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val state = DigitalDetoxStore.readSessionState(appContext)
            if (!state.active && DigitalDetoxStore.readAppliedPackages(appContext).isEmpty()) {
                return DigitalDetoxActionResult(false, state, message = "Digital Detox idle")
            }
            DigitalDetoxStore.writeSessionState(appContext, state.copy(active = true, endTimeMs = 1L))
            return reconcile(appContext, nowMs = nowMs)
        }
    }

    fun emergencyClearAll(context: Context): DigitalDetoxActionResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            runCatching { DetoxScheduleReconciler.onEmergencyRecoveryTriggered(appContext) }
            val state = DigitalDetoxStore.readSessionState(appContext)
            DigitalDetoxStore.writeSessionState(appContext, state.copy(active = true, endTimeMs = 1L))
            val result = reconcile(appContext, nowMs = System.currentTimeMillis())
            Log.i(TAG, "emergencyClearAll: unsuspended=${result.unsuspendedCount}, preserved=${result.preservedExternalCount}")
            return result
        }
    }

    fun launchOverlayActivity(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            val intent = Intent(appContext, DigitalDetoxOverlayActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            appContext.startActivity(intent)
        }.onFailure { Log.w(TAG, "Failed launching DigitalDetoxOverlayActivity", it) }
    }
}
