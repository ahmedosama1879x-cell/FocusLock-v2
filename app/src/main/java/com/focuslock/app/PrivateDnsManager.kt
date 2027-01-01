package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.focuslock.app.domain.PrivateDnsMode
import com.focuslock.app.domain.PrivateDnsPolicyMath
import com.focuslock.app.domain.PrivateDnsReconcileAction
import com.focuslock.app.domain.PrivateDnsReconcileDecision

enum class PrivateDnsStatus {
    APPLIED, NO_OP, NOT_DEVICE_OWNER, UNSUPPORTED_API, INVALID_HOSTNAME,
    INVALID_LOCK_DURATION, LOCK_ACTIVE, HOST_NOT_SERVING, DPM_FAILURE,
    SECURITY_ERROR, ILLEGAL_ARGUMENT
}

data class PrivateDnsPolicyState(val desiredMode: PrivateDnsMode, val desiredHost: String?, val lockUntilMillis: Long?)
data class ObservedPrivateDnsState(val mode: PrivateDnsMode, val host: String?, val isDeviceOwner: Boolean)
data class PrivateDnsOperationResult(
    val success: Boolean, val status: PrivateDnsStatus, val appliedHost: String?, val observedMode: PrivateDnsMode,
    val observedHost: String?, val lockUntilMillis: Long?, val tamperDetected: Boolean, val dpmErrorCode: Int?, val message: String
)

/**
 * Direct-Boot-safe Android 15 (API 35) Device Owner Private DNS manager.
 * Delegates all DoT hostname validation, bounded lock checks (max 30 days, never permanent),
 * additive lock extensions, and drift/tamper reconciliation strictly to [PrivateDnsPolicyMath].
 */
object PrivateDnsManager {

    const val TAG = "FocusLockPrivateDns"

    private const val DE_PREFS_NAME = "focuslock_private_dns_de"
    private const val DE_KEY_DESIRED_MODE = "desired_mode_v1"
    private const val DE_KEY_DESIRED_HOST = "desired_host_v1"
    private const val DE_KEY_LOCK_UNTIL_MILLIS = "lock_until_millis_v1"
    private const val UNSET_LOCK_UNTIL = -1L
    private const val SETTING_PRIVATE_DNS_MODE = "private_dns_mode"
    private const val SETTING_PRIVATE_DNS_SPECIFIER = "private_dns_specifier"
    private const val MODE_HOSTNAME = "hostname"
    private const val MODE_OPPORTUNISTIC = "opportunistic"
    private const val MODE_OFF = "off"

    private val managerLock = Any()

    fun getDesiredPolicy(context: Context): PrivateDnsPolicyState = synchronized(managerLock) {
        readPolicyLocked(context.applicationContext)
    }

    fun readObservedState(context: Context): ObservedPrivateDnsState {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isDo = isDeviceOwnerSafe(appContext, dpm)
        if (!isDo || dpm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return ObservedPrivateDnsState(PrivateDnsMode.OFF, null, isDo)
        }
        return readObservedStateInternal(appContext, dpm)
    }

    fun applyStrictHost(
        context: Context, rawHost: String, lockDurationMillis: Long? = null, nowMillis: Long = System.currentTimeMillis()
    ): PrivateDnsOperationResult = applyStrictHostInternal(context, rawHost, lockDurationMillis, additive = false, nowMillis = nowMillis)

    /** Truly additive lock extension: `min(max(existingLockUntil, nowMillis) + addedDurationMillis, nowMillis + 30d)`. */
    fun extendStrictHostLock(
        context: Context, rawHost: String, addedDurationMillis: Long, nowMillis: Long = System.currentTimeMillis()
    ): PrivateDnsOperationResult = applyStrictHostInternal(context, rawHost, addedDurationMillis, additive = true, nowMillis = nowMillis)

