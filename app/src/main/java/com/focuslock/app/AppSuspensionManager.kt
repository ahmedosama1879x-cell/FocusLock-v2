package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable

@Immutable
data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val isSuspended: Boolean
)

object AppSuspensionManager {

    private val STATIC_PROTECTED_PACKAGES = setOf(
        "com.android.settings",
        "com.android.systemui",
        "com.android.phone",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui"
    )

    fun getAdminComponent(context: Context): ComponentName {
        return ComponentName(context.applicationContext, DeviceOwnerReceiver::class.java)
    }

    fun isDeviceOwner(context: Context): Boolean {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        return dpm?.isDeviceOwnerApp(appContext.packageName) == true
    }

    private fun getDefaultLauncherPackage(context: Context): String? {
        val pm = context.applicationContext.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName
    }

    private fun isProtectedPackage(context: Context, packageName: String): Boolean {
        val appContext = context.applicationContext
        if (packageName == appContext.packageName) return true
        if (STATIC_PROTECTED_PACKAGES.contains(packageName)) return true
        if (packageName == getDefaultLauncherPackage(appContext)) return true
        return false
    }

    fun setPackageSuspended(
        context: Context,
        packageName: String,
        suspend: Boolean
    ): Result<Unit> {
        val appContext = context.applicationContext
        if (suspend && isProtectedPackage(appContext, packageName)) {
            return Result.failure(
                IllegalArgumentException("Protected system or active launcher package cannot be suspended: $packageName")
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
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launchIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launchIntent, 0)
        }

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isOwner = dpm?.isDeviceOwnerApp(appContext.packageName) == true
        val admin = if (isOwner) getAdminComponent(appContext) else null
        val selfPkg = appContext.packageName
        val defaultLauncher = getDefaultLauncherPackage(appContext)

        val seen = HashSet<String>(resolveInfos.size)
        val results = ArrayList<InstalledAppItem>(resolveInfos.size)

        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (
                pkg == selfPkg ||
                pkg == defaultLauncher ||
                STATIC_PROTECTED_PACKAGES.contains(pkg) ||
                !seen.add(pkg)
            ) {
                continue
            }

            val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            val suspended = if (isOwner && dpm != null && admin != null) {
                try {
                    dpm.isPackageSuspended(admin, pkg)
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }

            results.add(
                InstalledAppItem(
                    label = label,
                    packageName = pkg,
                    isSuspended = suspended
                )
            )
        }

        return results.sortedWith(
            compareByDescending<InstalledAppItem> { it.isSuspended }
                .thenBy { it.label.lowercase() }
        )
    }
}
