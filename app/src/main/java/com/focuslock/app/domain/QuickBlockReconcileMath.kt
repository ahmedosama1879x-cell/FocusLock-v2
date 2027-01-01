package com.focuslock.app.domain

/**
 * Pure reconciliation plan computed from stored Quick Block sessions, previously
 * Quick-Block-suspended packages, and external FocusLock ownership sets.
 */
data class QuickBlockReconcilePlan(
    val activeSessions: List<QuickBlockSession>,
    val prunedSessionCount: Int,
    val rebootEpochReset: Boolean,
    val activePackages: Set<String>,
    val packagesToSuspend: Set<String>,
    val packagesToUnsuspend: Set<String>,
    val preservedExternalPackages: Set<String>,
    val skippedProtectedPackages: Set<String>
)

/**
 * Pure JVM safety filtering, reboot-epoch pruning, and non-clobbering suspension
 * reconciliation math for Quick Block (no `android.*` dependencies).
 */
object QuickBlockReconcileMath {

    const val CHROME_PACKAGE = "com.android.chrome"
    const val BOOT_COUNT_UNSET = -1

    /**
     * Static hard denylist mirroring FocusLock's protected system/admin/OEM-escape
     * invariants. Quick Block must NEVER suspend or unsuspend these packages.
     *
     * Note: [CHROME_PACKAGE] is intentionally excluded here so
     * [QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE] can Quick-Block Chrome when
     * `browser_lock` is NOT armed; whenever `browserLockArmed == true`,
     * [CHROME_PACKAGE] is dynamically protected to preserve `browser_lock` ownership.
     */
    val HARD_DENYLIST: Set<String> = setOf(
        "android",
        "com.focuslock.app",
        "com.android.systemui",
        "com.android.settings",
        "com.google.android.gms",
        "com.android.vending",
        "com.google.android.googlequicksearchbox",
        "com.google.android.webview",
        "com.android.webview",
        "com.samsung.android.lool",
        "com.sec.android.app.launcher",
        "com.sec.android.emergencylauncher",
        "com.focus.launcher",
        "com.samsung.android.honeyboard",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.emergency",
        "com.samsung.android.emergency",
        "com.android.shell",
        "com.android.keychain",
        "com.android.bluetooth",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.android.providers.settings",
        "com.android.providers.telephony",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.externalstorage",
        "com.android.documentsui",
        "com.google.android.documentsui"
    )

    /**
     * Splits [requestedPackages] into `(allowed, rejected)` after trimming blanks and
     * enforcing [HARD_DENYLIST], [extraProtectedPackages], and `browser_lock` Chrome ownership.
     */
    fun filterAllowedPackages(
        requestedPackages: Set<String>,
        extraProtectedPackages: Set<String> = emptySet(),
        browserLockArmed: Boolean = false
    ): Pair<Set<String>, Set<String>> {
        val protected = buildProtectedSet(extraProtectedPackages, browserLockArmed)
        val allowed = LinkedHashSet<String>()
        val rejected = LinkedHashSet<String>()
        for (raw in requestedPackages) {
            val pkg = raw.trim()
            if (pkg.isEmpty()) continue
            if (protected.contains(pkg)) {
                rejected.add(pkg)
            } else {
                allowed.add(pkg)
            }
        }
        return allowed to rejected
    }

    /**
     * Prunes expired and stale pre-reboot sessions so a device reboot can never leave
     * a permanent stuck Quick Block lock.
     *
     * Reboot detection fires if:
     * 1. Both [savedBootCount] and [currentBootCount] are valid (`>= 0`) and differ, OR
     * 2. Any stored session has `nowElapsedMs < session.startedAtElapsedMs` (monotonic clock reset).
     *
     * Returns `(activeSessions, rebootEpochReset)`.
     */
    fun pruneForBootAndExpiry(
        sessions: List<QuickBlockSession>,
        nowElapsedMs: Long,
        savedBootCount: Int = BOOT_COUNT_UNSET,
        currentBootCount: Int = BOOT_COUNT_UNSET
    ): Pair<List<QuickBlockSession>, Boolean> {
        if (sessions.isEmpty()) return emptyList<QuickBlockSession>() to false

        if (savedBootCount >= 0 && currentBootCount >= 0 && currentBootCount != savedBootCount) {
            return emptyList<QuickBlockSession>() to true
        }

        val clockRegressed = nowElapsedMs < 0L || sessions.any {
            it.startedAtElapsedMs >= 0L && nowElapsedMs < it.startedAtElapsedMs
        }
        val active = QuickBlockEngine.pruneExpired(sessions, nowElapsedMs)
        return active to clockRegressed
    }

    /**
     * Replaces any existing session with the same normalized `profileId` or appends
     * [updatedSession] while preserving all other active profiles.
     */
    fun upsertSession(
        existingSessions: List<QuickBlockSession>,
        updatedSession: QuickBlockSession
    ): List<QuickBlockSession> {
        val targetId = updatedSession.profileId.trim()
        val result = ArrayList<QuickBlockSession>(existingSessions.size + 1)
        var replaced = false
        for (session in existingSessions) {
            if (session.profileId.trim() == targetId) {
                if (!replaced) {
                    result.add(updatedSession)
                    replaced = true
                }
            } else {
                result.add(session)
            }
        }
        if (!replaced) {
            result.add(updatedSession)
        }
        return result
    }

    /**
     * Computes packages that should be suspended for the active Quick Block sessions,
     * excluding any protected/denylisted package.
     */
    fun computePackagesToSuspend(
        activePackages: Set<String>,
        extraProtectedPackages: Set<String> = emptySet(),
        browserLockArmed: Boolean = false
    ): Set<String> = filterAllowedPackages(
        requestedPackages = activePackages,
        extraProtectedPackages = extraProtectedPackages,
        browserLockArmed = browserLockArmed
    ).first

