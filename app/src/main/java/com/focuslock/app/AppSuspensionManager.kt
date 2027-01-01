package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.compose.runtime.Immutable
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.domain.QuickBlockReconcileMath

@Immutable
data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val isSuspended: Boolean,
    val isSystemApp: Boolean = false,
    val isHidden: Boolean = false,
    val isProtectedFromFreeze: Boolean = false
)

@Immutable
data class DeviceLockState(
    val installLocked: Boolean = false,
    val uninstallLocked: Boolean = false
)

@Immutable
data class UnhideAllSummary(
    val restoredPackages: List<String> = emptyList(),
    val failedPackages: List<String> = emptyList()
)

data class DpmSuspensionBatchResult(
    val succeededPackages: Set<String> = emptySet(),
    val failedPackages: Set<String> = emptySet(),
    val skippedProtectedPackages: Set<String> = emptySet(),
    val isDeviceOwner: Boolean = true
)

object AppSuspensionManager {

    private const val TAG = "FocusLock"
    private const val ACTION_EMERGENCY_DIAL = "com.android.phone.EmergencyDialer.DIAL"

    private val FREEZE_EXTRA_STATIC_PROTECTED_PACKAGES = setOf(
        "com.focuslock.app",
        "com.google.android.gms",
        "com.android.vending",
        "com.sec.android.emergencylauncher"
    )

    private val STATIC_PROTECTED_PACKAGES = setOf(
        "android",
        "com.android.settings",
        "com.android.systemui",
        "com.android.shell",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.emergency",
        "com.android.keychain",
        "com.android.bluetooth",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.android.providers.settings",
        "com.android.providers.telephony",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.externalstorage",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.webview",
        "com.google.android.webview",
        "com.sec.android.app.launcher",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.samsung.android.emergency",
        "com.samsung.android.honeyboard",
        "com.samsung.android.packageinstaller",
        "com.samsung.android.permissioncontroller"
    )

    fun getAdminComponent(context: Context): ComponentName {
        return ComponentName(context.applicationContext, DeviceOwnerReceiver::class.java)
    }

    fun isDeviceOwner(context: Context): Boolean {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        return dpm?.isDeviceOwnerApp(appContext.packageName) == true
    }

    fun isLockTaskPermitted(context: Context): Boolean {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        return try {
            dpm.isLockTaskPermitted(appContext.packageName)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query isLockTaskPermitted for ${appContext.packageName}", e)
            false
        }
    }

