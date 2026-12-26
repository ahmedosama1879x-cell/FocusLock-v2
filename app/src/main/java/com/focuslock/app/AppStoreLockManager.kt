package com.focuslock.app

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import com.focuslock.app.domain.AppStoreDiscoveryResult
import com.focuslock.app.domain.AppStoreLockMath

@Immutable
data class AppStoresLockStatus(
    val isArmed: Boolean = false,
    val suspendedPackages: Set<String> = emptySet(),
    val detectedKnownStores: List<String> = emptyList(),
    val detectedDynamicStores: List<String> = emptyList()
)

data class AppStoresMutationResult(
    val success: Boolean,
    val status: AppStoresLockStatus,
    val errorMessage: String? = null
)

/**
 * Manages the Google Play & App Stores Lock independently from Global Install Lock and SUSPEND.
 *
 * Invariants:
 * - Suspends known app stores + non-system 3rd-party installers requesting REQUEST_INSTALL_PACKAGES
 *   (excluding FocusLock, browsers, and standard file managers via [AppStoreLockMath]).
 * - Tracks only packages suspended by this lock for ownership-safe unlock restoration.
 * - Never applies WebView managed restrictions to `com.android.vending` or any store package.
 */
object AppStoreLockManager {

    private const val TAG = "FocusLockAppStores"
    private val storeLock = Any()

    fun getStatus(context: Context): AppStoresLockStatus {
        val appContext = context.applicationContext
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val admin = if (isOwner && dpm != null) AppSuspensionManager.getAdminComponent(appContext) else null
        val prefArmed = WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext)
        val held = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
        val discovery = discoverInstalledStores(appContext)

        val activelySuspended = if (isOwner && dpm != null && admin != null) {
            (held + discovery.allTargetPackages).filter { pkg ->
                runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
            }.toSet()
        } else {
            emptySet()
        }

