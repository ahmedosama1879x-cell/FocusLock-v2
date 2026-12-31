package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard
import com.focuslock.app.domain.shield.PrivateDnsGuardPolicy
import com.focuslock.app.domain.shield.ShieldUnionGuard
import com.focuslock.app.domain.shield.WhatsAppSurfaceGuard

/** M20 Content Shield DPM enforcement (Device Owner). Never hides/suspends any package. */
object ContentShieldManager {
    private const val TAG = "FocusLockContentShield"
    const val ACTION_CONTENT_SHIELD_PASS_EXPIRE = "com.focuslock.app.action.CONTENT_SHIELD_PASS_EXPIRE"

    private fun m20Prefs(c: Context) = c.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("focuslock_m20_shield", Context.MODE_PRIVATE)

    // In-memory @Volatile snapshot: zero disk/DPM work on the accessibility hot path.
    @Volatile private var cachedArmed: Boolean? = null
    @Volatile private var captiveWifiPassEndMs = -1L // -1 = not loaded
    @Volatile private var playUpdateWindowEndMs = -1L

    private fun loadPasses(c: Context) {
        if (captiveWifiPassEndMs >= 0L && playUpdateWindowEndMs >= 0L) return
        captiveWifiPassEndMs = CaptiveLeaseStore.read(c)
        val atomicPlay = CaptiveLeaseStore.readPlayWindow(c)
        playUpdateWindowEndMs = if (atomicPlay > 0L) atomicPlay else m20Prefs(c).getLong("play_until", 0L)
    }

    /** Pre-warms @Volatile snapshot off the accessibility hot path (called from onServiceConnected). */
    fun warmCache(c: Context) {
        isArmed(c)
        loadPasses(c)
    }

    /** Active Play Store 15m Update Window expiry epoch ms, or 0L if inactive/expired. */
    fun playUpdateWindowEndMs(c: Context): Long {
        loadPasses(c)
        val now = System.currentTimeMillis()
        return if (GoogleSearchAndPlayGuard.isUpdateWindowActive(now, playUpdateWindowEndMs)) playUpdateWindowEndMs else 0L
    }

    private fun syncPassAlarm(c: Context) {
        val now = System.currentTimeMillis()
        val next = listOf(captiveWifiPassEndMs, playUpdateWindowEndMs).filter { it > now }.minOrNull() ?: 0L
        CaptiveLeaseStore.syncRelockAlarm(c, next)
    }

    fun startM20Pass(context: Context, captive: Boolean): Long {
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        val until = if (captive) PrivateDnsGuardPolicy.passExpiry(now) else GoogleSearchAndPlayGuard.updateWindowExpiry(now)
        loadPasses(c)
        if (captive) {
            captiveWifiPassEndMs = until
            CaptiveLeaseStore.write(c, until)
        } else {
            playUpdateWindowEndMs = until
            CaptiveLeaseStore.writePlayWindow(c, until)
        }
        applyContentShield(c)
        syncPassAlarm(c)
        Handler(Looper.getMainLooper()).postDelayed({ reconcileExpiredPasses(c) }, until - now + 500L)
        return until
    }

    /** Early re-lock for Play Store 15m Update Window: clears AtomicFile + @Volatile snapshot + re-enforces DPM. */
    fun relockPlayUpdateWindow(context: Context): String {
        val c = context.applicationContext
        loadPasses(c)
        playUpdateWindowEndMs = GoogleSearchAndPlayGuard.relockWindowDeadline()
        runCatching { CaptiveLeaseStore.writePlayWindow(c, 0L) }
        m20Prefs(c).edit().putLong("play_until", 0L).apply()
        syncPassAlarm(c)
        applyContentShield(c)
        return "Play Store Update Window re-locked."
    }

