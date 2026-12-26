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
 *
 * Targets ONLY explicit known app-store packages. Dynamic `REQUEST_INSTALL_PACKAGES` matching is
 * intentionally disabled so legitimate apps that handle `.apk` attachments (WhatsApp, Google Drive,
 * Telegram, Gmail, etc.) are never suspended.
 *
 * Zero `android.*` dependencies.
 */
object AppStoreLockMath {

    const val FOCUSLOCK_PACKAGE: String = "com.focuslock.app"
    const val PLAY_STORE_PACKAGE: String = "com.android.vending"

    val KNOWN_APP_STORE_PACKAGES: Set<String> = setOf(
        PLAY_STORE_PACKAGE,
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
        "com.qooapp.qoohelper",
        "com.xiaomi.mipicks",
        "com.heytap.market",
        "com.aptoide.partners"
    )

    fun isKnownAppStore(packageName: String): Boolean =
        KNOWN_APP_STORE_PACKAGES.contains(packageName.trim())

    fun shouldUseHideDirectly(packageName: String): Boolean =
        packageName.trim() == PLAY_STORE_PACKAGE

    /**
     * Classifies installed packages strictly against [KNOWN_APP_STORE_PACKAGES].
     *
     * Non-store packages are NEVER matched even if they declare `REQUEST_INSTALL_PACKAGES`.
     */
    fun classifyAppStoreTargets(
        candidates: List<InstalledAppStoreCandidate>,
        selfPackageName: String = FOCUSLOCK_PACKAGE,
        extraBrowserPackages: Set<String> = emptySet(),
        extraFileManagerPackages: Set<String> = emptySet()
    ): AppStoreDiscoveryResult {
        val known = LinkedHashSet<String>()
        for (candidate in candidates) {
            val pkg = candidate.packageName.trim()
            if (pkg.isEmpty() || pkg == selfPackageName) continue
            if (KNOWN_APP_STORE_PACKAGES.contains(pkg)) {
                known.add(pkg)
            }
        }
        val knownSorted = known.sorted()
        return AppStoreDiscoveryResult(
            knownStorePackages = knownSorted,
            dynamicStorePackages = emptyList(),
            allTargetPackages = knownSorted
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

    /**
     * Computes packages safe to unhide on unlock: only packages hidden by App Stores Lock
     * and not independently owned by manual Freeze.
     */
    fun computeSafeUnhideTargets(
        appStoreHiddenPackages: Set<String>,
        userHiddenPackages: Set<String>
    ): List<String> = (appStoreHiddenPackages - userHiddenPackages).sorted()
}
