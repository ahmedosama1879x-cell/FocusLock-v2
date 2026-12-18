package com.focuslock.app

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.util.Locale

@Immutable
data class CompanionAppCandidate(
    val packageName: String,
    val label: String,
    val isInstalled: Boolean,
    val isRecommendedCompanion: Boolean,
    val isSelected: Boolean,
    val isActivelyShielded: Boolean
)

@Immutable
data class SystemPolicyStatus(
    val autoTimeEnabled: Boolean = false,
    val autoTimeZoneEnabled: Boolean = false,
    val dateTimeRestricted: Boolean = false,
    val dateTimeOwnRestricted: Boolean = false,
    val addUserRestricted: Boolean = false,
    val addUserOwnRestricted: Boolean = false,
    val addPrivateProfileRestricted: Boolean = false,
    val privateProfileOwnRestricted: Boolean = false,
    val isApi35OrHigher: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM,
    val userControlSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
    val focusLockUserControlDisabled: Boolean = false,
    val userControlLockPrefEnabled: Boolean = false,
    val userControlDisabledPackages: List<String> = emptyList(),
    val companionShieldPrefEnabled: Boolean = false,
    val protectedCompanionPackages: Set<String> = emptySet(),
    val companionCandidates: List<CompanionAppCandidate> = emptyList(),
    val activeShieldedCompanionPackages: List<String> = emptyList(),
    val adbRestricted: Boolean = false,
    val safeBootRestricted: Boolean = false,
    val adbOwnRestricted: Boolean = false,
    val safeBootOwnRestricted: Boolean = false,
    val installRestricted: Boolean = false,
    val installOwnRestricted: Boolean = false,
    val uninstallRestricted: Boolean = false,
    val uninstallOwnRestricted: Boolean = false,
    val focusLockUninstallBlocked: Boolean = false,
    val unknownSourcesSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
    val unknownSourcesRestricted: Boolean = false,
    val unknownSourcesOwnRestricted: Boolean = false,
    val appsControlRestricted: Boolean = false,
    val appsControlOwnRestricted: Boolean = false,
    val activeHomeDisplay: String = "Unset / Resolver",
    val activeHomePackage: String? = null,
    val focusLauncherInstalledAndReady: Boolean = false,
    val launcherLockPrefEnabled: Boolean = false,
    val defaultAppsSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
    val defaultAppsRestricted: Boolean = false,
    val defaultAppsOwnRestricted: Boolean = false,
    val oneUiHomeInstalled: Boolean = false,
    val oneUiHomeSuspended: Boolean = false,
    val settingsGuardAccessibilityEnabled: Boolean = false,
    val watchdogLockPrefEnabled: Boolean = false,
    val overlayGuardLockPrefEnabled: Boolean = false,
    val overlayGuardBlockEntireScreen: Boolean = true,
    val browserDns: BrowserDnsStatus = BrowserDnsStatus()
) {
    val isInstallLockArmed: Boolean
        get() = installOwnRestricted || installRestricted

    val isUninstallLockArmed: Boolean
        get() = uninstallOwnRestricted || uninstallRestricted || focusLockUninstallBlocked

    val isTimeTamperLockArmed: Boolean
        get() = dateTimeOwnRestricted || dateTimeRestricted

    val isUserControlLockArmed: Boolean
        get() = if (companionShieldPrefEnabled || activeShieldedCompanionPackages.isNotEmpty()) {
            userControlLockPrefEnabled && focusLockUserControlDisabled
        } else {
            focusLockUserControlDisabled
        }

    val isCompanionShieldLockArmed: Boolean
        get() = activeShieldedCompanionPackages.isNotEmpty()

    val isWatchdogLockArmed: Boolean
        get() = watchdogLockPrefEnabled

    val isOverlayGuardLockArmed: Boolean
        get() = overlayGuardLockPrefEnabled

    val isProfileBlockArmed: Boolean
        get() = addUserOwnRestricted || addUserRestricted ||
            (isApi35OrHigher && privateProfileOwnRestricted)

    val isSafeBootLockArmed: Boolean
        get() = safeBootOwnRestricted || safeBootRestricted

    val isAdbLockArmed: Boolean
        get() = adbOwnRestricted || adbRestricted

    val isUnknownSourcesLockArmed: Boolean
        get() = unknownSourcesSupported && (unknownSourcesOwnRestricted || unknownSourcesRestricted)

    val isAppsControlLockArmed: Boolean
        get() = appsControlOwnRestricted || appsControlRestricted

    val isLauncherLockArmed: Boolean
        get() = launcherLockPrefEnabled &&
            focusLauncherInstalledAndReady &&
            activeHomePackage == SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE

    val isDefaultAppsLockArmed: Boolean
        get() = defaultAppsSupported && (defaultAppsOwnRestricted || defaultAppsRestricted)

    val isRecentsLockArmed: Boolean
        get() = oneUiHomeSuspended

    val isBrowserLockArmed: Boolean
        get() = browserDns.isBrowserLockArmed

    val isChromePolicyLockArmed: Boolean
        get() = browserDns.isChromePolicyLockArmed

    val isDnsLockArmed: Boolean
        get() = browserDns.isDnsLockArmed
}

@Immutable
data class SystemPolicyResult(
    val success: Boolean,
    val status: SystemPolicyStatus,
    val errorMessage: String? = null
)

object SystemPolicyManager {

    private const val TAG = "FocusLock"
    const val FOCUS_LAUNCHER_PACKAGE = "com.focus.launcher"
    const val ONE_UI_HOME_PACKAGE = "com.sec.android.app.launcher"

    private fun buildHomeIntent(): Intent {
        return Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
    }

