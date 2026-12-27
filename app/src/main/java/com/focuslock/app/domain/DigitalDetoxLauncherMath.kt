package com.focuslock.app.domain

import java.util.Locale

/**
 * Pure-JVM representation of a HOME activity candidate (`packageName/className`).
 */
data class HomeCandidate(
    val packageName: String,
    val className: String
) {
    fun flatten(): String = "${packageName.trim()}/${className.trim()}"
}

/**
 * Deterministic plan for restoring the user's original Home launcher when Digital Detox
 * expires (`00:00`) or is cleared via emergency recovery.
 */
data class DetoxExpiryRestorePlan(
    val clearFocusLockPreferred: Boolean,
    val disableDetoxHomeAlias: Boolean,
    val restoreComponentFlattened: String?,
    val launchHomeComponentFlattened: String?,
    val finishOverlayActivity: Boolean,
    val clearDetoxSessionOnly: Boolean
)

/**
 * Anti-brick failsafe decision evaluated on `DigitalDetoxOverlayActivity.onResume()`.
 */
data class OverlayResumeDecision(
    val shouldReconcileAndRestore: Boolean,
    val shouldLaunchRestoredHome: Boolean,
    val shouldFinish: Boolean
)

/**
 * Pure-JVM domain math for M19A-v2 temporary native Device-Owner Detox Home launcher
 * snapshotting, automatic original launcher restoration, and reboot-after-expiry failsafe.
 */
object DigitalDetoxLauncherMath {

    const val SAMSUNG_ONE_UI_HOME_PACKAGE = "com.sec.android.app.launcher"

    val IGNORED_HOME_PACKAGES: Set<String> = setOf(
        DigitalDetoxMath.FOCUSLOCK_PACKAGE,
        "com.android.settings",
        "android",
        "com.sec.android.emergencylauncher"
    )

    private val IGNORED_CLASS_MARKERS: List<String> = listOf(
        "resolveractivity",
        "chooseractivity",
        "fallbackhome"
    )

    fun isIgnoredHomeCandidate(packageName: String?, className: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        val cls = className?.trim().orEmpty()
        if (pkg.isEmpty() || cls.isEmpty()) return true
        if (pkg in IGNORED_HOME_PACKAGES) return true
        val lowerCls = cls.lowercase(Locale.US)
        return IGNORED_CLASS_MARKERS.any { lowerCls.contains(it) }
    }

    fun isIgnoredFlattenedComponent(flattened: String?): Boolean {
        val raw = flattened?.trim().orEmpty()
        val slash = raw.indexOf('/')
        if (slash <= 0 || slash >= raw.lastIndex) return true
        val pkg = raw.substring(0, slash)
        val cls = raw.substring(slash + 1)
        return isIgnoredHomeCandidate(pkg, cls)
    }

    /**
     * Selects the exact original Home launcher `ComponentName` (`pkg/class`) to snapshot before
     * activating the temporary Detox Home alias:
     * 1. Preserves [resolvedDefault] when it is a valid non-FocusLock, non-ResolverActivity launcher.
     * 2. Otherwise preserves [existingSaved] if it is still present among valid [queryCandidates].
     * 3. Otherwise falls back to the first valid third-party non-Samsung launcher if present.
     * 4. Otherwise falls back to the first valid launcher candidate (e.g. One UI Home).
     */
    fun selectOriginalHomeComponent(
        resolvedDefault: HomeCandidate?,
        queryCandidates: List<HomeCandidate>,
        existingSaved: String? = null
    ): String? {
        if (resolvedDefault != null && !isIgnoredHomeCandidate(resolvedDefault.packageName, resolvedDefault.className)) {
            return resolvedDefault.flatten()
        }

        val validCandidates = queryCandidates.filter { !isIgnoredHomeCandidate(it.packageName, it.className) }
        if (validCandidates.isEmpty()) return null

        val normalizedSaved = existingSaved?.trim().orEmpty()
        if (normalizedSaved.isNotEmpty() && !isIgnoredFlattenedComponent(normalizedSaved)) {
            val savedMatch = validCandidates.firstOrNull { it.flatten() == normalizedSaved }
            if (savedMatch != null) return savedMatch.flatten()
        }

        val thirdParty = validCandidates.firstOrNull {
            val pkg = it.packageName.trim()
            pkg != SAMSUNG_ONE_UI_HOME_PACKAGE && !pkg.startsWith("com.sec.android.")
        }
        return (thirdParty ?: validCandidates.first()).flatten()
    }

    /**
     * Computes the deterministic restore plan on Detox expiry (`00:00`) or `emergencyClearAll`:
     * - Always clears FocusLock's persistent preferred activity and disables `.DigitalDetoxHomeAlias`.
     * - Re-pins [savedOriginalHomeComponent] via DPM only when it is valid, installed, and enabled.
     * - Automatically launches the restored Home launcher when the Detox screen is currently visible.
     * - Leaves Manual Shields and QuickBlock untouched (`clearDetoxSessionOnly = true`).
     */
    fun computeExpiryRestorePlan(
        savedOriginalHomeComponent: String?,
        isSavedComponentInstalledAndEnabled: Boolean,
        fallbackInstalledHomeComponent: String? = null,
        isOverlayCurrentlyVisible: Boolean = false
    ): DetoxExpiryRestorePlan {
        val validSaved = savedOriginalHomeComponent?.trim()?.takeIf {
            isSavedComponentInstalledAndEnabled && !isIgnoredFlattenedComponent(it)
        }
        val validFallback = fallbackInstalledHomeComponent?.trim()?.takeIf {
            !isIgnoredFlattenedComponent(it)
        }
        val launchTarget = validSaved ?: validFallback
        return DetoxExpiryRestorePlan(
            clearFocusLockPreferred = true,
            disableDetoxHomeAlias = true,
            restoreComponentFlattened = validSaved,
            launchHomeComponentFlattened = if (isOverlayCurrentlyVisible) launchTarget else null,
            finishOverlayActivity = true,
            clearDetoxSessionOnly = true
        )
    }

    /**
     * Evaluates whether `DigitalDetoxOverlayActivity.onResume()` must immediately reconcile,
     * restore the original launcher, launch it, and `finish()` (anti-brick reboot-after-expiry failsafe).
     */
    fun computeOverlayResumeDecision(
        session: DigitalDetoxSessionState,
        nowMs: Long,
        detoxAliasEnabled: Boolean = false
    ): OverlayResumeDecision {
        if (DigitalDetoxMath.isActiveAt(session, nowMs)) {
            return OverlayResumeDecision(
                shouldReconcileAndRestore = false,
                shouldLaunchRestoredHome = false,
                shouldFinish = false
            )
        }
        return OverlayResumeDecision(
            shouldReconcileAndRestore = session.active || detoxAliasEnabled,
            shouldLaunchRestoredHome = true,
            shouldFinish = true
        )
    }
}
