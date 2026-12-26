package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.focuslock.app.domain.QuickBlockEngine
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.QuickBlockReconcilePlan
import com.focuslock.app.domain.QuickBlockSession
import com.focuslock.app.domain.QuickBlockSource
import com.focuslock.app.domain.ScheduleMath
import java.time.ZonedDateTime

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
 * Direct-Boot-safe Quick Block engine & suspension manager.
 *
 * - Persists active [QuickBlockSession] entries and Quick-Block-owned applied packages
 *   in `DeviceProtectedStorage` (`createDeviceProtectedStorageContext()`).
 * - Enforces FocusLock's hard safety denylists (never suspending self, Phone/Settings/SystemUI,
 *   Play Store, `com.google.android.googlequicksearchbox`, active launchers/IMEs/WebView, or
 *   Chrome while `browser_lock` is armed).
 * - Strictly extend-only per profile (capped at [QuickBlockEngine.MAX_DURATION_MS] = 24h; no
 *   forever locks) with reboot-epoch pruning so a reboot never leaves a permanent stuck lock.
 * - Never unsuspends packages still locked by M11A overnight schedules, manual App Vault locks,
 *   `browser_lock`, or `oem_escape_lock`.
 */
object QuickBlockManager {

    const val TAG = "FocusLockQuickBlock"

    private const val DE_PREFS_NAME = "focuslock_quick_block_de"
    private const val DE_KEY_SESSIONS = "active_sessions_v1"
    private const val DE_KEY_APPLIED_PACKAGES = "applied_packages_v1"
    private const val DE_KEY_BOOT_COUNT = "saved_boot_count_v1"

    private val managerLock = Any()

