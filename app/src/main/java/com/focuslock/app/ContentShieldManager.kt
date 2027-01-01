package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard
import com.focuslock.app.domain.shield.PrivateDnsGuardPolicy

/**
 * M20.3b Explicit Search Block accessibility coordinator & 5-minute Captive Portal Lease manager.
 *
 * Invariants:
 * - Accessibility search guard (`ContentShieldA11y` / `GoogleSearchAndPlayGuard` / `ArabicRasmMatcher`)
 *   runs strictly when `CooldownManager.LOCK_KEY_EXPLICIT_SEARCH` is armed.
 * - Captive Portal Lease temporarily switches Private DNS to opportunistic for 5m without lifting
 *   `DISALLOW_CONFIG_PRIVATE_DNS`, then auto-reverts via `PrivateDnsManager.reconcile`.
 * - Never touches `com.android.vending` visibility or `com.google.android.gms`.
 */
object ContentShieldManager {
    private const val TAG = "FocusLockContentShield"
    const val ACTION_CONTENT_SHIELD_PASS_EXPIRE = "com.focuslock.app.action.CONTENT_SHIELD_PASS_EXPIRE"

    val A11Y_PACKAGES: Set<String> = setOf(
        GoogleSearchAndPlayGuard.GSA_PACKAGE,
        ChromeManagedPolicySpec.CHROME_PACKAGE
    )

    // In-memory @Volatile snapshot: zero disk/DPM work on the accessibility hot path.
    @Volatile private var cachedExplicitSearchArmed: Boolean? = null
    @Volatile private var captiveWifiPassEndMs = -1L // -1 = not loaded

    private fun loadPasses(c: Context) {
        if (captiveWifiPassEndMs >= 0L) return
        captiveWifiPassEndMs = CaptiveLeaseStore.read(c)
    }

    /** Pre-warms @Volatile snapshot off the accessibility hot path. */
    fun warmCache(c: Context) {
        refreshArmedCache(c)
        loadPasses(c)
    }

    /** Immediately refreshes the in-memory Explicit Search armed flag from Direct-Boot prefs. */
    fun refreshArmedCache(c: Context): Boolean {
        val armed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            c.applicationContext,
            CooldownManager.LOCK_KEY_EXPLICIT_SEARCH
        )
        cachedExplicitSearchArmed = armed
        return armed
    }

    /** True strictly when Piece 3 (`LOCK_KEY_EXPLICIT_SEARCH`) is armed. */
    fun isArmed(c: Context): Boolean = cachedExplicitSearchArmed ?: refreshArmedCache(c)

    /** Returns active Captive Portal lease expiry epoch ms, or 0L if none/expired. */
    fun getActiveCaptiveLeaseUntilMs(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val c = context.applicationContext
        loadPasses(c)
        val until = captiveWifiPassEndMs
        return if (PrivateDnsGuardPolicy.isPassActive(nowMs, until)) until else 0L
    }

    /** Starts a 5-minute Captive Portal lease (opportunistic DNS; `DISALLOW_CONFIG_PRIVATE_DNS` stays armed). */
    fun startCaptivePortalLease(context: Context): Long {
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        val until = PrivateDnsGuardPolicy.passExpiry(now)
        loadPasses(c)
        captiveWifiPassEndMs = until
        CaptiveLeaseStore.write(c, until)
        applyOpportunisticLeaseMode(c)
        syncPassAlarm(c)
        Handler(Looper.getMainLooper()).postDelayed({ reconcileExpiredPasses(c) }, until - now + 500L)
        return until
    }

    fun startM20Pass(context: Context, captive: Boolean = true): Long =
        if (captive) startCaptivePortalLease(context) else 0L

    /** AlarmManager expiry entry point. */
    fun onPassExpireAlarm(context: Context) {
        val c = context.applicationContext
        reconcileExpiredPasses(c)
        syncPassAlarm(c)
    }

    /** BOOT_COMPLETED / MY_PACKAGE_REPLACED: revert any stale captive lease and reschedule alarm. */
    fun reconcileOnBootOrReplace(context: Context) {
        val c = context.applicationContext
        loadPasses(c)
        var changed = false
        if (CaptiveLeaseStore.read(c) != 0L || captiveWifiPassEndMs != 0L) {
            captiveWifiPassEndMs = 0L
            runCatching { CaptiveLeaseStore.write(c, 0L) }
            changed = true
        }
        syncPassAlarm(c)
        if (changed) runCatching { PrivateDnsManager.reconcile(c) }
    }

    /** Emergency Recovery helper: clears captive lease state & alarm. */
    fun clearCaptiveLeaseForEmergency(context: Context) {
        val c = context.applicationContext
        captiveWifiPassEndMs = 0L
        runCatching { CaptiveLeaseStore.write(c, 0L) }
        syncPassAlarm(c)
    }

    /** True when the event/window must be bounced with GLOBAL_ACTION_BACK (strictly when Piece 3 is ON). */
    fun shouldBack(
        c: Context,
        event: AccessibilityEvent,
        onDeferredBack: () -> Unit,
        root: () -> AccessibilityNodeInfo?
    ): Boolean {
        val pkg = event.packageName?.toString() ?: return false
        if (pkg !in A11Y_PACKAGES || !isArmed(c)) return false
        return ContentShieldA11y.evaluate(pkg, event, onDeferredBack, root)
    }

    private fun syncPassAlarm(c: Context) {
        val now = System.currentTimeMillis()
        val next = if (PrivateDnsGuardPolicy.isPassActive(now, captiveWifiPassEndMs)) captiveWifiPassEndMs else 0L
        CaptiveLeaseStore.syncRelockAlarm(c, next)
    }

    private fun reconcileExpiredPasses(c: Context) {
        loadPasses(c)
        val now = System.currentTimeMillis()
        if (!PrivateDnsGuardPolicy.needsRevert(now, captiveWifiPassEndMs)) return
        captiveWifiPassEndMs = 0L
        runCatching { CaptiveLeaseStore.write(c, 0L) }
        syncPassAlarm(c)
        runCatching { PrivateDnsManager.reconcile(c) }
            .onFailure { Log.w(TAG, "Captive lease revert reconcile failed", it) }
    }

    private fun applyOpportunisticLeaseMode(c: Context) {
        if (!AppSuspensionManager.isDeviceOwner(c) || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val dpm = c.getSystemService(DevicePolicyManager::class.java) ?: return
        val admin = AppSuspensionManager.getAdminComponent(c)
        val hadDisallow = runCatching {
            dpm.getUserRestrictions(admin).getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
        }.getOrDefault(false)
        var clearedTemporarily = false
        try {
            if (hadDisallow) {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                clearedTemporarily = true
            }
            val code = dpm.setGlobalPrivateDnsModeOpportunistic(admin)
            if (code != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                runCatching {
                    Settings.Global.putString(c.contentResolver, "private_dns_mode", "opportunistic")
                    Settings.Global.putString(c.contentResolver, "private_dns_specifier", null)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Captive lease opportunistic DNS switch failed", t)
        } finally {
            if (clearedTemporarily) {
                runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS) }
                    .onFailure { Log.e(TAG, "Failed to re-arm DISALLOW_CONFIG_PRIVATE_DNS after lease switch", it) }
            }
        }
    }
}
