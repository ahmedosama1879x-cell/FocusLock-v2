package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import com.focuslock.app.domain.AppStoreDiscoveryResult
import com.focuslock.app.domain.AppStoreLockMath
import com.focuslock.app.domain.InstalledAppStoreCandidate

@Immutable
data class AppStoresLockStatus(
    val isArmed: Boolean = false,
    val suspendedPackages: Set<String> = emptySet(),
    val hiddenPackages: Set<String> = emptySet(),
    val detectedKnownStores: List<String> = emptyList(),
    val detectedDynamicStores: List<String> = emptyList()
)

data class AppStoresMutationResult(
    val success: Boolean,
    val status: AppStoresLockStatus,
    val errorMessage: String? = null
)

/**
 * Manages Google Play & App Stores Lock independently from Global Install Lock and SUSPEND.
 *
 * Targets ONLY explicit known app-store packages ([AppStoreLockMath.KNOWN_APP_STORE_PACKAGES]),
 * using `setPackagesSuspended` for other stores and `setApplicationHidden` for `com.android.vending`
 * (or any unsuspended store), with full unhide/unsuspend teardown on unlock & Emergency Recovery.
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
        val heldSuspended = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
        val heldHidden = WatchdogPreferences.getAppStoresLockHiddenPackagesDirectBoot(appContext)
        val discovery = discoverInstalledStores(appContext, dpm, admin)
        val knownUnion = (discovery.knownStorePackages + heldSuspended + heldHidden)
            .filter { AppStoreLockMath.isKnownAppStore(it) }.distinct().sorted()

        val activeSuspended = if (isOwner && dpm != null && admin != null) {
            heldSuspended.filter { runCatching { dpm.isPackageSuspended(admin, it) }.getOrDefault(false) }.toSet()
        } else emptySet()

        val activeHidden = if (isOwner && dpm != null && admin != null) {
            (heldHidden + AppStoreLockMath.PLAY_STORE_PACKAGE).filter { pkg ->
                (heldHidden.contains(pkg) || (prefArmed && pkg == AppStoreLockMath.PLAY_STORE_PACKAGE)) &&
                    runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)
            }.toSet()
        } else emptySet()

        return AppStoresLockStatus(
            isArmed = prefArmed || activeSuspended.isNotEmpty() || activeHidden.isNotEmpty(),
            suspendedPackages = activeSuspended,
            hiddenPackages = activeHidden,
            detectedKnownStores = knownUnion,
            detectedDynamicStores = emptyList()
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
            return if (enabled) armLocked(appContext, dpm, admin) else disarmLocked(appContext, dpm, admin)
        }
    }

    fun restoreLegacyHeldPackagesIfAny(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return false
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        synchronized(storeLock) {
            val prefArmed = WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext)
            val heldSuspended = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
            val heldHidden = WatchdogPreferences.getAppStoresLockHiddenPackagesDirectBoot(appContext)
            val playHidden = runCatching {
                dpm.isApplicationHidden(admin, AppStoreLockMath.PLAY_STORE_PACKAGE)
            }.getOrDefault(false)
            if (!prefArmed && heldSuspended.isEmpty() && heldHidden.isEmpty() && !playHidden) {
                return false
            }
            val result = disarmLocked(appContext, dpm, admin)
            CooldownManager.consumeAndClearCooldown(appContext, CooldownManager.LOCK_KEY_APP_STORES, bypassVerified = true)
            CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_APP_STORES)
            Log.i(TAG, "restoreLegacyHeldPackagesIfAny: restored legacy app-store locks (success=${result.success})")
            return true
        }
    }

    fun sweepAndEnforceIfArmed(context: Context): Int {
        val appContext = context.applicationContext
        if (!WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext) || !AppSuspensionManager.isDeviceOwner(appContext)) return 0
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return 0
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        synchronized(storeLock) {
            if (!WatchdogPreferences.isAppStoresLockEnabledDirectBoot(appContext)) return 0
            val discovery = discoverInstalledStores(appContext, dpm, admin)
            val heldSuspended = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext).toMutableSet()
            val heldHidden = WatchdogPreferences.getAppStoresLockHiddenPackagesDirectBoot(appContext).toMutableSet()
            val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
            val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
            val userHidden = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)
            var newlyEnforced = 0
            for (pkg in discovery.knownStorePackages) {
                val err = enforceSingleStore(dpm, admin, pkg, userSuspended, browserHeld, userHidden, heldSuspended, heldHidden)
                if (err == null && (heldSuspended.contains(pkg) || heldHidden.contains(pkg))) newlyEnforced++
            }
            WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, heldSuspended)
            WatchdogPreferences.setAppStoresLockHiddenPackagesDirectBoot(appContext, heldHidden)
            if (newlyEnforced > 0) {
                Log.i(TAG, "sweepAndEnforceIfArmed: enforced known stores (suspended=${heldSuspended.size}, hidden=${heldHidden.size})")
            }
            return newlyEnforced
        }
    }

    private fun armLocked(appContext: Context, dpm: DevicePolicyManager, admin: ComponentName): AppStoresMutationResult {
        val discovery = discoverInstalledStores(appContext, dpm, admin)
        val updatedSuspended = LinkedHashSet<String>(WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext))
        val updatedHidden = LinkedHashSet<String>(WatchdogPreferences.getAppStoresLockHiddenPackagesDirectBoot(appContext))
        val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
        val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
        val userHidden = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)
        val errors = ArrayList<String>()

        for (pkg in discovery.knownStorePackages) {
            val err = enforceSingleStore(dpm, admin, pkg, userSuspended, browserHeld, userHidden, updatedSuspended, updatedHidden)
            if (err != null) errors.add(err)
        }
        WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, updatedSuspended)
        WatchdogPreferences.setAppStoresLockHiddenPackagesDirectBoot(appContext, updatedHidden)
        WatchdogPreferences.setAppStoresLockEnabledDirectBoot(appContext, true)

        val finalStatus = getStatus(appContext)
        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(TAG, "armAppStoresLock: known=${discovery.knownStorePackages.size}, suspended=${updatedSuspended.size}, hidden=${updatedHidden.size}, error=${errorSummary ?: "none"}")
        return AppStoresMutationResult(finalStatus.isArmed && errors.isEmpty(), finalStatus, errorSummary)
    }

    private fun enforceSingleStore(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        pkg: String,
        userSuspended: Set<String>,
        browserHeld: Set<String>,
        userHidden: Set<String>,
        heldSuspended: MutableSet<String>,
        heldHidden: MutableSet<String>
    ): String? {
        if (runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)) {
            if (!userHidden.contains(pkg)) heldHidden.add(pkg)
            return null
        }
        if (AppStoreLockMath.shouldUseHideDirectly(pkg)) {
            return hideStorePackage(dpm, admin, pkg, userHidden, heldHidden)
        }
        if (runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)) {
            if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) heldSuspended.add(pkg)
            return null
        }
        return try {
            val unsuspended = dpm.setPackagesSuspended(admin, arrayOf(pkg), true)?.toSet().orEmpty()
            if (unsuspended.contains(pkg)) {
                hideStorePackage(dpm, admin, pkg, userHidden, heldHidden)
            } else {
                if (!userSuspended.contains(pkg) && !browserHeld.contains(pkg)) heldSuspended.add(pkg)
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "enforceSingleStore: suspend threw for $pkg; trying hide fallback", e)
            hideStorePackage(dpm, admin, pkg, userHidden, heldHidden)
        }
    }

    private fun hideStorePackage(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        pkg: String,
        userHidden: Set<String>,
        heldHidden: MutableSet<String>
    ): String? = try {
        val ok = dpm.setApplicationHidden(admin, pkg, true)
        val verifiedHidden = ok || runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)
        if (verifiedHidden) {
            if (!userHidden.contains(pkg)) heldHidden.add(pkg)
            null
        } else "Could not hide $pkg"
    } catch (e: Exception) {
        Log.w(TAG, "hideStorePackage: failed hiding $pkg", e)
        "$pkg: ${e.localizedMessage ?: e.javaClass.simpleName}"
    }

    private fun disarmLocked(appContext: Context, dpm: DevicePolicyManager, admin: ComponentName): AppStoresMutationResult {
        val heldSuspended = WatchdogPreferences.getAppStoresLockSuspendedPackagesDirectBoot(appContext)
        val heldHidden = WatchdogPreferences.getAppStoresLockHiddenPackagesDirectBoot(appContext)
        val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
        val browserHeld = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
        val userHidden = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)

        val toUnsuspend = AppStoreLockMath.computeSafeUnsuspendTargets(heldSuspended, userSuspended, browserHeld)
        val hiddenCandidates = LinkedHashSet<String>(heldHidden)
        if (runCatching { dpm.isApplicationHidden(admin, AppStoreLockMath.PLAY_STORE_PACKAGE) }.getOrDefault(false)) {
            hiddenCandidates.add(AppStoreLockMath.PLAY_STORE_PACKAGE)
        }
        val toUnhide = AppStoreLockMath.computeSafeUnhideTargets(hiddenCandidates, userHidden)

        val errors = ArrayList<String>()
        val remainingSuspended = LinkedHashSet<String>()
        val remainingHidden = LinkedHashSet<String>()

        for (pkg in toUnsuspend) {
            if (!BrowserDnsPolicyManager.isPackageInstalled(appContext.packageManager, pkg)) continue
            try {
                val failed = dpm.setPackagesSuspended(admin, arrayOf(pkg), false)?.toSet().orEmpty()
                if (failed.contains(pkg)) { errors.add("Could not unsuspend $pkg"); remainingSuspended.add(pkg) }
            } catch (e: Exception) {
                Log.w(TAG, "disarmAppStoresLock: failed unsuspending $pkg", e)
                errors.add("$pkg: ${e.localizedMessage ?: e.javaClass.simpleName}"); remainingSuspended.add(pkg)
            }
        }
        for (pkg in toUnhide) {
            if (!runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)) continue
            try {
                val ok = dpm.setApplicationHidden(admin, pkg, false)
                if (runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(!ok)) {
                    errors.add("Could not unhide $pkg"); remainingHidden.add(pkg)
                }
            } catch (e: Exception) {
                Log.w(TAG, "disarmAppStoresLock: failed unhiding $pkg", e)
                errors.add("$pkg: ${e.localizedMessage ?: e.javaClass.simpleName}"); remainingHidden.add(pkg)
            }
        }

        WatchdogPreferences.setAppStoresLockSuspendedPackagesDirectBoot(appContext, remainingSuspended)
        WatchdogPreferences.setAppStoresLockHiddenPackagesDirectBoot(appContext, remainingHidden)
        WatchdogPreferences.setAppStoresLockEnabledDirectBoot(appContext, remainingSuspended.isNotEmpty() || remainingHidden.isNotEmpty())

        val finalStatus = getStatus(appContext)
        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(TAG, "disarmAppStoresLock: unsuspended=${toUnsuspend.size - remainingSuspended.size}, unhidden=${toUnhide.size - remainingHidden.size}, error=${errorSummary ?: "none"}")
        return AppStoresMutationResult(!finalStatus.isArmed && errors.isEmpty(), finalStatus, errorSummary)
    }

    private fun discoverInstalledStores(appContext: Context, dpm: DevicePolicyManager?, admin: ComponentName?): AppStoreDiscoveryResult {
        val installed = getInstalledPackagesIncludingHidden(appContext.packageManager)
        val seen = HashSet<String>(installed.size)
        val candidates = ArrayList<InstalledAppStoreCandidate>(16)

        for (pkgInfo in installed) {
            val pkg = pkgInfo.packageName ?: continue
            if (!AppStoreLockMath.isKnownAppStore(pkg)) continue
            seen.add(pkg)
            val flags = pkgInfo.applicationInfo?.flags ?: 0
            val isSystem = (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            candidates.add(InstalledAppStoreCandidate(pkg, isSystem, requestsInstallPackages = false))
        }
        if (dpm != null && admin != null) {
            for (pkg in AppStoreLockMath.KNOWN_APP_STORE_PACKAGES) {
                if (seen.contains(pkg)) continue
                if (runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)) {
                    candidates.add(InstalledAppStoreCandidate(pkg, pkg == AppStoreLockMath.PLAY_STORE_PACKAGE, requestsInstallPackages = false))
                }
            }
        }
        return AppStoreLockMath.classifyAppStoreTargets(candidates, appContext.packageName)
    }

    private fun getInstalledPackagesIncludingHidden(pm: PackageManager): List<PackageInfo> {
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(flags)
            }
        }.getOrDefault(emptyList())
    }
}