    fun ensureLockTaskAllowlisted(context: Context): Boolean {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            Log.w(TAG, "ensureLockTaskAllowlisted: DevicePolicyManager unavailable")
            return false
        }
        if (!isDeviceOwner(appContext)) {
            Log.w(TAG, "ensureLockTaskAllowlisted: FocusLock is not Device Owner")
            return false
        }
        return try {
            val admin = getAdminComponent(appContext)
            dpm.setLockTaskPackages(admin, arrayOf(appContext.packageName))
            val permitted = dpm.isLockTaskPermitted(appContext.packageName)
            Log.i(TAG, "ensureLockTaskAllowlisted: setLockTaskPackages complete, permitted=$permitted")
            permitted
        } catch (e: Exception) {
            Log.e(TAG, "ensureLockTaskAllowlisted failed for ${appContext.packageName}", e)
            false
        }
    }

    fun getLockState(context: Context): DeviceLockState {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return DeviceLockState()
        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return DeviceLockState()
        }
        return try {
            val admin = getAdminComponent(appContext)
            val restrictions = dpm.getUserRestrictions(admin)
            DeviceLockState(
                installLocked = restrictions.getBoolean(UserManager.DISALLOW_INSTALL_APPS, false),
                uninstallLocked = restrictions.getBoolean(UserManager.DISALLOW_UNINSTALL_APPS, false)
            )
        } catch (_: Exception) {
            DeviceLockState()
        }
    }

    fun setInstallLocked(context: Context, locked: Boolean): Result<Unit> {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))
        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }
        return try {
            val admin = getAdminComponent(appContext)
            if (locked) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun setUninstallLocked(context: Context, locked: Boolean): Result<Unit> {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))
        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }
        val admin = getAdminComponent(appContext)
        return if (locked) {
            try {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS)
                try {
                    dpm.setUninstallBlocked(admin, appContext.packageName, true)
                } catch (e: Exception) {
                    runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS) }
                    return Result.failure(e)
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        } else {
            // Run both clears independently so an error in one never leaves the other stuck locked
            val clearRestrictionResult = runCatching {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS)
            }
            val unblockSelfResult = runCatching {
                dpm.setUninstallBlocked(admin, appContext.packageName, false)
            }
            val firstError = clearRestrictionResult.exceptionOrNull()
                ?: unblockSelfResult.exceptionOrNull()
            if (firstError != null) Result.failure(firstError) else Result.success(Unit)
        }
    }

    private fun getDefaultLauncherPackage(context: Context): String? {
        return try {
            val pm = context.applicationContext.packageManager
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun getProtectedPackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        val protected = HashSet<String>(STATIC_PROTECTED_PACKAGES.size + 16)
        protected.addAll(STATIC_PROTECTED_PACKAGES)
        protected.add(appContext.packageName)

        getDefaultLauncherPackage(appContext)?.let { protected.add(it) }

        // Protect active default dialer
        runCatching {
            appContext.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { protected.add(it) }

        // Protect active default SMS app
        runCatching {
            @Suppress("DEPRECATION")
            Telephony.Sms.getDefaultSmsPackage(appContext)
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { protected.add(it) }

        // Protect default and all enabled keyboards (IMEs)
        runCatching {
            val defaultIme = Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            defaultIme?.let { ComponentName.unflattenFromString(it)?.packageName }
        }.getOrNull()?.let { protected.add(it) }

        runCatching {
            val imm = appContext.getSystemService(InputMethodManager::class.java)
            imm?.enabledInputMethodList?.forEach { info ->
                info.packageName?.takeIf { it.isNotBlank() }?.let { protected.add(it) }
            }
        }

        // Protect all active device admins
        runCatching {
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            dpm?.activeAdmins?.forEach { admin ->
                protected.add(admin.packageName)
            }
        }

        return protected
    }

    private fun isProtectedPackage(context: Context, packageName: String): Boolean {
        return getProtectedPackages(context).contains(packageName)
    }

    private fun queryActivityPackages(
        pm: PackageManager,
        intent: Intent,
        flags: Int
    ): Set<String> {
        return runCatching {
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, flags)
            }
            infos.mapNotNull { info ->
                info.activityInfo?.packageName?.takeIf { it.isNotBlank() }
            }.toSet()
        }.getOrDefault(emptySet())
    }

    fun getProtectedFromFreezePackages(context: Context): Set<String> {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val protected = HashSet<String>(getProtectedPackages(appContext))
        protected.addAll(FREEZE_EXTRA_STATIC_PROTECTED_PACKAGES)
        protected.add(appContext.packageName)

        // All HOME launchers resolved dynamically (MATCH_ALL + MATCH_DEFAULT_ONLY)
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        protected.addAll(queryActivityPackages(pm, homeIntent, PackageManager.MATCH_ALL))
        protected.addAll(queryActivityPackages(pm, homeIntent, PackageManager.MATCH_DEFAULT_ONLY))

        // Phone, telecom, and emergency dialers resolved dynamically
        val dialIntent = Intent(Intent.ACTION_DIAL)
        protected.addAll(queryActivityPackages(pm, dialIntent, PackageManager.MATCH_ALL))
        protected.addAll(queryActivityPackages(pm, dialIntent, PackageManager.MATCH_DEFAULT_ONLY))

        val emergencyDialIntent = Intent(ACTION_EMERGENCY_DIAL)
        protected.addAll(queryActivityPackages(pm, emergencyDialIntent, PackageManager.MATCH_ALL))
        protected.addAll(queryActivityPackages(pm, emergencyDialIntent, PackageManager.MATCH_DEFAULT_ONLY))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                appContext.getSystemService(TelecomManager::class.java)?.systemDialerPackage
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { protected.add(it) }
        }

        // Active WebView provider (GEMINI.md hard invariant)
        runCatching {
            WebView.getCurrentWebViewPackage()?.packageName
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { protected.add(it) }

        // Packages required by AccessibilityWatchdogService (GEMINI.md hard invariant)
        runCatching {
            WatchdogPreferences.getGuardedServicesDirectBoot(appContext).forEach { flattened ->
                ComponentName.unflattenFromString(flattened.trim())
                    ?.packageName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { protected.add(it) }
            }
        }

        return protected
    }

    fun isProtectedFromFreeze(
        context: Context,
        packageName: String,
        protectedSet: Set<String> = getProtectedFromFreezePackages(context)
    ): Boolean {
        return packageName.startsWith("com.sec.android.") || protectedSet.contains(packageName)
    }

    private fun isProtectedFromDpmSuspension(
        packageName: String,
        protectedSet: Set<String>
    ): Boolean {
        if (protectedSet.contains(packageName)) return true
        return packageName.startsWith("com.sec.android.") &&
            !DigitalDetoxMath.isSuspendableSamsungMediaOrBrowser(packageName)
    }

    private fun isSystemPackage(pm: PackageManager, packageName: String): Boolean {
        return try {
            val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, flags)
            }
            (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        } catch (e: Exception) {
            // Fail closed when verifying system-app guard before hiding
            Log.w(TAG, "isSystemPackage($packageName) failed; treating as system app for safety", e)
            true
        }
    }

    fun setPackageHiddenGuarded(
        context: Context,
        packageName: String,
        hidden: Boolean,
        allowSystemApp: Boolean = false
    ): Result<Unit> {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))

        if (!isDeviceOwner(appContext)) {
            Log.w(TAG, "setPackageHiddenGuarded($packageName, hidden=$hidden): FocusLock is not Device Owner")
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }

        if (hidden) {
            if (isProtectedFromFreeze(appContext, packageName)) {
                val msg = "Protected system, launcher, keyboard, dialer, WebView, or watchdog package cannot be frozen: $packageName"
                Log.w(TAG, "setPackageHiddenGuarded refused: $msg")
                return Result.failure(IllegalArgumentException(msg))
            }
            if (!allowSystemApp && isSystemPackage(appContext.packageManager, packageName)) {
                val msg = "System apps cannot be frozen in Step 1: $packageName"
                Log.w(TAG, "setPackageHiddenGuarded refused: $msg")
                return Result.failure(IllegalArgumentException(msg))
            }
        }
        // When hidden == false: NEVER block unhiding (even if protected/system) so recovery always succeeds.

        val admin = getAdminComponent(appContext)
        return try {
            val callReturned = dpm.setApplicationHidden(admin, packageName, hidden)
            val verifiedHidden = dpm.isApplicationHidden(admin, packageName)
            Log.i(
                TAG,
                "setPackageHiddenGuarded($packageName, hidden=$hidden): returned=$callReturned, verifiedHidden=$verifiedHidden"
            )

            if (hidden) {
                if (verifiedHidden) {
                    WatchdogPreferences.addHiddenPackageDirectBoot(appContext, packageName)
                    Result.success(Unit)
                } else {
                    val msg = "Android refused to hide $packageName (returned=$callReturned, verifiedHidden=false)"
                    Log.w(TAG, "setPackageHiddenGuarded: $msg")
                    Result.failure(IllegalStateException(msg))
                }
            } else {
                if (!verifiedHidden) {
                    WatchdogPreferences.removeHiddenPackageDirectBoot(appContext, packageName)
                    Result.success(Unit)
                } else {
                    val msg = "Android refused to unhide $packageName (returned=$callReturned, verifiedHidden=true)"
                    Log.w(TAG, "setPackageHiddenGuarded: $msg")
                    Result.failure(IllegalStateException(msg))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "setPackageHiddenGuarded($packageName, hidden=$hidden) failed", e)
            Result.failure(e)
        }
    }

    fun unhideAllTrackedPackages(context: Context): Result<UnhideAllSummary> {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))

        if (!isDeviceOwner(appContext)) {
            Log.w(TAG, "unhideAllTrackedPackages: FocusLock is not Device Owner")
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }

        val admin = getAdminComponent(appContext)
        val snapshot = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext).toList()
        if (snapshot.isEmpty()) {
            Log.i(TAG, "unhideAllTrackedPackages: no tracked frozen packages")
            return Result.success(UnhideAllSummary())
        }

        val restored = ArrayList<String>(snapshot.size)
        val failed = ArrayList<String>()

        for (pkg in snapshot) {
            try {
                val callReturned = dpm.setApplicationHidden(admin, pkg, false)
                val verifiedHidden = dpm.isApplicationHidden(admin, pkg)
                Log.i(
                    TAG,
                    "unhideAllTrackedPackages($pkg): returned=$callReturned, verifiedHidden=$verifiedHidden"
                )
                if (!verifiedHidden) {
                    restored.add(pkg)
                } else {
                    failed.add(pkg)
                }
            } catch (e: Exception) {
                Log.e(TAG, "unhideAllTrackedPackages($pkg) failed", e)
                failed.add(pkg)
            }
        }

        if (restored.isNotEmpty()) {
            WatchdogPreferences.removeHiddenPackagesDirectBoot(appContext, restored)
        }

        val summary = UnhideAllSummary(restoredPackages = restored, failedPackages = failed)
        Log.i(
            TAG,
            "unhideAllTrackedPackages complete: restored=${restored.size}, failed=${failed.size}"
        )
        return Result.success(summary)
    }

    fun setPackageSuspended(
        context: Context,
        packageName: String,
        suspend: Boolean
    ): Result<Unit> {
        val appContext = context.applicationContext
        if (suspend && isProtectedPackage(appContext, packageName)) {
            return Result.failure(
                IllegalArgumentException("Protected system, keyboard, admin, or launcher package cannot be suspended: $packageName")
            )
        }

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))

        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }

        return try {
            val failed = dpm.setPackagesSuspended(
                getAdminComponent(appContext),
                arrayOf(packageName),
                suspend
            )
            if (failed.isEmpty()) {
                Result.success(Unit)
            } else {
                Result.failure(
                    IllegalStateException("Android refused to ${if (suspend) "suspend" else "unsuspend"} $packageName")
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Raw DevicePolicyManager package suspension/unsuspension helper for non-manual owners
     * (e.g. [QuickBlockManager] / Dark-Room Guard).
     *
     * Enforces [QuickBlockReconcileMath.HARD_DENYLIST], the `com.sec.android.*` wildcard filter,
     * and dynamic protected-package filters without reading or mutating `userSuspendedPackages`
     * or any Shields manual-suspend state.
     */
    fun applyDpmSuspensionOnly(
        context: Context,
        packages: Collection<String>,
        suspended: Boolean
    ): DpmSuspensionBatchResult {
        val appContext = context.applicationContext
        val normalized = LinkedHashSet<String>(packages.size)
        for (raw in packages) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) normalized.add(trimmed)
        }
        if (normalized.isEmpty()) {
            return DpmSuspensionBatchResult(isDeviceOwner = isDeviceOwner(appContext))
        }

        val protectedSet = HashSet<String>(getProtectedFromFreezePackages(appContext)).apply {
            addAll(QuickBlockReconcileMath.HARD_DENYLIST)
        }
        val safePackages = LinkedHashSet<String>(normalized.size)
        val skippedProtected = LinkedHashSet<String>()
        for (pkg in normalized) {
            if (isProtectedFromDpmSuspension(pkg, protectedSet)) {
                skippedProtected.add(pkg)
            } else {
                safePackages.add(pkg)
            }
        }
        if (safePackages.isEmpty()) {
            return DpmSuspensionBatchResult(
                skippedProtectedPackages = skippedProtected,
                isDeviceOwner = isDeviceOwner(appContext)
            )
        }

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return DpmSuspensionBatchResult(
                failedPackages = safePackages,
                skippedProtectedPackages = skippedProtected,
                isDeviceOwner = false
            )
        if (!dpm.isDeviceOwnerApp(appContext.packageName)) {
            return DpmSuspensionBatchResult(
                failedPackages = safePackages,
                skippedProtectedPackages = skippedProtected,
                isDeviceOwner = false
            )
        }

        return try {
            val failed = dpm.setPackagesSuspended(
                getAdminComponent(appContext),
                safePackages.toTypedArray(),
                suspended
            ).toSet()
            val succeeded = safePackages - failed
            DpmSuspensionBatchResult(
                succeededPackages = succeeded,
                failedPackages = failed,
                skippedProtectedPackages = skippedProtected,
                isDeviceOwner = true
            )
        } catch (e: Exception) {
            Log.w(TAG, "applyDpmSuspensionOnly(suspended=$suspended) failed for ${safePackages.size} pkg(s)", e)
            DpmSuspensionBatchResult(
                failedPackages = safePackages,
                skippedProtectedPackages = skippedProtected,
                isDeviceOwner = true
            )
        }
    }

    fun loadLaunchableApps(context: Context): List<InstalledAppItem> {
        return loadApps(context, includeSystem = false)
    }

    fun loadApps(context: Context, includeSystem: Boolean): List<InstalledAppItem> {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isOwner = dpm?.isDeviceOwnerApp(appContext.packageName) == true
        val admin = if (isOwner) getAdminComponent(appContext) else null
        val protectedForSuspend = getProtectedPackages(appContext)
        val protectedFromFreeze = getProtectedFromFreezePackages(appContext)
        val trackedHiddenPackages = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)

        fun querySuspended(pkg: String): Boolean {
            return if (isOwner && dpm != null && admin != null) {
                try {
                    dpm.isPackageSuspended(admin, pkg)
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
        }

        fun queryHidden(pkg: String): Boolean {
            return if (isOwner && dpm != null && admin != null) {
                try {
                    dpm.isApplicationHidden(admin, pkg)
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
        }

        val results = ArrayList<InstalledAppItem>()
        val seen = HashSet<String>()
        val hiddenQueryFlags =
            PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS

        if (!includeSystem) {
            val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launchIntent,
                    PackageManager.ResolveInfoFlags.of(hiddenQueryFlags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launchIntent, hiddenQueryFlags)
            }

            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName ?: continue
                val hidden = queryHidden(pkg)
                val appFlags = info.activityInfo?.applicationInfo?.flags ?: 0
                if ((appFlags and ApplicationInfo.FLAG_INSTALLED) == 0 && !hidden) continue
                if ((protectedForSuspend.contains(pkg) && !hidden) || !seen.add(pkg)) continue

                val isSystem =
                    (appFlags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val label = runCatching { info.loadLabel(pm)?.toString()?.trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: pkg

                results.add(
                    InstalledAppItem(
                        label = label,
                        packageName = pkg,
                        isSuspended = querySuspended(pkg),
                        isSystemApp = isSystem,
                        isHidden = hidden,
                        isProtectedFromFreeze = isProtectedFromFreeze(appContext, pkg, protectedFromFreeze)
                    )
                )
            }
        } else {
            val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(
                    PackageManager.ApplicationInfoFlags.of(hiddenQueryFlags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(hiddenQueryFlags)
            }

            for (appInfo in installedApps) {
                val pkg = appInfo.packageName ?: continue
                val hidden = queryHidden(pkg)
                if ((appInfo.flags and ApplicationInfo.FLAG_INSTALLED) == 0 && !hidden) continue
                if ((protectedForSuspend.contains(pkg) && !hidden) || !seen.add(pkg)) continue

                // Skip resource-only overlays / RROs that contain no executable code unless hidden
                if ((appInfo.flags and ApplicationInfo.FLAG_HAS_CODE) == 0 && !hidden) continue

                val suspended = querySuspended(pkg)
                // Skip disabled system stubs unless already suspended or hidden
                if (!appInfo.enabled && !suspended && !hidden) continue

                val isSystem =
                    (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val label = runCatching { appInfo.loadLabel(pm)?.toString()?.trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: pkg

                results.add(
                    InstalledAppItem(
                        label = label,
                        packageName = pkg,
                        isSuspended = suspended,
                        isSystemApp = isSystem,
                        isHidden = hidden,
                        isProtectedFromFreeze = isProtectedFromFreeze(appContext, pkg, protectedFromFreeze)
                    )
                )
            }
        }

        // Explicitly merge tracked hiddenPackages so frozen apps stay visible even if omitted by PM queries
        for (trackedPkg in trackedHiddenPackages) {
            if (!seen.add(trackedPkg)) continue
            val hidden = queryHidden(trackedPkg)
            val appInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(
                        trackedPkg,
                        PackageManager.ApplicationInfoFlags.of(hiddenQueryFlags.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(trackedPkg, hiddenQueryFlags)
                }
            }.getOrNull()
            val flags = appInfo?.flags ?: 0
            val isSystem =
                (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val label = runCatching { appInfo?.loadLabel(pm)?.toString()?.trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: trackedPkg

            results.add(
                InstalledAppItem(
                    label = label,
                    packageName = trackedPkg,
                    isSuspended = querySuspended(trackedPkg),
                    isSystemApp = isSystem,
                    isHidden = hidden,
                    isProtectedFromFreeze = isProtectedFromFreeze(appContext, trackedPkg, protectedFromFreeze)
                )
            )
        }

        return results.sortedWith(
            compareByDescending<InstalledAppItem> { it.isHidden }
                .thenByDescending { it.isSuspended }
                .thenBy { it.label.lowercase() }
        )
    }
}