        val effectiveArmed = prefArmed || (held.isNotEmpty() && held.any { activelySuspended.contains(it) })
        return AppStoresLockStatus(
            isArmed = effectiveArmed,
            suspendedPackages = held.filter { activelySuspended.contains(it) }.toSet(),
            detectedKnownStores = discovery.knownStorePackages,
            detectedDynamicStores = discovery.dynamicStorePackages
        )
    }

    fun setAppStoresLock(context: Context, enabled: Boolean): AppStoresMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return AppStoresMutationResult(false, getStatus(appContext), "DevicePolicyManager unavailable.")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return AppStoresMutationResult(false, getStatus(appContext), "FocusLock is not set as Device Owner.")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(storeLock) {
            return if (enabled) {
                armLocked(appContext, dpm, admin)
            } else {
                disarmLocked(appContext, dpm, admin)
            }
        }
    }

    fun sweepAndEnforceIfArmed(context: Context): Int {
        val appContext = context.applicationContext
        if (!WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext)) return 0
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return 0
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return 0
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(storeLock) {
            if (!WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext)) return 0
            val discovery = discoverInstalledStores(appContext)
            val held = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext).toMutableSet()
            val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
            val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
            var newlySuspended = 0

            for (pkg in discovery.allTargetPackages) {
                val alreadySuspended = runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
                if (!alreadySuspended) {
                    val failed = runCatching {
                        dpm.setPackagesSuspended(admin, arrayOf(pkg), true)?.toSet().orEmpty()
                    }.getOrDefault(setOf(pkg))
                    if (!failed.contains(pkg)) {
                        newlySuspended++
                        if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) {
                            held.add(pkg)
                        }
                    }
                } else if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) {
                    held.add(pkg)
                }
            }
            if (newlySuspended > 0) {
                WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, held)
                Log.i(TAG, "sweepAndEnforceIfArmed: suspended $newlySuspended newly detected app store(s)")
            }
            return newlySuspended
        }
    }

    private fun armLocked(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: android.content.ComponentName
    ): AppStoresMutationResult {
        val discovery = discoverInstalledStores(appContext)
        val existingHeld = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
        val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
        val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)

        val updatedHeld = LinkedHashSet<String>(existingHeld)
        val errors = ArrayList<String>()

        for (pkg in discovery.allTargetPackages) {
            val wasAlreadySuspended = runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
            if (wasAlreadySuspended) {
                if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) {
                    updatedHeld.add(pkg)
                }
                continue
            }
            try {
                val unsuspended = dpm.setPackagesSuspended(admin, arrayOf(pkg), true)?.toSet().orEmpty()
                if (unsuspended.contains(pkg)) {
                    errors.add("Could not suspend $pkg")
                } else if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) {
                    updatedHeld.add(pkg)
                }
            } catch (e: Exception) {
                Log.w(TAG, "armAppStoresLock: failed suspending $pkg", e)
                errors.add("$pkg: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }

        WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, updatedHeld)
        WatchdogPreferences.setAppStoresLockEnabledDirectBoot(appContext, true)

        val finalStatus = getStatus(appContext)
        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "armAppStoresLock: known=${discovery.knownStorePackages.size}, dynamic=${discovery.dynamicStorePackages.size}, " +
                "held=${updatedHeld.size}, error=${errorSummary ?: "none"}"
        )
        return AppStoresMutationResult(
            success = finalStatus.isArmed && errors.isEmpty(),
            status = finalStatus,
            errorMessage = errorSummary
        )
    }

    private fun disarmLocked(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: android.content.ComponentName
    ): AppStoresMutationResult {
        val held = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
        val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
        val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
        val toUnsuspend = AppStoreLockMath.computeSafeUnsuspendTargets(
            appStoreHeldPackages = held,
            userSuspendedPackages = userSuspended,
            browserLockHeldPackages = browserHeld
        )
        val errors = ArrayList<String>()
        val remainingHeld = LinkedHashSet<String>()

        for (pkg in toUnsuspend) {
            if (!BrowserDnsPolicyManager.isPackageInstalled(appContext.packageManager, pkg)) {
                continue
            }
            try {
                val failed = dpm.setPackagesSuspended(admin, arrayOf(pkg), false)?.toSet().orEmpty()
                if (failed.contains(pkg)) {
                    errors.add("Could not unsuspend $pkg")
                    remainingHeld.add(pkg)
                }
            } catch (e: Exception) {
                Log.w(TAG, "disarmAppStoresLock: failed unsuspending $pkg", e)
                errors.add("$pkg: ${e.localizedMessage ?: e.javaClass.simpleName}")
                remainingHeld.add(pkg)
            }
        }

        WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, remainingHeld)
        WatchdogPreferences.setAppStoresLockEnabledDirectBoot(appContext, remainingHeld.isNotEmpty())

        val finalStatus = getStatus(appContext)
        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "disarmAppStoresLock: unsuspended=${toUnsuspend.size - remainingHeld.size}, " +
                "remaining=${remainingHeld.size}, error=${errorSummary ?: "none"}"
        )
        return AppStoresMutationResult(
            success = !finalStatus.isArmed && errors.isEmpty(),
            status = finalStatus,
            errorMessage = errorSummary
        )
    }

    private fun discoverInstalledStores(appContext: Context): AppStoreDiscoveryResult {
        val pm = appContext.packageManager
        val installed = getInstalledPackagesWithPermissions(pm)
        val extraBrowsers = queryInstalledBrowserPackages(pm)
        val candidates = installed.mapNotNull { pkgInfo ->
            val pkg = pkgInfo.packageName ?: return@mapNotNull null
            val appInfo = pkgInfo.applicationInfo
            val flags = appInfo?.flags ?: 0
            val isSystem = (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val requestsInstall = pkgInfo.requestedPermissions?.any {
                it == Manifest.permission.REQUEST_INSTALL_PACKAGES
            } == true
            com.focuslock.app.domain.InstalledAppStoreCandidate(
                packageName = pkg,
                isSystemApp = isSystem,
                requestsInstallPackages = requestsInstall,
                isBrowser = extraBrowsers.contains(pkg),
                isFileManager = false
            )
        }
        return AppStoreLockMath.classifyAppStoreTargets(
            candidates = candidates,
            selfPackageName = appContext.packageName,
            extraBrowserPackages = extraBrowsers
        )
    }

    private fun getInstalledPackagesWithPermissions(pm: PackageManager): List<PackageInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            }
        }.getOrDefault(emptyList())
    }

    private fun queryInstalledBrowserPackages(pm: PackageManager): Set<String> {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val flags = PackageManager.MATCH_ALL
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, flags)
            }
        }.getOrDefault(emptyList())
        return resolved.mapNotNull { it.activityInfo?.packageName }.toSet()
    }
}
