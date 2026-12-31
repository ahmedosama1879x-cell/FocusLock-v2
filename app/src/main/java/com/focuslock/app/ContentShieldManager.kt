package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.UserManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ArabicRasmMatcher
import com.focuslock.app.domain.shield.WhatsAppSurfaceGuard
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard
import com.focuslock.app.domain.shield.PrivateDnsGuardPolicy
import com.focuslock.app.domain.shield.ShieldUnionGuard

/** M20 Content Shield DPM enforcement (Device Owner). Never hides/suspends any package. */
object ContentShieldManager {
    private const val TAG = "FocusLockContentShield"

    // --- M20 Content Shield: Chrome managed policy + strict DNS + Play Store freeze (Timer Lock gated) ---
    private fun m20Prefs(c: Context) = c.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("focuslock_m20_shield", Context.MODE_PRIVATE)

    // In-memory caches: zero disk/DPM work on the accessibility hot path.
    @Volatile private var cachedArmed: Boolean? = null
    @Volatile private var captiveWifiPassEndMs = -1L // -1 = not loaded
    @Volatile private var playUpdateWindowEndMs = -1L
    private val lastTextEventMs = HashMap<String, Long>()
    private const val TEXT_DEBOUNCE_MS = 250L

    private fun loadPasses(c: Context) {
        if (captiveWifiPassEndMs >= 0L && playUpdateWindowEndMs >= 0L) return
        val p = m20Prefs(c)
        captiveWifiPassEndMs = p.getLong("captive_until", 0L); playUpdateWindowEndMs = p.getLong("play_until", 0L)
    }

    fun startM20Pass(context: Context, captive: Boolean): Long {
        val now = System.currentTimeMillis()
        val until = if (captive) PrivateDnsGuardPolicy.passExpiry(now) else GoogleSearchAndPlayGuard.updateWindowExpiry(now)
        loadPasses(context)
        if (captive) captiveWifiPassEndMs = until else playUpdateWindowEndMs = until
        m20Prefs(context).edit().putLong(if (captive) "captive_until" else "play_until", until).commit()
        applyContentShield(context)
        return until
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
            clearIfSafe(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            if (armed && !dnsLock) runCatching { dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, dns.host) }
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
        val cap = captiveWifiPassEndMs != 0L && captiveWifiPassEndMs <= now
        val play = playUpdateWindowEndMs != 0L && playUpdateWindowEndMs <= now
        if (!cap && !play) return
        if (cap) captiveWifiPassEndMs = 0L
        if (play) playUpdateWindowEndMs = 0L
        m20Prefs(c).edit().apply { if (cap) putLong("captive_until", 0L); if (play) putLong("play_until", 0L) }.commit()
        applyContentShield(c)
    }

    private fun textEventDebounced(pkg: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lastTextEventMs) {
            if (now - (lastTextEventMs[pkg] ?: 0L) < TEXT_DEBOUNCE_MS) return true
            lastTextEventMs[pkg] = now
        }
        return false
    }

    /** True when the event/window must be bounced with GLOBAL_ACTION_BACK. No node recycle() calls. */
    fun shouldBack(c: Context, event: AccessibilityEvent, root: () -> AccessibilityNodeInfo?): Boolean {
        val pkg = event.packageName?.toString() ?: return false
        if (pkg !in A11Y_PACKAGES || !isArmed(c)) return false
        reconcileExpiredPasses(c)
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            if (pkg != ChromeManagedPolicySpec.CHROME_PACKAGE && pkg != GoogleSearchAndPlayGuard.GSA_PACKAGE) return false
            if (textEventDebounced(pkg)) return false
            return !event.isPassword && ArabicRasmMatcher.matches(event.text?.joinToString(" "))
        }
        val cls = event.className?.toString()
        val now = System.currentTimeMillis()
        val playUntil = playUpdateWindowEndMs
        if (pkg != WhatsAppSurfaceGuard.PACKAGE) {
            return GoogleSearchAndPlayGuard.classify(pkg, cls, true, now, playUntil) != GoogleSearchAndPlayGuard.Action.NONE
        }
        val r = root() ?: return false
        val ids = listOf("updates_list", "status_list").filter {
            r.findAccessibilityNodeInfosByViewId("com.whatsapp:id/$it").isNotEmpty()
        }
        val name = r.findAccessibilityNodeInfosByViewId("com.whatsapp:id/conversation_contact_name")
            .firstOrNull()?.text?.toString()
        return WhatsAppSurfaceGuard.classify(pkg, ids, name) != WhatsAppSurfaceGuard.Action.NONE
    }
}
