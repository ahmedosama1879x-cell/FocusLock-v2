package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.compose.runtime.Immutable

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
    val userControlDisabledPackages: List<String> = emptyList(),
    val adbRestricted: Boolean = false,
    val safeBootRestricted: Boolean = false,
    val adbOwnRestricted: Boolean = false,
    val safeBootOwnRestricted: Boolean = false,
    val installRestricted: Boolean = false,
    val installOwnRestricted: Boolean = false,
    val uninstallRestricted: Boolean = false,
    val uninstallOwnRestricted: Boolean = false,
    val focusLockUninstallBlocked: Boolean = false
) {
    val isInstallLockArmed: Boolean
        get() = installOwnRestricted || installRestricted

    val isUninstallLockArmed: Boolean
        get() = uninstallOwnRestricted || uninstallRestricted || focusLockUninstallBlocked

    val isTimeTamperLockArmed: Boolean
        get() = dateTimeOwnRestricted || dateTimeRestricted

    val isUserControlLockArmed: Boolean
        get() = focusLockUserControlDisabled

    val isProfileBlockArmed: Boolean
        get() = addUserOwnRestricted || addUserRestricted ||
            (isApi35OrHigher && privateProfileOwnRestricted)

    val isSafeBootLockArmed: Boolean
        get() = safeBootOwnRestricted || safeBootRestricted

    val isAdbLockArmed: Boolean
        get() = adbOwnRestricted || adbRestricted
}

@Immutable
data class SystemPolicyResult(
    val success: Boolean,
    val status: SystemPolicyStatus,
    val errorMessage: String? = null
)

object SystemPolicyManager {

    private const val TAG = "FocusLock"

    fun getSystemPolicyStatus(context: Context): SystemPolicyStatus {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val um = appContext.getSystemService(UserManager::class.java)
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
        val isApi30 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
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

        val focusLockUserControlDisabled = userControlDisabledPackages.contains(appContext.packageName)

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
            userControlDisabledPackages = userControlDisabledPackages,
            adbRestricted = adbRestricted,
            safeBootRestricted = safeBootRestricted,
            adbOwnRestricted = adbOwnRestricted,
            safeBootOwnRestricted = safeBootOwnRestricted,
            installRestricted = installRestricted,
            installOwnRestricted = installOwnRestricted,
            uninstallRestricted = uninstallRestricted,
            uninstallOwnRestricted = uninstallOwnRestricted,
            focusLockUninstallBlocked = focusLockUninstallBlocked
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
        if (hideBootShieldExitButton) active.add(CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)
        if (status.isProfileBlockArmed) active.add(CooldownManager.LOCK_KEY_PROFILE)
        if (status.isSafeBootLockArmed) active.add(CooldownManager.LOCK_KEY_SAFE_BOOT)
        if (status.isAdbLockArmed) active.add(CooldownManager.LOCK_KEY_ADB)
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
        val selfPkg = appContext.packageName
        val errors = ArrayList<String>()

        try {
            val currentList = dpm.getUserControlDisabledPackages(admin)?.toList().orEmpty()
            val updatedList = LinkedHashSet<String>(currentList)
            if (enabled) {
                // Step 2 hard invariant: add FocusLock ONLY (never Settings, SystemUI, launchers, keyboards, or dialers)
                updatedList.add(selfPkg)
            } else {
                // Remove FocusLock only, preserving any unrelated entries intact
                updatedList.remove(selfPkg)
            }
            dpm.setUserControlDisabledPackages(admin, updatedList.toList())
        } catch (e: Exception) {
            Log.e(TAG, "setUserControlLock($enabled) failed for $selfPkg", e)
            errors.add("setUserControlDisabledPackages: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }

        val verified = getSystemPolicyStatus(appContext)
        val matchesExpected = verified.focusLockUserControlDisabled == enabled
        if (matchesExpected) {
            WatchdogPreferences.setUserControlLockEnabledDirectBoot(appContext, enabled)
        } else {
            errors.add(
                "Verification mismatch: expected focusLockUserControlDisabled=$enabled, actual=${verified.focusLockUserControlDisabled}"
            )
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setUserControlLock(enabled=$enabled): focusLockUserControlDisabled=${verified.focusLockUserControlDisabled}, " +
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
}