    /**
     * Computes packages that Quick Block should unsuspend now because they are no longer
     * covered by any active Quick Block session, while NEVER unsuspending packages still
     * owned by M11A overnight schedules, manual App Vault locks, `browser_lock`, or
     * protected system denylists.
     */
    fun computePackagesToUnsuspend(
        previouslyAppliedPackages: Set<String>,
        expiredOrClearedSessionPackages: Set<String>,
        activePackages: Set<String>,
        externallyLockedPackages: Set<String>,
        extraProtectedPackages: Set<String> = emptySet(),
        browserLockArmed: Boolean = false
    ): Set<String> {
        val protected = buildProtectedSet(extraProtectedPackages, browserLockArmed)
        val normalizedActive = normalizeSet(activePackages)
        val normalizedExternal = normalizeSet(externallyLockedPackages)
        val candidates = (normalizeSet(previouslyAppliedPackages) + normalizeSet(expiredOrClearedSessionPackages)) -
            normalizedActive

        val result = LinkedHashSet<String>()
        for (pkg in candidates) {
            if (!normalizedExternal.contains(pkg) && !protected.contains(pkg)) {
                result.add(pkg)
            }
        }
        return result
    }

    /**
     * Computes the full deterministic reconciliation plan in one pure pass.
     */
    fun computeReconcilePlan(
        storedSessions: List<QuickBlockSession>,
        previouslyAppliedPackages: Set<String>,
        externallyLockedPackages: Set<String>,
        extraProtectedPackages: Set<String> = emptySet(),
        browserLockArmed: Boolean = false,
        nowElapsedMs: Long,
        savedBootCount: Int = BOOT_COUNT_UNSET,
        currentBootCount: Int = BOOT_COUNT_UNSET
    ): QuickBlockReconcilePlan {
        val (activeSessions, rebootEpochReset) = pruneForBootAndExpiry(
            sessions = storedSessions,
            nowElapsedMs = nowElapsedMs,
            savedBootCount = savedBootCount,
            currentBootCount = currentBootCount
        )
        val prunedSessionCount = (storedSessions.size - activeSessions.size).coerceAtLeast(0)

        val activePackages = QuickBlockEngine.activePackages(activeSessions, nowElapsedMs)
        val allStoredPackages = LinkedHashSet<String>()
        for (session in storedSessions) {
            allStoredPackages.addAll(normalizeSet(session.packages))
        }
        val expiredSessionPackages = allStoredPackages - activePackages

        val (packagesToSuspend, skippedProtectedPackages) = filterAllowedPackages(
            requestedPackages = activePackages,
            extraProtectedPackages = extraProtectedPackages,
            browserLockArmed = browserLockArmed
        )

        val protected = buildProtectedSet(extraProtectedPackages, browserLockArmed)
        val normalizedExternal = normalizeSet(externallyLockedPackages)
        val releaseCandidates = (normalizeSet(previouslyAppliedPackages) + expiredSessionPackages) -
            activePackages

        val packagesToUnsuspend = LinkedHashSet<String>()
        val preservedExternalPackages = LinkedHashSet<String>()
        for (pkg in releaseCandidates) {
            when {
                protected.contains(pkg) -> Unit
                normalizedExternal.contains(pkg) -> preservedExternalPackages.add(pkg)
                else -> packagesToUnsuspend.add(pkg)
            }
        }

        return QuickBlockReconcilePlan(
            activeSessions = activeSessions,
            prunedSessionCount = prunedSessionCount,
            rebootEpochReset = rebootEpochReset,
            activePackages = activePackages,
            packagesToSuspend = packagesToSuspend,
            packagesToUnsuspend = packagesToUnsuspend,
            preservedExternalPackages = preservedExternalPackages,
            skippedProtectedPackages = skippedProtectedPackages
        )
    }

    /**
     * Computes the next persisted `appliedPackages` set after executing a reconcile pass:
     * - Keeps packages still active & previously applied or newly suspended.
     * - Keeps any package whose unsuspend failed so the next reconcile pass retries it.
     * - Drops packages cleanly unsuspended OR cleanly handed off to an external lock.
     */
    fun computeNextAppliedPackages(
        previouslyAppliedPackages: Set<String>,
        activePackages: Set<String>,
        successfullySuspended: Set<String>,
        toUnsuspend: Set<String>,
        successfullyUnsuspended: Set<String>
    ): Set<String> {
        val normalizedPrev = normalizeSet(previouslyAppliedPackages)
        val normalizedActive = normalizeSet(activePackages)
        val failedToUnsuspend = normalizeSet(toUnsuspend) - normalizeSet(successfullyUnsuspended)

        val next = LinkedHashSet<String>()
        next.addAll(normalizedPrev intersect normalizedActive)
        next.addAll(normalizeSet(successfullySuspended))
        next.addAll(failedToUnsuspend)
        return next
    }

    private fun buildProtectedSet(
        extraProtectedPackages: Set<String>,
        browserLockArmed: Boolean
    ): Set<String> {
        val protected = HashSet<String>(HARD_DENYLIST.size + extraProtectedPackages.size + 1)
        protected.addAll(HARD_DENYLIST)
        for (raw in extraProtectedPackages) {
            val pkg = raw.trim()
            if (pkg.isNotEmpty()) protected.add(pkg)
        }
        if (browserLockArmed) {
            protected.add(CHROME_PACKAGE)
        }
        return protected
    }

    private fun normalizeSet(packages: Set<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val result = LinkedHashSet<String>(packages.size)
        for (raw in packages) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) result.add(trimmed)
        }
        return result
    }
}
