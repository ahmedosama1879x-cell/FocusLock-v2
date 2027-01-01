package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.domain.QuickBlockPerAppMath
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.QuickBlockReconcilePlan
import com.focuslock.app.domain.QuickBlockSession
import com.focuslock.app.domain.QuickBlockSource
import kotlinx.coroutines.flow.StateFlow

data class QuickBlockResult(
    val applied: Boolean,
    val session: QuickBlockSession?,
    val allowedPackages: Set<String>,
    val rejectedPackages: Set<String>,
    val reconcileResult: ReconcileResult?,
    val message: String
)

data class ReconcileResult(
    val activeSessionCount: Int,
    val prunedSessionCount: Int,
    val rebootEpochReset: Boolean,
    val activePackages: Set<String>,
    val suspendedCount: Int,
    val unsuspendedCount: Int,
    val preservedExternalCount: Int,
    val skippedProtectedCount: Int,
    val failedCount: Int,
    val isDeviceOwner: Boolean
)

/**
 * Direct-Boot-safe per-app Quick Block engine & suspension manager with automatic `AlarmManager` expiry.
 *
 * - Each blocked app owns an independent expiry timestamp (`endsAtElapsedMs`).
 * - Supports upward-only per-app merges (`startOrExtendQuickBlock`, `activateExternalQuickBlock`),
 *   per-app additive extend (`extendPackageQuickBlock`), and global additive extend (`extendActiveQuickBlock`),
 *   all capped at 24h (zero FOREVER) and auto-unblocking staggered expiries cleanly.
 */
object QuickBlockManager {

    const val TAG = "FocusLockQuickBlock"
    const val ACTION_QUICK_BLOCK_EXPIRE = "com.focuslock.app.action.QUICK_BLOCK_EXPIRE"
    const val DARK_ROOM_QUICK_BLOCK_PROFILE_ID = "dark_room_quick_block"
    const val MANUAL_QUICK_BLOCK_PROFILE_ID = "manual_quick_block"

    val stateVersion: StateFlow<Long>
        get() = QuickBlockStorageAlarmHelper.stateVersion

    private val managerLock = Any()

