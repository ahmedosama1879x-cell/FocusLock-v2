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
    val addUserRestricted: Boolean = false,
    val addPrivateProfileRestricted: Boolean = false,
    val isApi35OrHigher: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM,
    val userControlSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
    val focusLockUserControlDisabled: Boolean = false,
    val userControlDisabledPackages: List<String> = emptyList()
)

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

        val dateTimeRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME) == true
        }.getOrDefault(false)

        val addUserRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_ADD_USER) == true
        }.getOrDefault(false)

        val addPrivateProfileRestricted = if (isApi35) {
            runCatching {
                um?.hasUserRestriction(UserManager.DISALLOW_ADD_PRIVATE_PROFILE) == true
            }.getOrDefault(false)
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
            addUserRestricted = addUserRestricted,
            addPrivateProfileRestricted = addPrivateProfileRestricted,
            isApi35OrHigher = isApi35,
            userControlSupported = isApi30,
            focusLockUserControlDisabled = focusLockUserControlDisabled,
            userControlDisabledPackages = userControlDisabledPackages
        )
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
        val privateProfileMatches =
            !verified.isApi35OrHigher || verified.addPrivateProfileRestricted == enabled

        if (!addUserMatches) {
            errors.add(
                "Verification mismatch: expected addUserRestricted=$enabled, actual=${verified.addUserRestricted}"
            )
        }
        if (!privateProfileMatches) {
            errors.add(
                "Verification mismatch: expected addPrivateProfileRestricted=$enabled, actual=${verified.addPrivateProfileRestricted}"
            )
        }

        if (addUserMatches && privateProfileMatches) {
            WatchdogPreferences.setProfileBlockEnabledDirectBoot(appContext, enabled)
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "setProfileCreationBlocked(enabled=$enabled): addUserRestricted=${verified.addUserRestricted}, " +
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
}