    fun getSystemPolicyStatus(context: Context): SystemPolicyStatus {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val um = appContext.getSystemService(UserManager::class.java)
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
        val isApi29 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val isApi30 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val isApi34 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val isApi35 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

        val ownRestrictions = if (isOwner && dpm != null && admin != null) {
            runCatching { dpm.getUserRestrictions(admin) }.getOrNull()
        } else {
            null
        }

        val dateTimeRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME) == true
        }.getOrDefault(false)

        val dateTimeOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false) == true

        val addUserRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_ADD_USER) == true
        }.getOrDefault(false)

        val addUserOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_ADD_USER, false) == true

        val addPrivateProfileRestricted = if (isApi35) {
            runCatching {
                um?.hasUserRestriction(UserManager.DISALLOW_ADD_PRIVATE_PROFILE) == true
            }.getOrDefault(false)
        } else {
            false
        }

        val privateProfileOwnRestricted = if (isApi35) {
            ownRestrictions?.getBoolean(UserManager.DISALLOW_ADD_PRIVATE_PROFILE, false) == true
        } else {
            false
        }

        val adbRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES) == true
        }.getOrDefault(false)

        val safeBootRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_SAFE_BOOT) == true
        }.getOrDefault(false)

        val adbOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_DEBUGGING_FEATURES, false) == true

        val safeBootOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false) == true

        val unknownSourcesRestricted = if (isApi29) {
            runCatching {
                um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) == true
            }.getOrDefault(false)
        } else {
            false
        }

        val unknownSourcesOwnRestricted = if (isApi29) {
            ownRestrictions?.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, false) == true
        } else {
            false
        }

        val appsControlRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_APPS_CONTROL) == true
        }.getOrDefault(false)

        val appsControlOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false) == true

        val installRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == true
        }.getOrDefault(false)

        val installOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_INSTALL_APPS, false) == true

        val uninstallRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_UNINSTALL_APPS) == true
        }.getOrDefault(false)

        val uninstallOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_UNINSTALL_APPS, false) == true

        val focusLockUninstallBlocked = if (isOwner && dpm != null && admin != null) {
            runCatching { dpm.isUninstallBlocked(admin, appContext.packageName) }.getOrDefault(false)
        } else {
            false
        }

        val autoTimeEnabled = if (isApi30 && isOwner && dpm != null && admin != null) {
            runCatching { dpm.getAutoTimeEnabled(admin) }.getOrDefault(false)
        } else {
            false
        }

        val autoTimeZoneEnabled = if (isApi30 && isOwner && dpm != null && admin != null) {
            runCatching { dpm.getAutoTimeZoneEnabled(admin) }.getOrDefault(false)
        } else {
            false
        }

        val userControlDisabledPackages = if (isApi30 && isOwner && dpm != null && admin != null) {
            runCatching {
                dpm.getUserControlDisabledPackages(admin)?.toList().orEmpty()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val userControlDisabledSet = userControlDisabledPackages.toSet()

        val focusLockUserControlDisabled = userControlDisabledSet.contains(appContext.packageName)
        val userControlLockPrefEnabled = WatchdogPreferences.isUserControlLockEnabledDirectBoot(appContext)
        val companionShieldPrefEnabled = WatchdogPreferences.isCompanionShieldLockEnabledDirectBoot(appContext)
        val protectedCompanionPackages = WatchdogPreferences.getProtectedCompanionPackagesDirectBoot(appContext)
            .filter { it.isNotBlank() && it != appContext.packageName }
            .toSet()
        val companionCandidates = loadCompanionCandidates(
            appContext = appContext,
            pm = pm,
            selectedPackages = protectedCompanionPackages,
            userControlDisabledSet = userControlDisabledSet,
            dpm = dpm,
            admin = admin
        )
        val activeShieldedCompanionPackages = companionCandidates
            .filter { it.isInstalled && it.isActivelyShielded }
            .map { it.packageName }

        val (activeHomeDisplay, activeHomePkg) =
            BrowserDnsPolicyManager.resolveDefaultAppDisplay(pm, buildHomeIntent())
        val focusEnabled = BrowserDnsPolicyManager.isPackageInstalledAndEnabled(pm, FOCUS_LAUNCHER_PACKAGE)
        val (focusHidden, focusSuspended) = BrowserDnsPolicyManager.isPackageHiddenOrSuspended(
            dpm,
            admin,
            FOCUS_LAUNCHER_PACKAGE
        )
        val focusLauncherReady = focusEnabled && !focusHidden && !focusSuspended
        val launcherLockPrefEnabled = WatchdogPreferences.isLauncherLockEnabledDirectBoot(appContext)

        val defaultAppsRestricted = if (isApi34) {
            runCatching {
                um?.hasUserRestriction(UserManager.DISALLOW_CONFIG_DEFAULT_APPS) == true
            }.getOrDefault(false)
        } else {
            false
        }
        val defaultAppsOwnRestricted = if (isApi34) {
            ownRestrictions?.getBoolean(UserManager.DISALLOW_CONFIG_DEFAULT_APPS, false) == true
        } else {
            false
        }

        val oneUiHomeInstalled = BrowserDnsPolicyManager.isPackageInstalled(pm, ONE_UI_HOME_PACKAGE)
        val oneUiHomeSuspended = if (isOwner && dpm != null && admin != null && oneUiHomeInstalled) {
            runCatching { dpm.isPackageSuspended(admin, ONE_UI_HOME_PACKAGE) }.getOrDefault(false)
        } else {
            false
        }

        val settingsGuardEnabled = SettingsGuardAccessibilityService.isServiceEnabledInSettings(appContext)
        val watchdogLockPrefEnabled = WatchdogPreferences.isWatchdogLockEnabledDirectBoot(appContext)
        val overlayGuardLockPrefEnabled = WatchdogPreferences.isOverlayGuardLockEnabledDirectBoot(appContext)
        val overlayGuardBlockEntireScreen = WatchdogPreferences.isOverlayGuardBlockEntireScreenDirectBoot(appContext)

        val browserDnsStatus = BrowserDnsPolicyManager.getBrowserDnsStatus(appContext)

        return SystemPolicyStatus(
            autoTimeEnabled = autoTimeEnabled,
            autoTimeZoneEnabled = autoTimeZoneEnabled,
            dateTimeRestricted = dateTimeRestricted,
            dateTimeOwnRestricted = dateTimeOwnRestricted,
            addUserRestricted = addUserRestricted,
            addUserOwnRestricted = addUserOwnRestricted,
            addPrivateProfileRestricted = addPrivateProfileRestricted,
            privateProfileOwnRestricted = privateProfileOwnRestricted,
            isApi35OrHigher = isApi35,
            userControlSupported = isApi30,
            focusLockUserControlDisabled = focusLockUserControlDisabled,
            userControlLockPrefEnabled = userControlLockPrefEnabled,
            userControlDisabledPackages = userControlDisabledPackages,
            companionShieldPrefEnabled = companionShieldPrefEnabled,
            protectedCompanionPackages = protectedCompanionPackages,
            companionCandidates = companionCandidates,
            activeShieldedCompanionPackages = activeShieldedCompanionPackages,
            adbRestricted = adbRestricted,
            safeBootRestricted = safeBootRestricted,
            adbOwnRestricted = adbOwnRestricted,
            safeBootOwnRestricted = safeBootOwnRestricted,
            installRestricted = installRestricted,
            installOwnRestricted = installOwnRestricted,
            uninstallRestricted = uninstallRestricted,
            uninstallOwnRestricted = uninstallOwnRestricted,
            focusLockUninstallBlocked = focusLockUninstallBlocked,
            unknownSourcesSupported = isApi29,
            unknownSourcesRestricted = unknownSourcesRestricted,
            unknownSourcesOwnRestricted = unknownSourcesOwnRestricted,
            appsControlRestricted = appsControlRestricted,
            appsControlOwnRestricted = appsControlOwnRestricted,
            activeHomeDisplay = activeHomeDisplay,
            activeHomePackage = activeHomePkg,
            focusLauncherInstalledAndReady = focusLauncherReady,
            launcherLockPrefEnabled = launcherLockPrefEnabled,
            defaultAppsSupported = isApi34,
            defaultAppsRestricted = defaultAppsRestricted,
            defaultAppsOwnRestricted = defaultAppsOwnRestricted,
            oneUiHomeInstalled = oneUiHomeInstalled,
            oneUiHomeSuspended = oneUiHomeSuspended,
            settingsGuardAccessibilityEnabled = settingsGuardEnabled,
            watchdogLockPrefEnabled = watchdogLockPrefEnabled,
            overlayGuardLockPrefEnabled = overlayGuardLockPrefEnabled,
            overlayGuardBlockEntireScreen = overlayGuardBlockEntireScreen,
            browserDns = browserDnsStatus
        )
    }

    private fun loadCompanionCandidates(
        appContext: Context,
        pm: PackageManager,
        selectedPackages: Set<String>,
        userControlDisabledSet: Set<String>,
        dpm: DevicePolicyManager?,
        admin: ComponentName?
    ): List<CompanionAppCandidate> {
        val selfPkg = appContext.packageName
        val installedApps = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())

        val seen = HashSet<String>()
        val candidates = ArrayList<CompanionAppCandidate>()

        for (appInfo in installedApps) {
            val pkg = appInfo.packageName ?: continue
            if (pkg.isBlank() || pkg == selfPkg) continue
            if ((appInfo.flags and ApplicationInfo.FLAG_INSTALLED) == 0) continue
            val isSystem =
                (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val isSelected = selectedPackages.contains(pkg)
            val isFocusLauncher = pkg == FOCUS_LAUNCHER_PACKAGE
            if (isSystem && !isFocusLauncher && !isSelected) continue
            if (!seen.add(pkg)) continue

            val label = runCatching { pm.getApplicationLabel(appInfo)?.toString()?.trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: pkg
            val uninstallBlocked = if (dpm != null && admin != null) {
                runCatching { dpm.isUninstallBlocked(admin, pkg) }.getOrDefault(false)
            } else {
                false
            }
            val activelyShielded = isSelected && (uninstallBlocked || userControlDisabledSet.contains(pkg))
            candidates.add(
                CompanionAppCandidate(
                    packageName = pkg,
                    label = label,
                    isInstalled = true,
                    isRecommendedCompanion = isFocusLauncher,
                    isSelected = isSelected,
                    isActivelyShielded = activelyShielded
                )
            )
        }

        for (pkg in selectedPackages) {
            if (pkg.isBlank() || pkg == selfPkg || !seen.add(pkg)) continue
            val uninstallBlocked = if (dpm != null && admin != null) {
                runCatching { dpm.isUninstallBlocked(admin, pkg) }.getOrDefault(false)
            } else {
                false
            }
            candidates.add(
                CompanionAppCandidate(
                    packageName = pkg,
                    label = pkg,
                    isInstalled = false,
                    isRecommendedCompanion = pkg == FOCUS_LAUNCHER_PACKAGE,
                    isSelected = true,
                    isActivelyShielded = uninstallBlocked || userControlDisabledSet.contains(pkg)
                )
            )
        }

        return candidates.sortedWith(
            compareByDescending<CompanionAppCandidate> { it.isRecommendedCompanion }
                .thenByDescending { it.isActivelyShielded }
                .thenByDescending { it.isSelected }
                .thenBy { it.label.lowercase(Locale.US) }
        )
    }

    fun getActiveLockKeys(
        status: SystemPolicyStatus,
        bootShieldEnabled: Boolean,
        hideBootShieldExitButton: Boolean
    ): Set<String> {
        val active = LinkedHashSet<String>()
        if (status.isInstallLockArmed) active.add(CooldownManager.LOCK_KEY_INSTALL)
        if (status.isUninstallLockArmed) active.add(CooldownManager.LOCK_KEY_UNINSTALL)
        if (bootShieldEnabled) active.add(CooldownManager.LOCK_KEY_BOOT_SHIELD)
        if (status.isTimeTamperLockArmed) active.add(CooldownManager.LOCK_KEY_TIME_TAMPER)
        if (status.isUserControlLockArmed) active.add(CooldownManager.LOCK_KEY_USER_CONTROL)
        if (status.isCompanionShieldLockArmed) active.add(CooldownManager.LOCK_KEY_COMPANION_SHIELD)
        if (status.isWatchdogLockArmed) active.add(CooldownManager.LOCK_KEY_WATCHDOG)
        if (status.isOverlayGuardLockArmed) active.add(CooldownManager.LOCK_KEY_OVERLAY_GUARD)
        if (hideBootShieldExitButton) active.add(CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)
        if (status.isProfileBlockArmed) active.add(CooldownManager.LOCK_KEY_PROFILE)
        if (status.isSafeBootLockArmed) active.add(CooldownManager.LOCK_KEY_SAFE_BOOT)
        if (status.isAdbLockArmed) active.add(CooldownManager.LOCK_KEY_ADB)
        if (status.isUnknownSourcesLockArmed) active.add(CooldownManager.LOCK_KEY_UNKNOWN_SOURCES)
        if (status.isAppsControlLockArmed) active.add(CooldownManager.LOCK_KEY_APPS_CONTROL)
        if (status.isLauncherLockArmed) active.add(CooldownManager.LOCK_KEY_LAUNCHER)
        if (status.isDefaultAppsLockArmed) active.add(CooldownManager.LOCK_KEY_DEFAULT_APPS)
        if (status.isRecentsLockArmed) active.add(CooldownManager.LOCK_KEY_RECENTS)
        if (status.isBrowserLockArmed) active.add(CooldownManager.LOCK_KEY_BROWSER)
        if (status.isChromePolicyLockArmed) active.add(CooldownManager.LOCK_KEY_CHROME_POLICY)
        if (status.isDnsLockArmed) active.add(CooldownManager.LOCK_KEY_DNS)
        return active
    }

    fun setTimeTamperLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setTimeTamperLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setTimeTamperLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Force automatic network time & timezone when locking; leave them ON when unlocking
            try {
                dpm.setAutoTimeEnabled(admin, true)
            } catch (e: Exception) {
                Log.e(TAG, "setTimeTamperLock: setAutoTimeEnabled(true) failed", e)
                errors.add("setAutoTimeEnabled: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }
            try {
                dpm.setAutoTimeZoneEnabled(admin, true)
            } catch (e: Exception) {
                Log.e(TAG, "setTimeTamperLock: setAutoTimeZoneEnabled(true) failed", e)
                errors.add("setAutoTimeZoneEnabled: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setTimeTamperLock($enabled): DISALLOW_CONFIG_DATE_TIME update failed", e)
            errors.add("DISALLOW_CONFIG_DATE_TIME: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val restrictionVerified = verified.dateTimeRestricted == enabled
        if (restrictionVerified) {
            WatchdogPreferences.setTimeTamperLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected dateTimeRestricted=$enabled, actual=${verified.dateTimeRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setTimeTamperLock(enabled=$enabled): dateTimeRestricted=${verified.dateTimeRestricted}, " +
                "autoTime=${verified.autoTimeEnabled}, autoTimeZone=${verified.autoTimeZoneEnabled}, " +
                "error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = restrictionVerified && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setProfileCreationBlocked(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setProfileCreationBlocked($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setProfileCreationBlocked($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        // Apply/clear DISALLOW_ADD_USER independently
        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_ADD_USER)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADD_USER)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setProfileCreationBlocked($enabled): DISALLOW_ADD_USER update failed", e)
            errors.add("DISALLOW_ADD_USER: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        // Apply/clear DISALLOW_ADD_PRIVATE_PROFILE independently on Android 15 (API 35+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                if (enabled) {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_ADD_PRIVATE_PROFILE)
                } else {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADD_PRIVATE_PROFILE)
                }
            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "setProfileCreationBlocked($enabled): DISALLOW_ADD_PRIVATE_PROFILE update failed",
                    e
                )
                errors.add("DISALLOW_ADD_PRIVATE_PROFILE: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }

        val verified = getSystemPolicyStatus(appContext)
        val addUserMatches = verified.addUserRestricted == enabled
        // On Android 15 Device Owner devices, the OS may keep effective DISALLOW_ADD_PRIVATE_PROFILE true
        // even after FocusLock clears its own restriction; check FocusLock's own admin bundle on clear.
        val privateProfileMatches = if (!verified.isApi35OrHigher) {
            true
        } else if (enabled) {
            verified.privateProfileOwnRestricted && verified.addPrivateProfileRestricted
        } else {
            !verified.privateProfileOwnRestricted
        }

        if (!addUserMatches) {
            errors.add(
                "Verification mismatch: expected addUserRestricted=$enabled, actual=${verified.addUserRestricted}"
            )
        }
        if (!privateProfileMatches) {
            errors.add(
                "Verification mismatch: expected privateProfileOwnRestricted=$enabled, " +
                    "actualOwn=${verified.privateProfileOwnRestricted}, " +
                    "actualEffective=${verified.addPrivateProfileRestricted}"
            )
        }

        if (addUserMatches && privateProfileMatches) {
            WatchdogPreferences.setProfileBlockEnabledDirectBoot(appContext, enabled)
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setProfileCreationBlocked(enabled=$enabled): addUserRestricted=${verified.addUserRestricted}, " +
                "privateProfileOwnRestricted=${verified.privateProfileOwnRestricted}, " +
                "addPrivateProfileRestricted=${verified.addPrivateProfileRestricted}, " +
                "isApi35OrHigher=${verified.isApi35OrHigher}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = addUserMatches && privateProfileMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    private fun reconcileUserControlDisabledPackages(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        userControlLockArmed: Boolean,
        companionShieldArmed: Boolean,
        companionPackages: Set<String> = WatchdogPreferences.getProtectedCompanionPackagesDirectBoot(appContext)
    ): Result<List<String>> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.success(emptyList())
        }
        val selfPkg = appContext.packageName
        val pm = appContext.packageManager
        val desired = LinkedHashSet<String>()
        if (userControlLockArmed || companionShieldArmed) {
            desired.add(selfPkg)
        }
        if (companionShieldArmed) {
            for (pkg in companionPackages) {
                if (pkg.isNotBlank() &&
                    pkg != selfPkg &&
                    BrowserDnsPolicyManager.isPackageInstalled(pm, pkg)
                ) {
                    desired.add(pkg)
                }
            }
        }
        return try {
            dpm.setUserControlDisabledPackages(admin, desired.toList())
            val actual = dpm.getUserControlDisabledPackages(admin)?.toSet().orEmpty()
            if (actual == desired) {
                Result.success(actual.toList())
            } else {
                Result.failure(
                    IllegalStateException(
                        "setUserControlDisabledPackages mismatch: expected=$desired, actual=$actual"
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun setUserControlLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val status = getSystemPolicyStatus(appContext)
            val msg = "Force-Stop & Clear-Data lock requires Android 11 (API 30+)"
            Log.w(TAG, "setUserControlLock($enabled): $msg")
            return SystemPolicyResult(success = false, status = status, errorMessage = msg)
        }

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setUserControlLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setUserControlLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val preStatus = getSystemPolicyStatus(appContext)
        val companionShieldArmed = preStatus.isCompanionShieldLockArmed ||
            preStatus.companionShieldPrefEnabled
        val errors = ArrayList<String>()

        reconcileUserControlDisabledPackages(
            appContext = appContext,
            dpm = dpm,
            admin = admin,
            userControlLockArmed = enabled,
            companionShieldArmed = companionShieldArmed
        ).onSuccess {
            WatchdogPreferences.setUserControlLockEnabledDirectBoot(appContext, enabled)
        }.onFailure { err ->
            Log.e(TAG, "setUserControlLock($enabled) failed", err)
            errors.add("setUserControlDisabledPackages: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val matchesExpected = verified.isUserControlLockArmed == enabled &&
            (!(enabled || companionShieldArmed) || verified.focusLockUserControlDisabled)
        if (!matchesExpected && errors.isEmpty()) {
            errors.add(
                "Verification mismatch: expected isUserControlLockArmed=$enabled, actual=${verified.isUserControlLockArmed}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setUserControlLock(enabled=$enabled): isUserControlLockArmed=${verified.isUserControlLockArmed}, " +
                "packages=${verified.userControlDisabledPackages}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = matchesExpected && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setAdbLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setAdbLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setAdbLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setAdbLock($enabled): DISALLOW_DEBUGGING_FEATURES update failed", e)
            errors.add("DISALLOW_DEBUGGING_FEATURES: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.adbOwnRestricted == enabled
        val effectiveMatches = verified.adbRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setAdbLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected DISALLOW_DEBUGGING_FEATURES=$enabled, " +
                    "own=${verified.adbOwnRestricted}, effective=${verified.adbRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setAdbLock(enabled=$enabled): adbOwnRestricted=${verified.adbOwnRestricted}, " +
                "adbRestricted=${verified.adbRestricted}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setSafeBootLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setSafeBootLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setSafeBootLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setSafeBootLock($enabled): DISALLOW_SAFE_BOOT update failed", e)
            errors.add("DISALLOW_SAFE_BOOT: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.safeBootOwnRestricted == enabled
        val effectiveMatches = verified.safeBootRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setSafeBootLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected DISALLOW_SAFE_BOOT=$enabled, " +
                    "own=${verified.safeBootOwnRestricted}, effective=${verified.safeBootRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setSafeBootLock(enabled=$enabled): safeBootOwnRestricted=${verified.safeBootOwnRestricted}, " +
                "safeBootRestricted=${verified.safeBootRestricted}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setInstallLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setInstallLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setInstallLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val errors = ArrayList<String>()
        AppSuspensionManager.setInstallLocked(appContext, enabled).onFailure { err ->
            Log.e(TAG, "setInstallLock($enabled): DISALLOW_INSTALL_APPS update failed", err)
            errors.add("DISALLOW_INSTALL_APPS: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.installOwnRestricted == enabled
        val effectiveMatches = verified.installRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setInstallLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected DISALLOW_INSTALL_APPS=$enabled, " +
                    "own=${verified.installOwnRestricted}, effective=${verified.installRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setInstallLock(enabled=$enabled): installOwnRestricted=${verified.installOwnRestricted}, " +
                "installRestricted=${verified.installRestricted}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setUninstallLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setUninstallLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "DevicePolicyManager unavailable"
            )
        }

        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setUninstallLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val errors = ArrayList<String>()
        AppSuspensionManager.setUninstallLocked(appContext, enabled).onFailure { err ->
            Log.e(TAG, "setUninstallLock($enabled): DISALLOW_UNINSTALL_APPS/self-block update failed", err)
            errors.add("DISALLOW_UNINSTALL_APPS: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.uninstallOwnRestricted == enabled
        val effectiveMatches = verified.uninstallRestricted == enabled
        val selfBlockMatches = verified.focusLockUninstallBlocked == enabled
        if (ownMatches && effectiveMatches && selfBlockMatches) {
            WatchdogPreferences.setUninstallLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected uninstallLock=$enabled, " +
                    "own=${verified.uninstallOwnRestricted}, effective=${verified.uninstallRestricted}, " +
                    "selfUninstallBlocked=${verified.focusLockUninstallBlocked}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setUninstallLock(enabled=$enabled): uninstallOwnRestricted=${verified.uninstallOwnRestricted}, " +
                "uninstallRestricted=${verified.uninstallRestricted}, " +
                "focusLockUninstallBlocked=${verified.focusLockUninstallBlocked}, error=${errorSummary ?: "none"}"
        )

        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && selfBlockMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    private fun resolveFocusLauncherHomeComponent(pm: PackageManager): ComponentName? {
        val homeIntent = buildHomeIntent()
        val candidates = ArrayList<ResolveInfo>()
        candidates.addAll(
            BrowserDnsPolicyManager.queryIntentActivitiesCompat(
                pm = pm,
                intent = homeIntent,
                flags = PackageManager.MATCH_DEFAULT_ONLY
            )
        )
        if (candidates.none { it.activityInfo?.packageName == FOCUS_LAUNCHER_PACKAGE }) {
            candidates.addAll(
                BrowserDnsPolicyManager.queryIntentActivitiesCompat(
                    pm = pm,
                    intent = homeIntent,
                    flags = PackageManager.MATCH_ALL
                )
            )
        }
        val best = candidates
            .filter { info ->
                val ai = info.activityInfo ?: return@filter false
                ai.packageName == FOCUS_LAUNCHER_PACKAGE &&
                    ai.enabled &&
                    ai.exported &&
                    ai.applicationInfo?.enabled == true &&
                    ai.name.isNotBlank()
            }
            .maxWithOrNull(compareBy<ResolveInfo> { it.priority }.thenBy { it.preferredOrder })
            ?: return null
        val ai = best.activityInfo ?: return null
        return ComponentName(ai.packageName, ai.name)
    }

    fun setLauncherLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setLauncherLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(false, status, "DevicePolicyManager unavailable")
        }
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setLauncherLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(false, status, "FocusLock is not set as Device Owner")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        if (enabled) {
            val focusEnabled = BrowserDnsPolicyManager.isPackageInstalledAndEnabled(
                pm,
                FOCUS_LAUNCHER_PACKAGE
            )
            val (focusHidden, focusSuspended) = BrowserDnsPolicyManager.isPackageHiddenOrSuspended(
                dpm,
                admin,
                FOCUS_LAUNCHER_PACKAGE
            )
            if (!focusEnabled || focusHidden || focusSuspended) {
                val status = getSystemPolicyStatus(appContext)
                return SystemPolicyResult(
                    success = false,
                    status = status,
                    errorMessage = "Install, enable, and unsuspend Focus Launcher ($FOCUS_LAUNCHER_PACKAGE) before locking default launcher."
                )
            }

            val homeComponent = resolveFocusLauncherHomeComponent(pm)
            if (homeComponent == null) {
                val status = getSystemPolicyStatus(appContext)
                return SystemPolicyResult(
                    success = false,
                    status = status,
                    errorMessage = "Could not resolve an exported HOME activity for $FOCUS_LAUNCHER_PACKAGE."
                )
            }

            return try {
                val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(admin, filter, homeComponent)
                val resolvedHomePkg = BrowserDnsPolicyManager.resolveActivityCompat(
                    pm = pm,
                    intent = buildHomeIntent(),
                    flags = PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName
                if (resolvedHomePkg != FOCUS_LAUNCHER_PACKAGE) {
                    runCatching {
                        dpm.clearPackagePersistentPreferredActivities(admin, FOCUS_LAUNCHER_PACKAGE)
                    }
                    WatchdogPreferences.setLauncherLockEnabledDirectBoot(appContext, false)
                    val verified = getSystemPolicyStatus(appContext)
                    val msg = "Verification failed: HOME resolved to ${resolvedHomePkg ?: "Unset"} instead of $FOCUS_LAUNCHER_PACKAGE"
                    Log.e(TAG, "setLauncherLock(true): $msg")
                    SystemPolicyResult(success = false, status = verified, errorMessage = msg)
                } else {
                    WatchdogPreferences.setLauncherLockEnabledDirectBoot(appContext, true)
                    val verified = getSystemPolicyStatus(appContext)
                    Log.i(
                        TAG,
                        "setLauncherLock(true): pinned $homeComponent (activeHome=${verified.activeHomeDisplay})"
                    )
                    SystemPolicyResult(
                        success = verified.isLauncherLockArmed,
                        status = verified,
                        errorMessage = if (verified.isLauncherLockArmed) null else "Launcher lock verification mismatch"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "setLauncherLock(true) failed", e)
                runCatching {
                    dpm.clearPackagePersistentPreferredActivities(admin, FOCUS_LAUNCHER_PACKAGE)
                }
                val status = getSystemPolicyStatus(appContext)
                SystemPolicyResult(
                    success = false,
                    status = status,
                    errorMessage = "Lock Default Launcher failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            }
        } else {
            val oneUiSuspendedNow = runCatching {
                dpm.isPackageSuspended(admin, ONE_UI_HOME_PACKAGE)
            }.getOrDefault(false)
            if (oneUiSuspendedNow) {
                val status = getSystemPolicyStatus(appContext)
                Log.w(TAG, "setLauncherLock(false) blocked by safety interlock: $ONE_UI_HOME_PACKAGE is suspended")
                return SystemPolicyResult(
                    success = false,
                    status = status,
                    errorMessage = "Unlock Block Recent Apps first before releasing the default launcher."
                )
            }

            return try {
                dpm.clearPackagePersistentPreferredActivities(admin, FOCUS_LAUNCHER_PACKAGE)
                WatchdogPreferences.setLauncherLockEnabledDirectBoot(appContext, false)
                val verified = getSystemPolicyStatus(appContext)
                Log.i(
                    TAG,
                    "setLauncherLock(false): cleared persistent preferred launcher (activeHome=${verified.activeHomeDisplay})"
                )
                SystemPolicyResult(
                    success = !verified.isLauncherLockArmed,
                    status = verified,
                    errorMessage = if (!verified.isLauncherLockArmed) null else "Failed to clear default launcher lock"
                )
            } catch (e: Exception) {
                Log.e(TAG, "setLauncherLock(false) failed", e)
                val status = getSystemPolicyStatus(appContext)
                SystemPolicyResult(
                    success = false,
                    status = status,
                    errorMessage = "Unlock Default Launcher failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            }
        }
    }

    fun setDefaultAppsLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "Requires Android 14+ (API 34+)"
            )
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setDefaultAppsLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(false, status, "DevicePolicyManager unavailable")
        }
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setDefaultAppsLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(false, status, "FocusLock is not set as Device Owner")
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val preStatus = getSystemPolicyStatus(appContext)
        val errors = ArrayList<String>()

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DEFAULT_APPS)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DEFAULT_APPS)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setDefaultAppsLock($enabled): DISALLOW_CONFIG_DEFAULT_APPS update failed", e)
            errors.add("DISALLOW_CONFIG_DEFAULT_APPS: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        var verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.defaultAppsOwnRestricted == enabled
        val effectiveMatches = verified.defaultAppsRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setDefaultAppsLockEnabledDirectBoot(appContext, enabled)
        } else {
            if (enabled && !preStatus.defaultAppsOwnRestricted) {
                runCatching {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DEFAULT_APPS)
                }
                verified = getSystemPolicyStatus(appContext)
            }
            errors.add(
                "Verification mismatch: expected DISALLOW_CONFIG_DEFAULT_APPS=$enabled, " +
                    "own=${verified.defaultAppsOwnRestricted}, effective=${verified.defaultAppsRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setDefaultAppsLock(enabled=$enabled): own=${verified.defaultAppsOwnRestricted}, " +
                "effective=${verified.defaultAppsRestricted}, error=${errorSummary ?: "none"}"
        )
        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setRecentsLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            Log.e(TAG, "setRecentsLock($enabled): DevicePolicyManager unavailable")
            return SystemPolicyResult(false, status, "DevicePolicyManager unavailable")
        }
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            Log.w(TAG, "setRecentsLock($enabled): FocusLock is not Device Owner")
            return SystemPolicyResult(false, status, "FocusLock is not set as Device Owner")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val preStatus = getSystemPolicyStatus(appContext)

        if (enabled) {
            // Mandatory 3-point safety gate before suspending One UI Home (com.sec.android.app.launcher)
            val resolvedHomePkg = BrowserDnsPolicyManager.resolveActivityCompat(
                pm = pm,
                intent = buildHomeIntent(),
                flags = PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName
            val launcherPrefArmed = WatchdogPreferences.isLauncherLockEnabledDirectBoot(appContext)

            if (!preStatus.focusLauncherInstalledAndReady ||
                resolvedHomePkg != FOCUS_LAUNCHER_PACKAGE ||
                !launcherPrefArmed
            ) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "Arm Lock Default Launcher ($FOCUS_LAUNCHER_PACKAGE) first before blocking Recent Apps."
                )
            }
            if (CooldownManager.getPendingCooldown(appContext, CooldownManager.LOCK_KEY_LAUNCHER) != null) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "Cancel the pending unlock on Lock Default Launcher before blocking Recent Apps."
                )
            }
            if (!preStatus.oneUiHomeInstalled) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "One UI Home ($ONE_UI_HOME_PACKAGE) is not installed on this device."
                )
            }
        }

        val errors = ArrayList<String>()
        var unappliedPackages: Set<String> = emptySet()
        try {
            unappliedPackages = dpm.setPackagesSuspended(
                admin,
                arrayOf(ONE_UI_HOME_PACKAGE),
                enabled
            )?.toSet() ?: emptySet()
        } catch (e: Exception) {
            Log.e(TAG, "setRecentsLock($enabled): setPackagesSuspended($ONE_UI_HOME_PACKAGE) failed", e)
            errors.add("setPackagesSuspended: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        var verified = getSystemPolicyStatus(appContext)
        val suspendedMatches = !unappliedPackages.contains(ONE_UI_HOME_PACKAGE) &&
            verified.oneUiHomeSuspended == enabled
        if (suspendedMatches && errors.isEmpty()) {
            WatchdogPreferences.setRecentsLockEnabledDirectBoot(appContext, enabled)
        } else {
            if (enabled && !preStatus.oneUiHomeSuspended && verified.oneUiHomeSuspended) {
                runCatching {
                    dpm.setPackagesSuspended(admin, arrayOf(ONE_UI_HOME_PACKAGE), false)
                }
                verified = getSystemPolicyStatus(appContext)
            }
            if (!suspendedMatches) {
                errors.add(
                    "Verification mismatch: expected $ONE_UI_HOME_PACKAGE suspended=$enabled, " +
                        "actual=${verified.oneUiHomeSuspended}, unapplied=$unappliedPackages"
                )
            }
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setRecentsLock(enabled=$enabled): oneUiHomeSuspended=${verified.oneUiHomeSuspended}, " +
                "unapplied=$unappliedPackages, error=${errorSummary ?: "none"}"
        )
        return SystemPolicyResult(
            success = suspendedMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun updateProtectedCompanions(
        context: Context,
        proposedPackages: Set<String>
    ): SystemPolicyResult {
        val appContext = context.applicationContext
        val selfPkg = appContext.packageName
        val pm = appContext.packageManager
        val cleaned = proposedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPkg }
            .toSet()

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
        val preStatus = getSystemPolicyStatus(appContext)
        val coolingDown = CooldownManager.getPendingCooldown(
            appContext,
            CooldownManager.LOCK_KEY_COMPANION_SHIELD
        ) != null

        if (preStatus.isCompanionShieldLockArmed || coolingDown) {
            val currentSaved = WatchdogPreferences.getProtectedCompanionPackagesDirectBoot(appContext)
                .filter { it.isNotBlank() && it != selfPkg }
                .toSet()
            if (!cleaned.containsAll(currentSaved)) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "Cannot remove protected companion apps while Companion App Bundle Shield is active or cooling down."
                )
            }
            if (!isOwner || dpm == null || admin == null) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "FocusLock is not set as Device Owner"
                )
            }
            val newlyAddedInstalled = (cleaned - currentSaved).filter { pkg ->
                BrowserDnsPolicyManager.isPackageInstalled(pm, pkg)
            }
            val newlyBlocked = ArrayList<String>()
            val errors = ArrayList<String>()
            for (pkg in newlyAddedInstalled) {
                try {
                    val wasBlocked = runCatching { dpm.isUninstallBlocked(admin, pkg) }.getOrDefault(false)
                    dpm.setUninstallBlocked(admin, pkg, true)
                    if (!dpm.isUninstallBlocked(admin, pkg)) {
                        errors.add("Failed to block uninstall for $pkg")
                    } else if (!wasBlocked) {
                        newlyBlocked.add(pkg)
                    }
                } catch (e: Exception) {
                    errors.add("setUninstallBlocked($pkg): ${e.localizedMessage ?: e.javaClass.simpleName}")
                }
            }
            if (errors.isEmpty()) {
                val userControlArmed = preStatus.isUserControlLockArmed
                reconcileUserControlDisabledPackages(
                    appContext = appContext,
                    dpm = dpm,
                    admin = admin,
                    userControlLockArmed = userControlArmed,
                    companionShieldArmed = true,
                    companionPackages = cleaned
                ).onFailure { err ->
                    errors.add(err.localizedMessage ?: "Failed to update userControlDisabledPackages")
                }
            }
            if (errors.isNotEmpty()) {
                for (pkg in newlyBlocked) {
                    runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
                }
                return SystemPolicyResult(
                    success = false,
                    status = getSystemPolicyStatus(appContext),
                    errorMessage = errors.joinToString("; ")
                )
            }
            WatchdogPreferences.setProtectedCompanionPackagesDirectBoot(appContext, cleaned)
            val verified = getSystemPolicyStatus(appContext)
            Log.i(TAG, "updateProtectedCompanions (one-way while armed): added=$newlyAddedInstalled, total=${cleaned.size}")
            return SystemPolicyResult(success = true, status = verified)
        } else {
            val saved = WatchdogPreferences.setProtectedCompanionPackagesDirectBoot(appContext, cleaned)
            val verified = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(
                success = saved,
                status = verified,
                errorMessage = if (saved) null else "Failed to persist protected companion selection."
            )
        }
    }

    fun setCompanionShieldLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val selfPkg = appContext.packageName
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(false, status, "DevicePolicyManager unavailable")
        }
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(false, status, "FocusLock is not set as Device Owner")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val preStatus = getSystemPolicyStatus(appContext)
        val savedCompanions = WatchdogPreferences.getProtectedCompanionPackagesDirectBoot(appContext)
            .filter { it.isNotBlank() && it != selfPkg }
            .toSet()
        val installedCompanions = savedCompanions.filter { pkg ->
            BrowserDnsPolicyManager.isPackageInstalled(pm, pkg)
        }.toSet()
        val isApi30 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        if (enabled) {
            if (installedCompanions.isEmpty()) {
                return SystemPolicyResult(
                    success = false,
                    status = preStatus,
                    errorMessage = "Select at least one companion app (e.g., Focus Launcher) first."
                )
            }
            val preUninstallBlocked = installedCompanions.associateWith { pkg ->
                runCatching { dpm.isUninstallBlocked(admin, pkg) }.getOrDefault(false)
            }
            val preUserControlList = if (isApi30) {
                runCatching { dpm.getUserControlDisabledPackages(admin)?.toList().orEmpty() }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val errors = ArrayList<String>()

            for (pkg in installedCompanions) {
                try {
                    dpm.setUninstallBlocked(admin, pkg, true)
                    if (!dpm.isUninstallBlocked(admin, pkg)) {
                        errors.add("setUninstallBlocked verification failed for $pkg")
                    }
                } catch (e: Exception) {
                    errors.add("setUninstallBlocked($pkg): ${e.localizedMessage ?: e.javaClass.simpleName}")
                }
            }

            if (errors.isEmpty()) {
                val userControlArmed = preStatus.isUserControlLockArmed
                reconcileUserControlDisabledPackages(
                    appContext = appContext,
                    dpm = dpm,
                    admin = admin,
                    userControlLockArmed = userControlArmed,
                    companionShieldArmed = true,
                    companionPackages = installedCompanions
                ).onFailure { err ->
                    errors.add(err.localizedMessage ?: "Failed to update userControlDisabledPackages")
                }
            }

            if (errors.isNotEmpty()) {
                for (pkg in installedCompanions) {
                    if (preUninstallBlocked[pkg] != true) {
                        runCatching { dpm.setUninstallBlocked(admin, pkg, false) }
                    }
                }
                if (isApi30) {
                    runCatching { dpm.setUserControlDisabledPackages(admin, preUserControlList) }
                }
                val rollbackStatus = getSystemPolicyStatus(appContext)
                return SystemPolicyResult(
                    success = false,
                    status = rollbackStatus,
                    errorMessage = errors.joinToString("; ")
                )
            }

            WatchdogPreferences.setCompanionShieldLockEnabledDirectBoot(appContext, true)
            val verified = getSystemPolicyStatus(appContext)
            Log.i(TAG, "setCompanionShieldLock(true): shielded=${verified.activeShieldedCompanionPackages}")
            return SystemPolicyResult(
                success = verified.isCompanionShieldLockArmed,
                status = verified,
                errorMessage = if (verified.isCompanionShieldLockArmed) null else "Companion shield verification failed"
            )
        } else {
            val errors = ArrayList<String>()
            for (pkg in installedCompanions) {
                if (pkg == selfPkg) continue
                try {
                    dpm.setUninstallBlocked(admin, pkg, false)
                    if (dpm.isUninstallBlocked(admin, pkg)) {
                        errors.add("Failed to clear uninstall block for $pkg")
                    }
                } catch (e: Exception) {
                    errors.add("setUninstallBlocked($pkg, false): ${e.localizedMessage ?: e.javaClass.simpleName}")
                }
            }

            val userControlArmed = preStatus.isUserControlLockArmed
            reconcileUserControlDisabledPackages(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                userControlLockArmed = userControlArmed,
                companionShieldArmed = false,
                companionPackages = emptySet()
            ).onFailure { err ->
                errors.add(err.localizedMessage ?: "Failed to reconcile userControlDisabledPackages")
            }

            if (errors.isEmpty()) {
                WatchdogPreferences.setCompanionShieldLockEnabledDirectBoot(appContext, false)
            }
            val verified = getSystemPolicyStatus(appContext)
            val disarmedOk = !verified.isCompanionShieldLockArmed && errors.isEmpty()
            Log.i(
                TAG,
                "setCompanionShieldLock(false): armed=${verified.isCompanionShieldLockArmed}, " +
                    "userControl=${verified.userControlDisabledPackages}, error=${errors.joinToString("; ").ifEmpty { "none" }}"
            )
            return SystemPolicyResult(
                success = disarmedOk,
                status = verified,
                errorMessage = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
            )
        }
    }

    fun setUnknownSourcesLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(false, status, "Requires Android 10+ (API 29+)")
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return SystemPolicyResult(false, getSystemPolicyStatus(appContext), "DevicePolicyManager unavailable")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return SystemPolicyResult(false, getSystemPolicyStatus(appContext), "FocusLock is not set as Device Owner")
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setUnknownSourcesLock($enabled) failed", e)
            errors.add("DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.unknownSourcesOwnRestricted == enabled
        val effectiveMatches = verified.unknownSourcesRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setUnknownSourcesLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY=$enabled, " +
                    "own=${verified.unknownSourcesOwnRestricted}, effective=${verified.unknownSourcesRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setUnknownSourcesLock(enabled=$enabled): own=${verified.unknownSourcesOwnRestricted}, " +
                "effective=${verified.unknownSourcesRestricted}, error=${errorSummary ?: "none"}"
        )
        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    fun setAppsControlLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return SystemPolicyResult(false, getSystemPolicyStatus(appContext), "DevicePolicyManager unavailable")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return SystemPolicyResult(false, getSystemPolicyStatus(appContext), "FocusLock is not set as Device Owner")
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        try {
            if (enabled) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL)
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setAppsControlLock($enabled) failed", e)
            errors.add("DISALLOW_APPS_CONTROL: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val ownMatches = verified.appsControlOwnRestricted == enabled
        val effectiveMatches = verified.appsControlRestricted == enabled
        if (ownMatches && effectiveMatches) {
            WatchdogPreferences.setAppsControlLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected DISALLOW_APPS_CONTROL=$enabled, " +
                    "own=${verified.appsControlOwnRestricted}, effective=${verified.appsControlRestricted}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setAppsControlLock(enabled=$enabled): own=${verified.appsControlOwnRestricted}, " +
                "effective=${verified.appsControlRestricted}, error=${errorSummary ?: "none"}"
        )
        return SystemPolicyResult(
            success = ownMatches && effectiveMatches && errors.isEmpty(),
            status = verified,
            errorMessage = errorSummary
        )
    }

    private fun ensureSettingsGuardSelfHealing(appContext: Context) {
        val guardComponent = SettingsGuardAccessibilityService.componentName(appContext)
            .flattenToString()
        WatchdogPreferences.addGuardedServiceDirectBoot(appContext, guardComponent)
        val hasWriteSecureSettings = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
        if (hasWriteSecureSettings && !AccessibilityWatchdogService.isRunning.value) {
            runCatching {
                val intent = Intent(appContext, AccessibilityWatchdogService::class.java)
                ContextCompat.startForegroundService(appContext, intent)
            }.onFailure { err ->
                Log.w(TAG, "ensureSettingsGuardSelfHealing: failed to start AccessibilityWatchdogService", err)
            }
        }
    }

    fun setWatchdogLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        if (enabled && !SettingsGuardAccessibilityService.isServiceEnabledInSettings(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "Enable FocusLock Accessibility Watchdog in Android Settings first before arming Watchdog Time Lock."
            )
        }
        val committed = WatchdogPreferences.setWatchdogLockEnabledDirectBoot(appContext, enabled)
        if (enabled && committed) {
            ensureSettingsGuardSelfHealing(appContext)
        }
        val verified = getSystemPolicyStatus(appContext)
        val matches = committed && verified.isWatchdogLockArmed == enabled
        val errorMsg = if (matches) {
            null
        } else {
            "Failed to persist Watchdog Time Lock state."
        }
        Log.i(
            TAG,
            "setWatchdogLock(enabled=$enabled): armed=${verified.isWatchdogLockArmed}, guardEnabled=${verified.settingsGuardAccessibilityEnabled}, error=${errorMsg ?: "none"}"
        )
        return SystemPolicyResult(
            success = matches,
            status = verified,
            errorMessage = errorMsg
        )
    }

    fun setOverlayGuardLock(context: Context, enabled: Boolean): SystemPolicyResult {
        val appContext = context.applicationContext
        if (enabled && !SettingsGuardAccessibilityService.isServiceEnabledInSettings(appContext)) {
            val status = getSystemPolicyStatus(appContext)
            return SystemPolicyResult(
                success = false,
                status = status,
                errorMessage = "Enable FocusLock Accessibility Watchdog in Android Settings first before arming Appear-on-Top Guard."
            )
        }
        val committed = WatchdogPreferences.setOverlayGuardLockEnabledDirectBoot(appContext, enabled)
        if (enabled && committed) {
            ensureSettingsGuardSelfHealing(appContext)
        }
        val verified = getSystemPolicyStatus(appContext)
        val matches = committed && verified.isOverlayGuardLockArmed == enabled
        val errorMsg = if (matches) {
            null
        } else {
            "Failed to persist Appear-on-Top Guard state."
        }
        Log.i(
            TAG,
            "setOverlayGuardLock(enabled=$enabled): armed=${verified.isOverlayGuardLockArmed}, blockEntire=${verified.overlayGuardBlockEntireScreen}, guardEnabled=${verified.settingsGuardAccessibilityEnabled}, error=${errorMsg ?: "none"}"
        )
        return SystemPolicyResult(
            success = matches,
            status = verified,
            errorMessage = errorMsg
        )
    }

    fun setOverlayGuardBlockEntireScreen(
        context: Context,
        blockEntireScreen: Boolean
    ): SystemPolicyResult {
        val appContext = context.applicationContext
        val saved = WatchdogPreferences.setOverlayGuardBlockEntireScreenDirectBoot(
            appContext,
            blockEntireScreen
        )
        val verified = getSystemPolicyStatus(appContext)
        return SystemPolicyResult(
            success = saved,
            status = verified,
            errorMessage = if (saved) {
                null
            } else {
                "Cannot weaken Appear-on-Top Guard scope while armed or cooling down."
            }
        )
    }
}
