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
import androidx.compose.runtime.Immutable

@Immutable
data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val isSuspended: Boolean,
    val isSystemApp: Boolean = false
)

@Immutable
data class DeviceLockState(
    val installLocked: Boolean = false,
    val uninstallLocked: Boolean = false
)

object AppSuspensionManager {

    private const val TAG = "FocusLock"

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

    fun loadLaunchableApps(context: Context): List<InstalledAppItem> {
        return loadApps(context, includeSystem = false)
    }

    fun loadApps(context: Context, includeSystem: Boolean): List<InstalledAppItem> {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isOwner = dpm?.isDeviceOwnerApp(appContext.packageName) == true
        val admin = if (isOwner) getAdminComponent(appContext) else null
        val protectedPackages = getProtectedPackages(appContext)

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

        val results = ArrayList<InstalledAppItem>()

        if (!includeSystem) {
            val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launchIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launchIntent, 0)
            }

            val seen = HashSet<String>(resolveInfos.size)
            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (protectedPackages.contains(pkg) || !seen.add(pkg)) continue

                val flags = info.activityInfo?.applicationInfo?.flags ?: 0
                val isSystem =
                    (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val label = runCatching { info.loadLabel(pm)?.toString()?.trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: pkg

                results.add(
                    InstalledAppItem(
                        label = label,
                        packageName = pkg,
                        isSuspended = querySuspended(pkg),
                        isSystemApp = isSystem
                    )
                )
            }
        } else {
            val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }

            val seen = HashSet<String>(installedApps.size)
            for (appInfo in installedApps) {
                val pkg = appInfo.packageName ?: continue
                if (protectedPackages.contains(pkg) || !seen.add(pkg)) continue

                // Skip resource-only overlays / RROs that contain no executable code
                if ((appInfo.flags and ApplicationInfo.FLAG_HAS_CODE) == 0) continue

                val suspended = querySuspended(pkg)
                // Skip disabled system stubs unless already suspended
                if (!appInfo.enabled && !suspended) continue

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
                        isSystemApp = isSystem
                    )
                )
            }
        }

        return results.sortedWith(
            compareByDescending<InstalledAppItem> { it.isSuspended }
                .thenBy { it.label.lowercase() }
        )
    }
}
