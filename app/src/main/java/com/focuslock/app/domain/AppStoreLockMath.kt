package com.focuslock.app.domain

data class InstalledAppStoreCandidate(
    val packageName: String,
    val isSystemApp: Boolean,
    val requestsInstallPackages: Boolean,
    val isBrowser: Boolean = false,
    val isFileManager: Boolean = false
)

data class AppStoreDiscoveryResult(
    val knownStorePackages: List<String>,
    val dynamicStorePackages: List<String>,
    val allTargetPackages: List<String>
)

/**
 * Pure-JVM classification math for Google Play & App Stores Lock.
 * Zero `android.*` dependencies.
 */
object AppStoreLockMath {

    const val FOCUSLOCK_PACKAGE: String = "com.focuslock.app"

    val KNOWN_APP_STORE_PACKAGES: Set<String> = setOf(
        "com.android.vending",
        "com.sec.android.app.samsungapps",
        "com.uptodown",
        "com.apkpure.aegon",
        "org.fdroid.fdroid",
        "com.aurora.store",
        "cm.aptoide.pt",
        "com.taptap",
        "com.taptap.global",
        "dev.imranr.obtainium",
        "com.amazon.venezia",
        "com.huawei.appmarket",
        "com.qooapp.qoohelper"
    )

    val EXCLUDED_BROWSER_PACKAGES: Set<String> = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.sec.android.app.sbrowser",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "com.brave.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.microsoft.emmx",
        "com.duckduckgo.mobile.android",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.yandex.browser",
        "com.UCMobile.intl"
    )

    val EXCLUDED_FILE_MANAGER_PACKAGES: Set<String> = setOf(
        "com.sec.android.app.myfiles",
        "com.google.android.apps.nbu.files",
        "com.google.android.documentsui",
        "com.android.documentsui",
        "com.mi.android.globalFileexplorer",
        "com.estrongs.android.pop",
        "com.alphainventor.filemanager",
        "pl.solidexplorer2",
        "com.mixplorer",
        "me.zhanghai.android.files",
        "com.lonelycatgames.Xplore",
        "com.cxinventor.file.explorer",
        "com.amaze.filemanager",
        "nextapp.fx",
        "com.ghisler.android.TotalCommander"
    )

    private val EXCLUDED_SYSTEM_AND_SELF_PACKAGES: Set<String> = setOf(
        FOCUSLOCK_PACKAGE,
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.google.android.gms",
        "com.google.android.googlequicksearchbox",
        "com.focus.launcher",
        "com.sec.android.app.launcher",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.shell"
    )

    fun isKnownAppStore(packageName: String): Boolean =
        KNOWN_APP_STORE_PACKAGES.contains(packageName.trim())

    fun isExcludedFromDynamicStoreDetection(
        candidate: InstalledAppStoreCandidate,
        selfPackageName: String = FOCUSLOCK_PACKAGE,
        extraBrowserPackages: Set<String> = emptySet(),
        extraFileManagerPackages: Set<String> = emptySet()
    ): Boolean {
        val pkg = candidate.packageName.trim()
        if (pkg.isEmpty() || pkg == selfPackageName) return true
        if (candidate.isSystemApp) return true
        if (EXCLUDED_SYSTEM_AND_SELF_PACKAGES.contains(pkg)) return true
        if (candidate.isBrowser || EXCLUDED_BROWSER_PACKAGES.contains(pkg) || extraBrowserPackages.contains(pkg)) {
            return true
        }
        if (candidate.isFileManager ||
            EXCLUDED_FILE_MANAGER_PACKAGES.contains(pkg) ||
            extraFileManagerPackages.contains(pkg)
        ) {
            return true
        }
        return false
    }

    /**
     * Classifies installed packages into:
     * - [AppStoreDiscoveryResult.knownStorePackages]: installed packages in [KNOWN_APP_STORE_PACKAGES]
     *   (matched regardless of system-app status so Google Play and Galaxy Store are always covered).
     * - [AppStoreDiscoveryResult.dynamicStorePackages]: installed non-system 3rd-party packages
     *   requesting `REQUEST_INSTALL_PACKAGES` that are not FocusLock, browsers, or standard file managers.
     */
    fun classifyAppStoreTargets(
        candidates: List<InstalledAppStoreCandidate>,
        selfPackageName: String = FOCUSLOCK_PACKAGE,
        extraBrowserPackages: Set<String> = emptySet(),
        extraFileManagerPackages: Set<String> = emptySet()
    ): AppStoreDiscoveryResult {
        val known = LinkedHashSet<String>()
        val dynamic = LinkedHashSet<String>()
        for (candidate in candidates) {
            val pkg = candidate.packageName.trim()
            if (pkg.isEmpty() || pkg == selfPackageName) continue
            if (KNOWN_APP_STORE_PACKAGES.contains(pkg)) {
                known.add(pkg)
                continue
            }
            if (candidate.requestsInstallPackages &&
                !isExcludedFromDynamicStoreDetection(
                    candidate = candidate,
                    selfPackageName = selfPackageName,
                    extraBrowserPackages = extraBrowserPackages,
                    extraFileManagerPackages = extraFileManagerPackages
                )
            ) {
                dynamic.add(pkg)
            }
        }
        val knownSorted = known.sorted()
        val dynamicSorted = dynamic.sorted()
        val allSorted = (known + dynamic).sorted()
        return AppStoreDiscoveryResult(
            knownStorePackages = knownSorted,
            dynamicStorePackages = dynamicSorted,
            allTargetPackages = allSorted
        )
    }

    /**
     * Computes packages safe to unsuspend on unlock: only packages suspended by App Stores Lock
     * and not independently owned by manual SUSPEND or Browser Lock.
     */
    fun computeSafeUnsuspendTargets(
        appStoreHeldPackages: Set<String>,
        userSuspendedPackages: Set<String>,
        browserLockHeldPackages: Set<String>
    ): List<String> = (appStoreHeldPackages - userSuspendedPackages - browserLockHeldPackages).sorted()
}
