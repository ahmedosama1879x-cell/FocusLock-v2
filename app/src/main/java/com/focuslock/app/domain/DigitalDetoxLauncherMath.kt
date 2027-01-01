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
 * Live diagnostic status of the temporary Device Owner HOME pin during Digital Detox.
 */
data class DetoxHomePinStatus(
    val isActive: Boolean,
    val resolvedComponent: String,
    val label: String
)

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
 * snapshotting, competing-pin clearing, live verification, automatic original launcher
 * restoration, and reboot-after-expiry failsafe.
 */
object DigitalDetoxLauncherMath {

    const val SAMSUNG_ONE_UI_HOME_PACKAGE = "com.sec.android.app.launcher"
    const val FOCUS_LAUNCHER_PACKAGE = "com.focus.launcher"
    const val DETOX_HOME_ALIAS_CLASS = "com.focuslock.app.DigitalDetoxHomeAlias"

    val IGNORED_HOME_PACKAGES: Set<String> = setOf(
        DigitalDetoxMath.FOCUSLOCK_PACKAGE,
        "com.android.settings",
        "android",
        "com.sec.android.emergencylauncher"
    )

    private val NON_CLEARABLE_SYSTEM_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.settings"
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
     * activating the temporary Detox Home alias.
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
     * Computes every package whose persistent preferred activities must be cleared before calling
     * `dpm.addPersistentPreferredActivity` for `.DigitalDetoxHomeAlias` (or before re-pinning
     * the original launcher on expiry).
     *
     * Android's `ComputerEngine.findPersistentPreferredActivity` drops ALL persistent preferred
     * Home pins whenever `> 1` competing entries match `ACTION_MAIN + CATEGORY_HOME`, so clearing
     * `com.focuslock.app`, `originalHomeComponent.packageName`, any prior restore pin, and every
     * installed launcher package ensures the newly pinned Home component is the sole winner.
     */
    fun computeCompetingHomePackagesToClear(
        focusLockPackage: String,
        originalHomeFlattened: String?,
        installedHomeCandidates: List<HomeCandidate>,
        extraPinnedComponents: Collection<String?> = emptyList()
    ): Set<String> {
        val result = LinkedHashSet<String>()
        fun addPkg(raw: String?) {
            val pkg = raw?.trim().orEmpty()
            if (pkg.isNotEmpty() && pkg !in NON_CLEARABLE_SYSTEM_PACKAGES) {
                result.add(pkg)
            }
        }
        fun addFlattenedPkg(flattened: String?) {
            val raw = flattened?.trim().orEmpty()
            if (raw.isEmpty()) return
            val slash = raw.indexOf('/')
            addPkg(if (slash > 0) raw.substring(0, slash) else raw)
        }

        addPkg(focusLockPackage)
        addFlattenedPkg(originalHomeFlattened)
        for (extra in extraPinnedComponents) addFlattenedPkg(extra)
        for (candidate in installedHomeCandidates) addPkg(candidate.packageName)
        addPkg(FOCUS_LAUNCHER_PACKAGE)
        addPkg(SAMSUNG_ONE_UI_HOME_PACKAGE)
        return result
    }

    /**
     * Verifies `PackageManager.resolveActivity(homeIntent, MATCH_DEFAULT_ONLY)` output against
     * `.DigitalDetoxHomeAlias` and produces the on-device diagnostic badge text.
     */
    fun evaluateHomePinStatus(
        resolvedDefault: HomeCandidate?,
        expectedPackage: String = DigitalDetoxMath.FOCUSLOCK_PACKAGE,
        expectedClass: String = DETOX_HOME_ALIAS_CLASS
    ): DetoxHomePinStatus {
        val pkg = resolvedDefault?.packageName?.trim().orEmpty()
        val cls = resolvedDefault?.className?.trim().orEmpty()
        val normalizedCls = if (cls.startsWith(".") && pkg.isNotEmpty()) "$pkg$cls" else cls
        val resolvedDisplay = if (pkg.isNotEmpty() && normalizedCls.isNotEmpty()) {
            "$pkg/$normalizedCls"
        } else if (pkg.isNotEmpty()) {
            pkg
        } else {
            "unset"
        }
        val active = pkg == expectedPackage && normalizedCls == expectedClass
        val label = if (active) "HOME PIN: ACTIVE" else "HOME PIN: FAILED ($resolvedDisplay)"
        return DetoxHomePinStatus(isActive = active, resolvedComponent = resolvedDisplay, label = label)
    }

    /**
     * Computes the deterministic restore plan on Detox expiry (`00:00`) or `emergencyClearAll`.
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
     * restore the original launcher, launch it, and `finish()`.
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