    /** Idempotent reconcile; also reverts expired passes. Returns a short status string. */
    fun applyContentShield(context: Context): String {
        val c = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(c)) return "Not Device Owner."
        val dpm = c.getSystemService(DevicePolicyManager::class.java) ?: return "DPM unavailable."
        val admin = AppSuspensionManager.getAdminComponent(c)
        val p = m20Prefs(c); val now = System.currentTimeMillis()
        val armed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_CONTENT_SHIELD)
        cachedArmed = armed; loadPasses(c)
        clearAppsControlIfSafe(c, dpm, admin)
        val dns = PrivateDnsGuardPolicy.plan(now, captiveWifiPassEndMs)
        val play = GoogleSearchAndPlayGuard.playRestrictionsActive(armed, now, playUpdateWindowEndMs)
        val dnsLock = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_DNS)
        val installLock = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_INSTALL)
        val unkLock = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_UNKNOWN_SOURCES)
        fun clearIfSafe(r: String) {
            if (ShieldUnionGuard.canClear(r, dnsLock, installLock, unkLock)) dpm.clearUserRestriction(admin, r)
        }
        runCatching { // never touches com.android.vending visibility or gms
            val b = dpm.getApplicationRestrictions(admin, ChromeManagedPolicySpec.CHROME_PACKAGE)
            if (armed) {
                ChromeManagedPolicySpec.toMap(b.getString(ChromeManagedPolicySpec.KEY_URL_BLOCKLIST)).forEach { (k, v) ->
                    when (v) { is Boolean -> b.putBoolean(k, v); is Int -> b.putInt(k, v); else -> b.putString(k, v.toString()) }
                }
                dpm.setApplicationRestrictions(admin, ChromeManagedPolicySpec.CHROME_PACKAGE, b)
            }
            if (!armed) clearIfSafe(UserManager.DISALLOW_CONFIG_PRIVATE_DNS) // a lease never lifts the restriction
            if (armed && !dnsLock) runCatching {
                if (dns.opportunistic) dpm.setGlobalPrivateDnsModeOpportunistic(admin)
                else dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, dns.host)
            }
            if (armed && dns.disallowConfigPrivateDns) dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            for (r in listOf(UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)) {
                if (play) dpm.addUserRestriction(admin, r) else if (p.getBoolean("play_set", false)) clearIfSafe(r)
            }
            p.edit().putBoolean("play_set", play).apply()
        }.onFailure { Log.w(TAG, "M20 applyContentShield failed", it) }
        return if (armed) "Content Shield enforced (DNS pass=${dns.passActive}, play=$play)." else "Content Shield off."
    }

    val A11Y_PACKAGES: Set<String> = setOf(
        WhatsAppSurfaceGuard.PACKAGE, GoogleSearchAndPlayGuard.GSA_PACKAGE,
        GoogleSearchAndPlayGuard.PLAY_PACKAGE, ChromeManagedPolicySpec.CHROME_PACKAGE
    )

    fun isArmed(c: Context): Boolean = cachedArmed
        ?: WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_CONTENT_SHIELD).also { cachedArmed = it }

    /** Reverts expired passes exactly once, on the active -> expired transition only (memory compare per event). */
    private fun reconcileExpiredPasses(c: Context) {
        loadPasses(c); val now = System.currentTimeMillis()
        val cap = captiveWifiPassEndMs != 0L && !PrivateDnsGuardPolicy.isPassActive(now, captiveWifiPassEndMs)
        val play = playUpdateWindowEndMs != 0L && !GoogleSearchAndPlayGuard.isUpdateWindowActive(now, playUpdateWindowEndMs)
        if (!cap && !play) return
        if (cap) { captiveWifiPassEndMs = 0L; runCatching { CaptiveLeaseStore.write(c, 0L) } }
        if (play) {
            playUpdateWindowEndMs = 0L
            runCatching { CaptiveLeaseStore.writePlayWindow(c, 0L) }
            m20Prefs(c).edit().putLong("play_until", 0L).apply()
        }
        syncPassAlarm(c)
        applyContentShield(c)
    }

    /** AlarmManager expiry entry point. */
    fun onPassExpireAlarm(context: Context) {
        val c = context.applicationContext
        reconcileExpiredPasses(c)
        syncPassAlarm(c)
    }

    /** BOOT_COMPLETED / MY_PACKAGE_REPLACED: revert captive lease, reconcile Play pass, and reschedule alarm if active. */
    fun reconcileOnBootOrReplace(context: Context) {
        val c = context.applicationContext
        loadPasses(c)
        var changed = false
        if (CaptiveLeaseStore.read(c) != 0L || captiveWifiPassEndMs != 0L) {
            captiveWifiPassEndMs = 0L
            runCatching { CaptiveLeaseStore.write(c, 0L) }
            changed = true
        }
        val now = System.currentTimeMillis()
        if (playUpdateWindowEndMs != 0L && !GoogleSearchAndPlayGuard.isUpdateWindowActive(now, playUpdateWindowEndMs)) {
            playUpdateWindowEndMs = 0L
            runCatching { CaptiveLeaseStore.writePlayWindow(c, 0L) }
            m20Prefs(c).edit().putLong("play_until", 0L).apply()
            changed = true
        }
        syncPassAlarm(c)
        if (changed) applyContentShield(c)
    }

    /** AOSP defaults DISALLOW_APPS_CONTROL on for DO users (blocks Clear Cache/Force Stop); keep only when apps_control_lock owns it. */
    private fun clearAppsControlIfSafe(c: Context, dpm: DevicePolicyManager, admin: android.content.ComponentName) {
        val appsLock = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_APPS_CONTROL)
        if (!ShieldUnionGuard.canClearAppsControl(appsLock)) return
        runCatching {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { // union, never clobber other locks' packages
                val cur = dpm.getUserControlDisabledPackages(admin).orEmpty()
                if (c.packageName !in cur) dpm.setUserControlDisabledPackages(admin, cur + c.packageName)
            }
            dpm.setUninstallBlocked(admin, c.packageName, true)
        }.onFailure { Log.w(TAG, "M20 apps-control reconcile failed", it) }
    }

    /** True when the event/window must be bounced with GLOBAL_ACTION_BACK (also fired via [onDeferredBack] on trailing-edge text). */
    fun shouldBack(
        c: Context, event: AccessibilityEvent, onDeferredBack: () -> Unit, root: () -> AccessibilityNodeInfo?
    ): Boolean {
        val pkg = event.packageName?.toString() ?: return false
        if (pkg !in A11Y_PACKAGES || !isArmed(c)) return false
        reconcileExpiredPasses(c)
        return ContentShieldA11y.evaluate(c, pkg, event, playUpdateWindowEndMs, onDeferredBack, root)
    }
}
