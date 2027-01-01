package com.focuslock.app

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard

/**
 * M20.3c Explicit Search Block accessibility coordinator.
 *
 * Invariants:
 * - Accessibility search guard (`ContentShieldA11y` / `GoogleSearchAndPlayGuard` / `ExplicitLexiconMatcher`)
 *   runs strictly when `CooldownManager.LOCK_KEY_EXPLICIT_SEARCH` is armed.
 * - Never touches `com.android.vending` visibility or `com.google.android.gms`.
 */
object ContentShieldManager {
    val A11Y_PACKAGES: Set<String> = setOf(
        GoogleSearchAndPlayGuard.GSA_PACKAGE,
        ChromeManagedPolicySpec.CHROME_PACKAGE
    )

    // In-memory @Volatile snapshot: zero disk/DPM work on the accessibility hot path.
    @Volatile private var cachedExplicitSearchArmed: Boolean? = null

    /** Pre-warms @Volatile snapshot off the accessibility hot path. */
    fun warmCache(c: Context) {
        refreshArmedCache(c)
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
}