    /** Starts or upward-only ratchets independent per-app Quick Block timers for [packages]. */
    fun startOrExtendQuickBlock(
        context: Context,
        profileId: String,
        packages: Set<String>,
        durationMs: Long,
        source: QuickBlockSource
    ): QuickBlockResult {
        val appContext = context.applicationContext
        val normalizedProfileId = profileId.trim()
        if (normalizedProfileId.isEmpty()) {
            Log.w(TAG, "startOrExtend: rejected blank profileId")
            return QuickBlockResult(false, null, emptySet(), emptySet(), null, "Profile ID must not be blank")
        }
        synchronized(managerLock) {
            val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
            val extraProtected = QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext)
            val (allowed, rejected) = QuickBlockReconcileMath.filterAllowedPackages(packages, extraProtected, browserLockArmed)
            if (allowed.isEmpty()) {
                return QuickBlockResult(false, null, emptySet(), rejected, null, "No eligible packages to Quick Block")
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return QuickBlockResult(false, null, allowed, rejected, null, "FocusLock is not set as Device Owner")
            }
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(stored.sessions, nowElapsedMs, stored.savedBootCount, bootCount)
            val merged = QuickBlockPerAppMath.startOrMergePerAppSessions(active, normalizedProfileId, allowed, nowElapsedMs, durationMs, source)
            val updated = merged.lastOrNull { it.packages.any { p -> p in allowed } } ?: merged.firstOrNull()
            QuickBlockStorageAlarmHelper.writeSessionsAndBootCount(appContext, merged, bootCount)
            val rec = reconcileLocked(appContext, "startOrExtend", nowElapsedMs, bootCount, browserLockArmed, extraProtected)
            val applied = rec.suspendedCount > 0 || rec.activePackages.isNotEmpty()
            return QuickBlockResult(
                applied, updated, allowed, rejected, rec,
                if (rec.failedCount == 0) "Quick Block active" else "Quick Block active with ${rec.failedCount} package suspension error(s)"
            )
        }
    }

    /**
     * Upward-only external per-app entry point (used by Dark-Room Guard 15m enforcement):
     * - New packages start at `nowMs + durationMs`; already-blocked packages ratchet upward only via
     *   `max(existingEndMs, nowMs + durationMs)` without modifying any other package's timer.
     */
    fun activateExternalQuickBlock(
        context: Context,
        packages: Set<String>,
        durationMs: Long = DarkRoomGuardMath.ENFORCED_SUSPEND_DURATION_MS,
        source: String = "DARK_ROOM"
    ): QuickBlockResult {
        val appContext = context.applicationContext
        val qbSource = QuickBlockStorageAlarmHelper.parseExternalSource(source)
        val profileId = if (qbSource == QuickBlockSource.DARK_ROOM_GUARD) DARK_ROOM_QUICK_BLOCK_PROFILE_ID else MANUAL_QUICK_BLOCK_PROFILE_ID
        synchronized(managerLock) {
            val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
            val extraProtected = QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext, includeDarkRoomBenign = qbSource == QuickBlockSource.DARK_ROOM_GUARD)
            val (rawAllowed, rawRejected) = QuickBlockReconcileMath.filterAllowedPackages(packages, extraProtected, browserLockArmed)
            val allowed = rawAllowed.filterTo(LinkedHashSet()) { !it.startsWith("com.sec.android.") }
            val rejected = rawRejected + (rawAllowed - allowed)
            if (allowed.isEmpty()) {
                Log.i(TAG, "activateExternal[$source]: no eligible packages (rejected=${rejected.size})")
                return QuickBlockResult(false, null, emptySet(), rejected, null, "No eligible packages to Quick Block")
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                Log.w(TAG, "activateExternal[$source]: skipped (not Device Owner)")
                return QuickBlockResult(false, null, allowed, rejected, null, "FocusLock is not set as Device Owner")
            }
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(stored.sessions, nowElapsedMs, stored.savedBootCount, bootCount)
            val merged = QuickBlockPerAppMath.startOrMergePerAppSessions(active, profileId, allowed, nowElapsedMs, durationMs, qbSource)
            QuickBlockStorageAlarmHelper.writeSessionsAndBootCount(appContext, merged, bootCount)
            val rec = reconcileLocked(appContext, "external_$source", nowElapsedMs, bootCount, browserLockArmed, extraProtected)
            val updated = merged.lastOrNull { it.packages.any { p -> p in allowed } } ?: merged.firstOrNull()
            val applied = rec.suspendedCount > 0 || rec.activePackages.isNotEmpty()
            Log.i(TAG, "activateExternal[$source]: applied=$applied, activePkgs=${rec.activePackages.size}, nextExpiry=${merged.minOfOrNull { it.endsAtElapsedMs } ?: 0L}")
            return QuickBlockResult(
                applied, updated, allowed, rejected, rec,
                if (rec.failedCount == 0) "Quick Block active ($source)" else "Quick Block active with ${rec.failedCount} error(s)"
            )
        }
    }

    /**
     * Per-app additive extend: adds [addedDurationMs] strictly onto [packageName]'s individual
     * `endsAtElapsedMs` (clamped at `nowMs + 24h`) without altering any other blocked app's timer.
     */
    fun extendPackageQuickBlock(
        context: Context,
        packageName: String,
        addedDurationMs: Long,
        source: QuickBlockSource = QuickBlockSource.MANUAL
    ): QuickBlockResult {
        val appContext = context.applicationContext
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            return QuickBlockResult(false, null, emptySet(), emptySet(), null, "Package name must not be blank")
        }
        synchronized(managerLock) {
            val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
            val extraProtected = QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext)
            val (allowed, rejected) = QuickBlockReconcileMath.filterAllowedPackages(setOf(pkg), extraProtected, browserLockArmed)
            if (allowed.isEmpty()) {
                return QuickBlockResult(false, null, emptySet(), rejected, null, "Package is protected from Quick Block")
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return QuickBlockResult(false, null, allowed, rejected, null, "FocusLock is not set as Device Owner")
            }
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(stored.sessions, nowElapsedMs, stored.savedBootCount, bootCount)
            val extended = QuickBlockPerAppMath.extendPackageInSessions(active, pkg, nowElapsedMs, addedDurationMs, MANUAL_QUICK_BLOCK_PROFILE_ID, source)
            val updated = extended.firstOrNull { pkg in it.packages }
            QuickBlockStorageAlarmHelper.writeSessionsAndBootCount(appContext, extended, bootCount)
            val rec = reconcileLocked(appContext, "extendPackage", nowElapsedMs, bootCount, browserLockArmed, extraProtected)
            val applied = rec.suspendedCount > 0 || rec.activePackages.isNotEmpty()
            Log.i(TAG, "extendPackage[$pkg]: applied=$applied, endsAt=${updated?.endsAtElapsedMs ?: 0L}")
            return QuickBlockResult(
                applied, updated, allowed, rejected, rec,
                if (rec.failedCount == 0) "Extended +${CooldownManager.formatDurationShort(addedDurationMs)}"
                else "Extended with ${rec.failedCount} error(s)"
            )
        }
    }

    /**
     * Global additive extension: adds [addedDurationMs] independently onto each active package's own
     * `endsAtElapsedMs` (clamped at `nowMs + 24h`) and starts any [additionalPackages] at `nowMs + addedDurationMs`.
     */
    fun extendActiveQuickBlock(
        context: Context,
        addedDurationMs: Long,
        additionalPackages: Set<String> = emptySet(),
        profileId: String = MANUAL_QUICK_BLOCK_PROFILE_ID,
        source: QuickBlockSource = QuickBlockSource.MANUAL
    ): QuickBlockResult {
        val appContext = context.applicationContext
        val normalizedProfileId = profileId.trim().ifEmpty { MANUAL_QUICK_BLOCK_PROFILE_ID }
        synchronized(managerLock) {
            val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
            val extraProtected = QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext)
            val (allowedAdd, rejectedAdd) = QuickBlockReconcileMath.filterAllowedPackages(additionalPackages, extraProtected, browserLockArmed)
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return QuickBlockResult(false, null, allowedAdd, rejectedAdd, null, "FocusLock is not set as Device Owner")
            }
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(stored.sessions, nowElapsedMs, stored.savedBootCount, bootCount)
            if (active.isEmpty() && allowedAdd.isEmpty()) {
                return QuickBlockResult(false, null, emptySet(), rejectedAdd, null, "Select at least 1 eligible app to activate Quick Block")
            }
            val extended = QuickBlockPerAppMath.extendAllPerAppSessions(active, normalizedProfileId, allowedAdd, nowElapsedMs, addedDurationMs, source)
            val updated = extended.maxByOrNull { it.endsAtElapsedMs }
            QuickBlockStorageAlarmHelper.writeSessionsAndBootCount(appContext, extended, bootCount)
            val rec = reconcileLocked(appContext, "extendAdditive", nowElapsedMs, bootCount, browserLockArmed, extraProtected)
            val applied = rec.suspendedCount > 0 || rec.activePackages.isNotEmpty()
            Log.i(TAG, "extendAdditive: applied=$applied, activePkgs=${rec.activePackages.size}, nextExpiry=${extended.minOfOrNull { it.endsAtElapsedMs } ?: 0L}")
            return QuickBlockResult(
                applied, updated, rec.activePackages, rejectedAdd, rec,
                if (rec.failedCount == 0) "Extended all (+${CooldownManager.formatDurationShort(addedDurationMs)})"
                else "Extended Quick Block with ${rec.failedCount} error(s)"
            )
        }
    }

    /** Prunes expired/pre-reboot sessions and reconciles DPM package suspension + earliest expiry alarm. */
    fun reconcileActiveQuickBlocks(context: Context): ReconcileResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            return reconcileLocked(
                appContext, "reconcile", SystemClock.elapsedRealtime(),
                WatchdogPreferences.getCurrentBootCount(appContext),
                WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext),
                QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext)
            )
        }
    }

    fun getActiveSessions(context: Context): List<QuickBlockSession> {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val active = QuickBlockReconcileMath.pruneForBootAndExpiry(
                stored.sessions, SystemClock.elapsedRealtime(), stored.savedBootCount, WatchdogPreferences.getCurrentBootCount(appContext)
            ).first
            return QuickBlockPerAppMath.toPerPackageSessions(active)
        }
    }

    fun getActivePackageEndTimes(context: Context): Map<String, Long> {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val active = QuickBlockReconcileMath.pruneForBootAndExpiry(
                stored.sessions, nowElapsedMs, stored.savedBootCount, WatchdogPreferences.getCurrentBootCount(appContext)
            ).first
            return QuickBlockPerAppMath.extractPackageEndTimes(active, nowElapsedMs)
        }
    }

    fun getActivePackages(context: Context): Set<String> = getActivePackageEndTimes(context).keys

    fun getAppliedPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            return QuickBlockStorageAlarmHelper.readState(appContext).appliedPackages
        }
    }

    /** Emergency Recovery teardown hook: clears all Quick Block sessions, cancels alarm, and unsuspends owned packages. */
    fun emergencyClearAll(context: Context): ReconcileResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val stored = QuickBlockStorageAlarmHelper.readState(appContext)
            val clearedPackages = LinkedHashSet<String>(stored.appliedPackages)
            for (session in stored.sessions) clearedPackages.addAll(session.packages)
            val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            QuickBlockStorageAlarmHelper.writeState(appContext, emptyList(), clearedPackages, bootCount)
            QuickBlockStorageAlarmHelper.cancelExpiryAlarm(appContext)
            val result = reconcileLocked(
                appContext, "emergencyClearAll", SystemClock.elapsedRealtime(), bootCount,
                WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext), QuickBlockStorageAlarmHelper.collectExtraProtectedPackages(appContext)
            )
            Log.i(TAG, "emergencyClearAll: cleared=${stored.sessions.size}, unsuspended=${result.unsuspendedCount}, preserved=${result.preservedExternalCount}")
            return result
        }
    }

    private fun reconcileLocked(
        appContext: Context,
        reason: String,
        nowElapsedMs: Long,
        currentBootCount: Int,
        browserLockArmed: Boolean,
        extraProtected: Set<String>
    ): ReconcileResult {
        val stored = QuickBlockStorageAlarmHelper.readState(appContext)
        val externalLockReasons = QuickBlockStorageAlarmHelper.collectExternalLockReasons(appContext, browserLockArmed)
        val plan: QuickBlockReconcilePlan = QuickBlockReconcileMath.computeReconcilePlan(
            stored.sessions, stored.appliedPackages, externalLockReasons.keys, extraProtected,
            browserLockArmed, nowElapsedMs, stored.savedBootCount, currentBootCount
        )

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            if (plan.prunedSessionCount > 0 || plan.rebootEpochReset) {
                QuickBlockStorageAlarmHelper.writeSessionsAndBootCount(appContext, plan.activeSessions, currentBootCount)
            }
            QuickBlockStorageAlarmHelper.syncExpiryAlarm(appContext, plan.activeSessions)
            QuickBlockStorageAlarmHelper.notifyStateChanged()
            return ReconcileResult(
                plan.activeSessions.size, plan.prunedSessionCount, plan.rebootEpochReset, plan.activePackages,
                0, 0, plan.preservedExternalPackages.size, plan.skippedProtectedPackages.size, 0, false
            )
        }

        val suspendBatch = AppSuspensionManager.applyDpmSuspensionOnly(appContext, plan.packagesToSuspend, suspended = true)
        val unsuspendBatch = AppSuspensionManager.applyDpmSuspensionOnly(appContext, plan.packagesToUnsuspend, suspended = false)
        val suspended = suspendBatch.succeededPackages
        val unsuspended = unsuspendBatch.succeededPackages
        val failedCount = suspendBatch.failedPackages.size + unsuspendBatch.failedPackages.size

        val nextApplied = QuickBlockReconcileMath.computeNextAppliedPackages(
            stored.appliedPackages, plan.activePackages, suspended, plan.packagesToUnsuspend, unsuspended
        )
        val effectiveBootCount = if (plan.activeSessions.isEmpty()) QuickBlockReconcileMath.BOOT_COUNT_UNSET else currentBootCount
        QuickBlockStorageAlarmHelper.writeState(appContext, plan.activeSessions, nextApplied, effectiveBootCount)
        QuickBlockStorageAlarmHelper.syncExpiryAlarm(appContext, plan.activeSessions)
        QuickBlockStorageAlarmHelper.notifyStateChanged()

        Log.i(TAG, "reconcile[$reason]: sessions=${plan.activeSessions.size}, pruned=${plan.prunedSessionCount}, suspended=${suspended.size}, unsuspended=${unsuspended.size}, preserved=${plan.preservedExternalPackages.size}, failed=$failedCount")
        if (plan.prunedSessionCount > 0 || plan.rebootEpochReset || unsuspended.isNotEmpty() || plan.preservedExternalPackages.isNotEmpty() || unsuspendBatch.failedPackages.isNotEmpty()) {
            val keptSummary = plan.preservedExternalPackages.sorted().joinToString(", ") { pkg ->
                "$pkg(${externalLockReasons[pkg]?.sorted()?.joinToString("+") ?: "external"})"
            }
            Log.i(TAG, "expiry[$reason]: autoUnsuspended=${unsuspended.sorted()}, keptSuspended=[$keptSummary], failedUnsuspend=${unsuspendBatch.failedPackages.sorted()}")
        }
        return ReconcileResult(
            plan.activeSessions.size, plan.prunedSessionCount, plan.rebootEpochReset, plan.activePackages,
            suspended.size, unsuspended.size, plan.preservedExternalPackages.size,
            plan.skippedProtectedPackages.size + suspendBatch.skippedProtectedPackages.size, failedCount, true
        )
    }
}