    /**
     * Starts or monotonically extends a Quick Block session for [profileId], persists
     * updated sessions in Direct-Boot storage, and reconciles suspension immediately.
     */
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
            return QuickBlockResult(
                applied = false,
                session = null,
                allowedPackages = emptySet(),
                rejectedPackages = emptySet(),
                reconcileResult = null,
                message = "Profile ID must not be blank"
            )
        }

        synchronized(managerLock) {
            val browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
            val extraProtected = collectExtraProtectedPackages(appContext)
            val (allowedPackages, rejectedPackages) = QuickBlockReconcileMath.filterAllowedPackages(
                requestedPackages = packages,
                extraProtectedPackages = extraProtected,
                browserLockArmed = browserLockArmed
            )

            if (allowedPackages.isEmpty()) {
                Log.w(
                    TAG,
                    "startOrExtend: no allowed packages (rejected=${rejectedPackages.size})"
                )
                return QuickBlockResult(
                    applied = false,
                    session = null,
                    allowedPackages = emptySet(),
                    rejectedPackages = rejectedPackages,
                    reconcileResult = null,
                    message = "No eligible packages to Quick Block"
                )
            }

            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                Log.w(
                    TAG,
                    "startOrExtend: skipped (not Device Owner; allowed=${allowedPackages.size}, rejected=${rejectedPackages.size})"
                )
                return QuickBlockResult(
                    applied = false,
                    session = null,
                    allowedPackages = allowedPackages,
                    rejectedPackages = rejectedPackages,
                    reconcileResult = null,
                    message = "FocusLock is not set as Device Owner"
                )
            }

            val nowElapsedMs = SystemClock.elapsedRealtime()
            val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            val stored = readStateLocked(appContext)
            val (activeSessions, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(
                sessions = stored.sessions,
                nowElapsedMs = nowElapsedMs,
                savedBootCount = stored.savedBootCount,
                currentBootCount = currentBootCount
            )

            val existing = activeSessions.firstOrNull {
                it.profileId.trim() == normalizedProfileId
            }
            val updatedSession = QuickBlockEngine.startOrExtend(
                existing = existing,
                profileId = normalizedProfileId,
                packages = allowedPackages,
                nowElapsedMs = nowElapsedMs,
                requestedDurationMs = durationMs,
                source = source
            )
            val mergedSessions = QuickBlockReconcileMath.upsertSession(activeSessions, updatedSession)
            writeSessionsAndBootCountLocked(appContext, mergedSessions, currentBootCount)

            val reconcileResult = reconcileLocked(
                appContext = appContext,
                reason = "startOrExtend",
                nowElapsedMs = nowElapsedMs,
                currentBootCount = currentBootCount,
                browserLockArmed = browserLockArmed,
                extraProtected = extraProtected
            )

            val applied = reconcileResult.suspendedCount > 0 ||
                reconcileResult.activePackages.isNotEmpty()
            Log.i(
                TAG,
                "startOrExtend: applied=$applied, sessions=${reconcileResult.activeSessionCount}, " +
                    "allowed=${allowedPackages.size}, rejected=${rejectedPackages.size}, " +
                    "suspended=${reconcileResult.suspendedCount}, failed=${reconcileResult.failedCount}"
            )
            return QuickBlockResult(
                applied = applied,
                session = updatedSession,
                allowedPackages = allowedPackages,
                rejectedPackages = rejectedPackages,
                reconcileResult = reconcileResult,
                message = if (reconcileResult.failedCount == 0) {
                    "Quick Block active"
                } else {
                    "Quick Block active with ${reconcileResult.failedCount} package suspension error(s)"
                }
            )
        }
    }

    /**
     * Prunes expired/pre-reboot sessions and reconciles Device Owner package suspension
     * without clobbering M11A schedules, App Vault locks, `browser_lock`, or `oem_escape_lock`.
     */
    fun reconcileActiveQuickBlocks(context: Context): ReconcileResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            return reconcileLocked(
                appContext = appContext,
                reason = "reconcile",
                nowElapsedMs = SystemClock.elapsedRealtime(),
                currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext),
                browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext),
                extraProtected = collectExtraProtectedPackages(appContext)
            )
        }
    }

    /**
     * Read-only snapshot of currently active Quick Block sessions (post-reboot/expiry pruning).
     */
    fun getActiveSessions(context: Context): List<QuickBlockSession> {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val stored = readStateLocked(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(
                sessions = stored.sessions,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                savedBootCount = stored.savedBootCount,
                currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            )
            return active
        }
    }

    /**
     * Read-only snapshot of currently active Quick Block packages (post-reboot/expiry pruning).
     */
    fun getActivePackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val stored = readStateLocked(appContext)
            val (active, _) = QuickBlockReconcileMath.pruneForBootAndExpiry(
                sessions = stored.sessions,
                nowElapsedMs = nowElapsedMs,
                savedBootCount = stored.savedBootCount,
                currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            )
            return QuickBlockEngine.activePackages(active, nowElapsedMs)
        }
    }

    /**
     * Emergency Recovery teardown hook: clears all persisted Quick Block sessions and
     * unsuspends Quick-Block-owned packages while preserving any externally locked packages.
     */
    fun emergencyClearAll(context: Context): ReconcileResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val stored = readStateLocked(appContext)
            val clearedPackages = LinkedHashSet<String>(stored.appliedPackages)
            for (session in stored.sessions) {
                clearedPackages.addAll(session.packages)
            }
            val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
            writeStateLocked(
                appContext = appContext,
                sessions = emptyList(),
                appliedPackages = clearedPackages,
                bootCount = currentBootCount
            )
            val result = reconcileLocked(
                appContext = appContext,
                reason = "emergencyClearAll",
                nowElapsedMs = SystemClock.elapsedRealtime(),
                currentBootCount = currentBootCount,
                browserLockArmed = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext),
                extraProtected = collectExtraProtectedPackages(appContext)
            )
            Log.i(
                TAG,
                "emergencyClearAll: clearedSessions=${stored.sessions.size}, " +
                    "unsuspended=${result.unsuspendedCount}, preservedExternal=${result.preservedExternalCount}, " +
                    "failed=${result.failedCount}"
            )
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
        val stored = readStateLocked(appContext)
        val externallyLocked = collectExternallyLockedPackages(appContext, browserLockArmed)
        val plan: QuickBlockReconcilePlan = QuickBlockReconcileMath.computeReconcilePlan(
            storedSessions = stored.sessions,
            previouslyAppliedPackages = stored.appliedPackages,
            externallyLockedPackages = externallyLocked,
            extraProtectedPackages = extraProtected,
            browserLockArmed = browserLockArmed,
            nowElapsedMs = nowElapsedMs,
            savedBootCount = stored.savedBootCount,
            currentBootCount = currentBootCount
        )

        val isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
        if (!isDeviceOwner) {
            if (plan.prunedSessionCount > 0 || plan.rebootEpochReset) {
                writeSessionsAndBootCountLocked(appContext, plan.activeSessions, currentBootCount)
            }
            Log.w(
                TAG,
                "reconcile[$reason]: not Device Owner (sessions=${plan.activeSessions.size}, " +
                    "pruned=${plan.prunedSessionCount}, rebootReset=${plan.rebootEpochReset})"
            )
            return ReconcileResult(
                activeSessionCount = plan.activeSessions.size,
                prunedSessionCount = plan.prunedSessionCount,
                rebootEpochReset = plan.rebootEpochReset,
                activePackages = plan.activePackages,
                suspendedCount = 0,
                unsuspendedCount = 0,
                preservedExternalCount = plan.preservedExternalPackages.size,
                skippedProtectedCount = plan.skippedProtectedPackages.size,
                failedCount = 0,
                isDeviceOwner = false
            )
        }

        val successfullySuspended = LinkedHashSet<String>()
        val successfullyUnsuspended = LinkedHashSet<String>()
        var failedCount = 0

        for (pkg in plan.packagesToSuspend) {
            val res = AppSuspensionManager.setPackageSuspended(
                context = appContext,
                packageName = pkg,
                suspend = true
            )
            if (res.isSuccess) {
                successfullySuspended.add(pkg)
            } else {
                failedCount++
            }
        }

        for (pkg in plan.packagesToUnsuspend) {
            val res = AppSuspensionManager.setPackageSuspended(
                context = appContext,
                packageName = pkg,
                suspend = false
            )
            if (res.isSuccess) {
                successfullyUnsuspended.add(pkg)
            } else {
                failedCount++
            }
        }

        val nextApplied = QuickBlockReconcileMath.computeNextAppliedPackages(
            previouslyAppliedPackages = stored.appliedPackages,
            activePackages = plan.activePackages,
            successfullySuspended = successfullySuspended,
            toUnsuspend = plan.packagesToUnsuspend,
            successfullyUnsuspended = successfullyUnsuspended
        )

        val effectiveBootCount = if (plan.activeSessions.isEmpty()) {
            QuickBlockReconcileMath.BOOT_COUNT_UNSET
        } else {
            currentBootCount
        }
        writeStateLocked(
            appContext = appContext,
            sessions = plan.activeSessions,
            appliedPackages = nextApplied,
            bootCount = effectiveBootCount
        )

        Log.i(
            TAG,
            "reconcile[$reason]: sessions=${plan.activeSessions.size}, pruned=${plan.prunedSessionCount}, " +
                "rebootReset=${plan.rebootEpochReset}, suspended=${successfullySuspended.size}, " +
                "unsuspended=${successfullyUnsuspended.size}, preservedExternal=${plan.preservedExternalPackages.size}, " +
                "skippedProtected=${plan.skippedProtectedPackages.size}, failed=$failedCount"
        )

        return ReconcileResult(
            activeSessionCount = plan.activeSessions.size,
            prunedSessionCount = plan.prunedSessionCount,
            rebootEpochReset = plan.rebootEpochReset,
            activePackages = plan.activePackages,
            suspendedCount = successfullySuspended.size,
            unsuspendedCount = successfullyUnsuspended.size,
            preservedExternalCount = plan.preservedExternalPackages.size,
            skippedProtectedCount = plan.skippedProtectedPackages.size,
            failedCount = failedCount,
            isDeviceOwner = true
        )
    }

    private fun collectExtraProtectedPackages(appContext: Context): Set<String> {
        val protected = HashSet<String>()
        protected.add(appContext.packageName)
        runCatching {
            protected.addAll(AppSuspensionManager.getProtectedFromFreezePackages(appContext))
        }
        return protected
    }

    private fun collectExternallyLockedPackages(
        appContext: Context,
        browserLockArmed: Boolean
    ): Set<String> {
        val locked = HashSet<String>()

        // Manual App Vault suspend & freeze locks
        locked.addAll(WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext))
        locked.addAll(WatchdogPreferences.getHiddenPackagesDirectBoot(appContext))

        // M11A overnight schedules (protect if either already applied OR currently in an active window)
        val scheduleApplied = WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)
        val scheduleWindowActive = runCatching {
            val rules = WatchdogPreferences.getScheduleRulesDirectBoot(appContext)
            ScheduleMath.isAnyRuleActiveAt(rules, ZonedDateTime.now())
        }.getOrDefault(false)
        if (scheduleApplied || scheduleWindowActive) {
            locked.addAll(WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext))
        }

        // Browser lock ownership
        if (browserLockArmed) {
            locked.add(QuickBlockReconcileMath.CHROME_PACKAGE)
            locked.addAll(WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext))
        }

        // OEM Escape lock ownership
        if (WatchdogPreferences.isOemEscapeLockEnabledDirectBoot(appContext)) {
            locked.addAll(WatchdogPreferences.getOemEscapeHiddenPackagesDirectBoot(appContext))
            locked.addAll(WatchdogPreferences.getOemEscapeSelectedPackagesDirectBoot(appContext))
        }

        // M18C Dark-Room 15m suspension ownership
        locked.addAll(DarkRoomEnforcementHelper.getActiveSuspendedPackages(appContext))

        return locked
    }

    private data class StoredQuickBlockState(
        val sessions: List<QuickBlockSession>,
        val appliedPackages: Set<String>,
        val savedBootCount: Int
    )

    private fun getDeviceProtectedPrefs(appContext: Context) =
        appContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    private fun readStateLocked(appContext: Context): StoredQuickBlockState {
        val prefs = getDeviceProtectedPrefs(appContext)
        val rawSessions = prefs.getString(DE_KEY_SESSIONS, null)
        val sessions = QuickBlockEngine.decodeSessions(rawSessions)
        val applied = prefs.getStringSet(DE_KEY_APPLIED_PACKAGES, emptySet())
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        val savedBootCount = prefs.getInt(DE_KEY_BOOT_COUNT, QuickBlockReconcileMath.BOOT_COUNT_UNSET)
        return StoredQuickBlockState(
            sessions = sessions,
            appliedPackages = applied,
            savedBootCount = savedBootCount
        )
    }

    private fun writeSessionsAndBootCountLocked(
        appContext: Context,
        sessions: List<QuickBlockSession>,
        bootCount: Int
    ): Boolean {
        val encoded = QuickBlockEngine.encodeSessions(sessions)
        val committed = getDeviceProtectedPrefs(appContext).edit()
            .putString(DE_KEY_SESSIONS, encoded)
            .putInt(DE_KEY_BOOT_COUNT, bootCount)
            .commit()
        if (!committed) {
            Log.e(TAG, "Failed to commit Quick Block sessions to Direct-Boot storage")
        }
        return committed
    }

    private fun writeStateLocked(
        appContext: Context,
        sessions: List<QuickBlockSession>,
        appliedPackages: Set<String>,
        bootCount: Int
    ): Boolean {
        val encoded = QuickBlockEngine.encodeSessions(sessions)
        val committed = getDeviceProtectedPrefs(appContext).edit()
            .putString(DE_KEY_SESSIONS, encoded)
            .putStringSet(DE_KEY_APPLIED_PACKAGES, HashSet(appliedPackages))
            .putInt(DE_KEY_BOOT_COUNT, bootCount)
            .commit()
        if (!committed) {
            Log.e(TAG, "Failed to commit Quick Block state to Direct-Boot storage")
        }
        return committed
    }
}
