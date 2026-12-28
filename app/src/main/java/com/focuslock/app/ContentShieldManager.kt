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

/** M20 Content Shield DPM enforcement (Device Owner). Never hides/suspends any package. */
object ContentShieldManager {
    private const val TAG = "FocusLockContentShield"

    // --- M20 Content Shield: Chrome managed policy + strict DNS + Play Store freeze (Timer Lock gated) ---
    private fun m20Prefs(c: Context) = c.applicationContext.createDeviceProtectedStorageContext()
        .getSharedPreferences("focuslock_m20_shield", Context.MODE_PRIVATE)

    fun startM20Pass(context: Context, captive: Boolean): Long {
        val now = System.currentTimeMillis()
        val until = if (captive) PrivateDnsGuardPolicy.passExpiry(now) else GoogleSearchAndPlayGuard.updateWindowExpiry(now)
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
        val dns = PrivateDnsGuardPolicy.plan(now, p.getLong("captive_until", 0L))
        val play = GoogleSearchAndPlayGuard.playRestrictionsActive(armed, now, p.getLong("play_until", 0L))
        runCatching { // never touches com.android.vending visibility or gms
            val b = dpm.getApplicationRestrictions(admin, ChromeManagedPolicySpec.CHROME_PACKAGE)
            if (armed) {
                ChromeManagedPolicySpec.toMap(b.getString(ChromeManagedPolicySpec.KEY_URL_BLOCKLIST)).forEach { (k, v) ->
                    when (v) { is Boolean -> b.putBoolean(k, v); is Int -> b.putInt(k, v); else -> b.putString(k, v.toString()) }
                }
                dpm.setApplicationRestrictions(admin, ChromeManagedPolicySpec.CHROME_PACKAGE, b)
            }
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            if (armed) runCatching { dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, dns.host) }
            if (armed && dns.disallowConfigPrivateDns) dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            for (r in listOf(UserManager.DISALLOW_INSTALL_APPS, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)) {
                if (play) dpm.addUserRestriction(admin, r) else if (m20Prefs(c).getBoolean("play_set", false)) dpm.clearUserRestriction(admin, r)
            }
            p.edit().putBoolean("play_set", play).apply()
        }.onFailure { Log.w(TAG, "M20 applyContentShield failed", it) }
        return if (armed) "Content Shield enforced (DNS pass=${dns.passActive}, play=$play)." else "Content Shield off."
    }

    val A11Y_PACKAGES: Set<String> = setOf(
        WhatsAppSurfaceGuard.PACKAGE, GoogleSearchAndPlayGuard.GSA_PACKAGE,
        GoogleSearchAndPlayGuard.PLAY_PACKAGE, ChromeManagedPolicySpec.CHROME_PACKAGE
    )

    fun isArmed(c: Context): Boolean =
        WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_CONTENT_SHIELD)

    /** Reverts expired Captive Wi-Fi / Play Update passes exactly once. */
    private fun reconcileExpiredPasses(c: Context) {
        val p = m20Prefs(c); val now = System.currentTimeMillis()
        val expired = listOf("captive_until", "play_until").filter { p.getLong(it, 0L).let { u -> u != 0L && u <= now } }
        if (expired.isEmpty()) return
        p.edit().apply { expired.forEach { putLong(it, 0L) } }.commit()
        applyContentShield(c)
    }

    /** True when the event/window must be bounced with GLOBAL_ACTION_BACK. No node recycle() calls. */
    fun shouldBack(c: Context, event: AccessibilityEvent, root: () -> AccessibilityNodeInfo?): Boolean {
        val pkg = event.packageName?.toString() ?: return false
        if (pkg !in A11Y_PACKAGES || !isArmed(c)) return false
        reconcileExpiredPasses(c)
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            return !event.isPassword && ArabicRasmMatcher.matches(event.text?.joinToString(" "))
        }
        val cls = event.className?.toString()
        val now = System.currentTimeMillis()
        val playUntil = m20Prefs(c).getLong("play_until", 0L)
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