    private fun applyStrictHostInternal(
        context: Context, rawHost: String, lockDurationMillis: Long?, additive: Boolean, nowMillis: Long
    ): PrivateDnsOperationResult {
        val appContext = context.applicationContext
        val validation = PrivateDnsPolicyMath.validateDotHostname(rawHost)
        val normalizedHost = validation.normalizedHost
        if (!validation.isValid || normalizedHost == null) {
            return failureResult(PrivateDnsStatus.INVALID_HOSTNAME, validation.errorReason ?: "Invalid DoT hostname.")
        }
        if (lockDurationMillis != null && !PrivateDnsPolicyMath.isValidLockDuration(lockDurationMillis)) {
            return failureResult(PrivateDnsStatus.INVALID_LOCK_DURATION, "Lock duration must be in 1..${PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS} ms.")
        }
        synchronized(managerLock) {
            val dpm = requireDeviceOwner(appContext) { return it }
            val stored = readPolicyLocked(appContext)
            val observed = readObservedStateInternal(appContext, dpm)
            val currentLockedHost = stored.desiredHost?.takeIf { stored.desiredMode == PrivateDnsMode.STRICT_HOST }
                ?: observed.host?.takeIf { observed.mode == PrivateDnsMode.STRICT_HOST }
            val isLocked = (stored.lockUntilMillis != null && nowMillis < stored.lockUntilMillis) ||
                WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD) ||
                (currentLockedHost != null && WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext))
            val hostGuard = PrivateDnsPolicyMath.evaluateHostChangeGuard(currentLockedHost, rawHost, isLocked)
            if (!hostGuard.isValid || hostGuard.normalizedHost == null) {
                Log.w(TAG, "Blocked Private DNS host change while locked: current=$currentLockedHost requested=$normalizedHost")
                return PrivateDnsOperationResult(
                    false, PrivateDnsStatus.LOCK_ACTIVE, currentLockedHost, observed.mode, observed.host,
                    clampCorruptedLock(stored.lockUntilMillis, nowMillis), false, null,
                    hostGuard.errorReason ?: PrivateDnsPolicyMath.HOST_LOCKED_ERROR_REASON
                )
            }
            val effectiveLock = try {
                when {
                    lockDurationMillis == null -> mergeBoundedLockUntil(stored.lockUntilMillis, null, nowMillis)
                    additive -> PrivateDnsPolicyMath.extendLockUntilMillis(stored.lockUntilMillis, nowMillis, lockDurationMillis)
                    else -> mergeBoundedLockUntil(stored.lockUntilMillis, PrivateDnsPolicyMath.computeLockUntilMillis(nowMillis, lockDurationMillis), nowMillis)
                }
            } catch (e: IllegalArgumentException) {
                return failureResult(PrivateDnsStatus.ILLEGAL_ARGUMENT, e.message ?: "Invalid lock timestamp.")
            }
            val decision = reconcileSafe(PrivateDnsMode.STRICT_HOST, normalizedHost, observed, effectiveLock, nowMillis)
                ?: return failureResult(PrivateDnsStatus.ILLEGAL_ARGUMENT, "Failed to reconcile Private DNS policy.", observed)
            val result = executeDecision(appContext, dpm, decision, observed, effectiveLock)
            if (result.success) writePolicyLocked(appContext, PrivateDnsMode.STRICT_HOST, normalizedHost, effectiveLock)
            return result
        }
    }

    fun clearToOpportunistic(
        context: Context, forceEmergencyClear: Boolean = false, nowMillis: Long = System.currentTimeMillis()
    ): PrivateDnsOperationResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val dpm = requireDeviceOwner(appContext) { return it }
            val stored = readPolicyLocked(appContext)
            val effectiveLock = if (forceEmergencyClear) null else clampCorruptedLock(stored.lockUntilMillis, nowMillis)
            val observed = readObservedStateInternal(appContext, dpm)
            val decision = reconcileSafe(PrivateDnsMode.OPPORTUNISTIC, null, observed, effectiveLock, nowMillis)
                ?: return failureResult(PrivateDnsStatus.ILLEGAL_ARGUMENT, "Failed to reconcile Private DNS clear.", observed)
            if (decision.action == PrivateDnsReconcileAction.NO_OP && decision.isLockActive) {
                return PrivateDnsOperationResult(false, PrivateDnsStatus.LOCK_ACTIVE, observed.host, observed.mode, observed.host, effectiveLock, false, null, decision.reason)
            }
            val result = executeDecision(appContext, dpm, decision, observed, lockUntilMillis = null)
            if (result.success) writePolicyLocked(appContext, PrivateDnsMode.OPPORTUNISTIC, null, null)
            return result
        }
    }

    fun reconcile(context: Context, nowMillis: Long = System.currentTimeMillis()): PrivateDnsOperationResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val dpm = requireDeviceOwner(appContext) { return it }
            val stored = readPolicyLocked(appContext)
            val effectiveLock = clampCorruptedLock(stored.lockUntilMillis, nowMillis)
            val observed = readObservedStateInternal(appContext, dpm)
            val decision = reconcileSafe(stored.desiredMode, stored.desiredHost, observed, effectiveLock, nowMillis)
                ?: return failureResult(PrivateDnsStatus.ILLEGAL_ARGUMENT, "Failed to reconcile stored Private DNS state.", observed)
            if (effectiveLock != null && !decision.isLockActive) writePolicyLocked(appContext, stored.desiredMode, stored.desiredHost, null)
            return executeDecision(appContext, dpm, decision, observed, if (decision.isLockActive) effectiveLock else null)
        }
    }

    private inline fun requireDeviceOwner(appContext: Context, onError: (PrivateDnsOperationResult) -> Nothing): DevicePolicyManager {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onError(failureResult(PrivateDnsStatus.UNSUPPORTED_API, "Global Private DNS requires Android 10 (API 29)+."))
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (!isDeviceOwnerSafe(appContext, dpm) || dpm == null) {
            Log.w(TAG, "PrivateDnsManager operation skipped: not Device Owner")
            onError(failureResult(PrivateDnsStatus.NOT_DEVICE_OWNER, "FocusLock is not set as Device Owner."))
        }
        return dpm
    }

    private fun executeDecision(
        appContext: Context, dpm: DevicePolicyManager, decision: PrivateDnsReconcileDecision,
        preObserved: ObservedPrivateDnsState, lockUntilMillis: Long?
    ): PrivateDnsOperationResult {
        val admin = ComponentName(appContext, DeviceOwnerReceiver::class.java)
        return when (decision.action) {
            PrivateDnsReconcileAction.NO_OP -> PrivateDnsOperationResult(
                true, PrivateDnsStatus.NO_OP, decision.targetHost ?: preObserved.host,
                preObserved.mode, preObserved.host, lockUntilMillis, decision.tamperDetected, null, decision.reason
            )
            PrivateDnsReconcileAction.APPLY_STRICT_HOST,
            PrivateDnsReconcileAction.FLAG_TAMPER_AND_REAPPLY -> {
                val targetHost = decision.targetHost ?: return failureResult(PrivateDnsStatus.INVALID_HOSTNAME, "Missing target hostname for strict Private DNS apply.", preObserved)
                if (decision.tamperDetected) Log.w(TAG, "reconcile: Private DNS tamper drift detected; reapplying $targetHost")
                invokeDpmSet(appContext, dpm, admin, preObserved, targetHost, lockUntilMillis, decision.tamperDetected) { dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, targetHost) }
            }
            PrivateDnsReconcileAction.CLEAR_TO_OPPORTUNISTIC ->
                invokeDpmSet(appContext, dpm, admin, preObserved, null, null, false) { dpm.setGlobalPrivateDnsModeOpportunistic(admin) }
        }
    }

    private fun invokeDpmSet(
        appContext: Context, dpm: DevicePolicyManager, admin: ComponentName, preObserved: ObservedPrivateDnsState,
        targetHost: String?, lockUntilMillis: Long?, tamperDetected: Boolean, call: () -> Int
    ): PrivateDnsOperationResult {
        val hadDisallow = safeReadDpm("getUserRestrictions", false) { dpm.getUserRestrictions(admin).getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS) }
        var usedSettingsFallback = false
        var fallbackError: String? = null
        var code: Int
        var effectiveCode: Int
        var clearedRestriction = false
        try {
            if (hadDisallow) {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                clearedRestriction = true
            }
            code = call()
            effectiveCode = code
            if (targetHost != null && code == DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING) {
                fallbackError = applyStrictHostViaSettingsGlobal(appContext, targetHost)
                if (fallbackError == null) { usedSettingsFallback = true; effectiveCode = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR }
            } else if (targetHost == null) {
                val midObserved = readObservedStateInternal(appContext, dpm)
                if (code != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR || midObserved.mode == PrivateDnsMode.STRICT_HOST || midObserved.host != null) {
                    val clearErr = clearToOpportunisticViaSettingsGlobal(appContext)
                    if (clearErr == null && code != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                        usedSettingsFallback = true; effectiveCode = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
                    } else if (code != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) fallbackError = clearErr
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "DPM Private DNS call threw SecurityException", e)
            return failureResult(PrivateDnsStatus.SECURITY_ERROR, e.message ?: "SecurityException calling DPM.", preObserved, lockUntilMillis, tamperDetected)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "DPM Private DNS call threw IllegalArgumentException", e)
            return failureResult(PrivateDnsStatus.ILLEGAL_ARGUMENT, e.message ?: "IllegalArgumentException calling DPM.", preObserved, lockUntilMillis, tamperDetected)
        } finally {
            if (clearedRestriction) {
                runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS) }
                    .onFailure { Log.e(TAG, "Failed to re-arm DISALLOW_CONFIG_PRIVATE_DNS", it) }
            }
        }
        val postObserved = readObservedStateInternal(appContext, dpm)
        val (success, status, msg) = when (effectiveCode) {
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR -> Triple(
                true, PrivateDnsStatus.APPLIED,
                when {
                    targetHost != null && usedSettingsFallback -> "Private DNS set to $targetHost (Applied via Settings.Global fallback)."
                    targetHost != null -> "Private DNS set to $targetHost."
                    usedSettingsFallback -> "Private DNS reset to opportunistic (Applied via Settings.Global fallback)."
                    else -> "Private DNS reset to opportunistic."
                }
            )
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING -> Triple(
                false, PrivateDnsStatus.HOST_NOT_SERVING,
                fallbackError?.let { "Settings.Global fallback failed: $it" } ?: "Private DNS host did not respond to DNS-over-TLS probe."
            )
            else -> Triple(
                false, PrivateDnsStatus.DPM_FAILURE,
                fallbackError?.let { "Private DNS update failed (code=$code; fallback: $it)" } ?: "DevicePolicyManager failed to update Private DNS (code=$code)."
            )
        }
        return PrivateDnsOperationResult(success, status, if (success) targetHost else null, postObserved.mode, postObserved.host, lockUntilMillis, tamperDetected, code, msg)
    }

    private fun applyStrictHostViaSettingsGlobal(appContext: Context, targetHost: String): String? = try {
        val cr = appContext.contentResolver
        val wrote = Settings.Global.putString(cr, SETTING_PRIVATE_DNS_MODE, MODE_HOSTNAME) && Settings.Global.putString(cr, SETTING_PRIVATE_DNS_SPECIFIER, targetHost)
        val observed = Settings.Global.getString(cr, SETTING_PRIVATE_DNS_SPECIFIER)?.trim()
        if (wrote && observed == targetHost) { Log.i(TAG, "Applied strict Private DNS ($targetHost) via Settings.Global fallback"); null }
        else "verification mismatch (wrote=$wrote, observed=${observed ?: "null"})"
    } catch (e: Exception) {
        val detail = "${e.javaClass.simpleName}: ${e.message ?: "denied"}"
        Log.w(TAG, "Settings.Global Private DNS fallback failed: $detail", e); detail
    }

    private fun clearToOpportunisticViaSettingsGlobal(appContext: Context): String? = try {
        val cr = appContext.contentResolver
        val ok = Settings.Global.putString(cr, SETTING_PRIVATE_DNS_MODE, MODE_OPPORTUNISTIC) && Settings.Global.putString(cr, SETTING_PRIVATE_DNS_SPECIFIER, null)
        if (ok) null else "Settings.Global putString returned false"
    } catch (e: Exception) {
        val detail = "${e.javaClass.simpleName}: ${e.message ?: "denied"}"
        Log.w(TAG, "Settings.Global Private DNS clear fallback failed: $detail", e); detail
    }

    private fun readObservedStateInternal(appContext: Context, dpm: DevicePolicyManager): ObservedPrivateDnsState {
        val admin = ComponentName(appContext, DeviceOwnerReceiver::class.java)
        val rawMode = safeReadDpm("getGlobalPrivateDnsMode", DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN) { dpm.getGlobalPrivateDnsMode(admin) }
        val rawHost = safeReadDpm<String?>("getGlobalPrivateDnsHost", null) { dpm.getGlobalPrivateDnsHost(admin)?.trim()?.takeIf { it.isNotEmpty() } }
        if (rawMode == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME && rawHost != null) {
            return ObservedPrivateDnsState(PrivateDnsMode.STRICT_HOST, rawHost, isDeviceOwner = true)
        }
        val cr = appContext.contentResolver
        val settingsMode = safeReadDpm<String?>("private_dns_mode", null) { Settings.Global.getString(cr, SETTING_PRIVATE_DNS_MODE)?.trim()?.takeIf { it.isNotEmpty() } }
        val settingsHost = safeReadDpm<String?>("private_dns_specifier", null) { Settings.Global.getString(cr, SETTING_PRIVATE_DNS_SPECIFIER)?.trim()?.takeIf { it.isNotEmpty() } }
        return when {
            settingsMode.equals(MODE_HOSTNAME, ignoreCase = true) && settingsHost != null -> ObservedPrivateDnsState(PrivateDnsMode.STRICT_HOST, settingsHost, true)
            settingsMode.equals(MODE_OFF, ignoreCase = true) -> ObservedPrivateDnsState(PrivateDnsMode.OFF, null, true)
            settingsMode.equals(MODE_OPPORTUNISTIC, ignoreCase = true) -> ObservedPrivateDnsState(PrivateDnsMode.OPPORTUNISTIC, null, true)
            rawMode == DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> ObservedPrivateDnsState(PrivateDnsMode.OPPORTUNISTIC, null, true)
            else -> ObservedPrivateDnsState(PrivateDnsMode.OFF, rawHost, true)
        }
    }

    private inline fun <T> safeReadDpm(op: String, fallback: T, call: () -> T): T = try {
        call()
    } catch (e: Exception) {
        if (e is SecurityException || e is IllegalArgumentException) { Log.w(TAG, "$op failed", e); fallback } else throw e
    }

    private fun reconcileSafe(
        desiredMode: PrivateDnsMode, desiredHost: String?, observed: ObservedPrivateDnsState,
        lockUntilMillis: Long?, nowMillis: Long
    ): PrivateDnsReconcileDecision? = try {
        PrivateDnsPolicyMath.reconcile(desiredMode, desiredHost, observed.mode, observed.host, lockUntilMillis, nowMillis)
    } catch (e: IllegalArgumentException) {
        Log.e(TAG, "PrivateDnsPolicyMath.reconcile rejected inputs", e); null
    }

    private fun mergeBoundedLockUntil(existing: Long?, requested: Long?, nowMillis: Long): Long? {
        val activeExisting = clampCorruptedLock(existing, nowMillis)?.takeIf { it > nowMillis }
        return when {
            activeExisting != null && requested != null -> maxOf(activeExisting, requested)
            requested != null -> requested
            else -> activeExisting
        }
    }

    private fun clampCorruptedLock(lockUntilMillis: Long?, nowMillis: Long): Long? {
        if (lockUntilMillis == null || lockUntilMillis <= nowMillis) return lockUntilMillis
        val cap = PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS
        val maxAllowed = if (Long.MAX_VALUE - nowMillis >= cap) nowMillis + cap else Long.MAX_VALUE
        return minOf(lockUntilMillis, maxAllowed)
    }

    private fun failureResult(
        status: PrivateDnsStatus, message: String, observed: ObservedPrivateDnsState = ObservedPrivateDnsState(PrivateDnsMode.OFF, null, false),
        lockUntilMillis: Long? = null, tamperDetected: Boolean = false
    ): PrivateDnsOperationResult = PrivateDnsOperationResult(false, status, null, observed.mode, observed.host, lockUntilMillis, tamperDetected, null, message)

    private fun isDeviceOwnerSafe(appContext: Context, dpm: DevicePolicyManager?): Boolean =
        safeReadDpm("isDeviceOwnerApp", false) { dpm?.isDeviceOwnerApp(appContext.packageName) == true }

    private fun getDeviceProtectedPrefs(appContext: Context): SharedPreferences =
        appContext.createDeviceProtectedStorageContext().getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    private fun readPolicyLocked(appContext: Context): PrivateDnsPolicyState {
        val prefs = getDeviceProtectedPrefs(appContext)
        val rawMode = prefs.getString(DE_KEY_DESIRED_MODE, PrivateDnsMode.OPPORTUNISTIC.name)
        val mode = PrivateDnsMode.values().firstOrNull { it.name == rawMode } ?: PrivateDnsMode.OPPORTUNISTIC
        val host = prefs.getString(DE_KEY_DESIRED_HOST, null)?.trim()?.takeIf { it.isNotEmpty() }
        val rawLock = prefs.getLong(DE_KEY_LOCK_UNTIL_MILLIS, UNSET_LOCK_UNTIL)
        return PrivateDnsPolicyState(mode, host, rawLock.takeIf { it > 0L })
    }

    private fun writePolicyLocked(appContext: Context, mode: PrivateDnsMode, host: String?, lockUntilMillis: Long?): Boolean {
        val ok = getDeviceProtectedPrefs(appContext).edit()
            .putString(DE_KEY_DESIRED_MODE, mode.name).putString(DE_KEY_DESIRED_HOST, host)
            .putLong(DE_KEY_LOCK_UNTIL_MILLIS, lockUntilMillis ?: UNSET_LOCK_UNTIL).commit()
        if (!ok) Log.e(TAG, "Failed to commit Private DNS policy to Direct-Boot storage")
        return ok
    }
}
