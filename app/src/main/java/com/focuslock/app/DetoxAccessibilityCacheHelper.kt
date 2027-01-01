package com.focuslock.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.util.Log
import com.focuslock.app.domain.DigitalDetoxMath
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-I/O in-memory Digital Detox expiry cache & scheduler attached to
 * [SettingsGuardAccessibilityService].
 *
 * - Maintains zero-I/O volatile snapshots refreshed only on Direct-Boot SharedPreferences writes.
 * - Triggers zero-tap background [DigitalDetoxManager.reconcile] at `endTimeMs` via handler timer,
 *   screen-ON / unlock broadcasts, and window events so `00:00` auto-unblock + original Home
 *   launcher restoration fires immediately without widening Accessibility `packageNames = null`.
 */
internal class DetoxAccessibilityCacheHelper(
    private val mainHandler: Handler,
    private val backgroundExecutor: Executor
) {

    companion object {
        private const val TAG = DigitalDetoxManager.TAG
        private const val EXPIRY_HANDLER_BUFFER_MS = 300L
    }

    @Volatile private var appContextRef: Context? = null
    @Volatile private var detoxActive: Boolean = false
    @Volatile private var detoxEndTimeMs: Long = 0L

    private val reconcileInFlight = AtomicBoolean(false)
    private var detoxPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var registeredDetoxPrefs: SharedPreferences? = null

    private val expiryRunnable = object : Runnable {
        override fun run() {
            val ctx = appContextRef ?: return
            val endMs = detoxEndTimeMs
            if (!detoxActive || endMs <= 0L) return
            val remainingMs = endMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                checkExpiryIfDue(ctx, "handler_due")
            } else {
                mainHandler.removeCallbacks(this)
                mainHandler.postDelayed(this, remainingMs.coerceAtMost(3_600_000L) + EXPIRY_HANDLER_BUFFER_MS)
            }
        }
    }

    fun isDetoxActiveNow(nowMs: Long = System.currentTimeMillis()): Boolean =
        detoxActive && detoxEndTimeMs > nowMs

    fun attach(context: Context) {
        val appContext = context.applicationContext
        appContextRef = appContext
        val prefs = DigitalDetoxStore.getDirectBootSharedPreferences(appContext)
        refreshFromPrefs(appContext, prefs, allowImmediateRecheck = true)
        if (detoxPrefsListener != null && registeredDetoxPrefs === prefs) return
        detach()
        appContextRef = appContext
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == null || key == DigitalDetoxStore.DE_KEY_SESSION_STATE) {
                refreshFromPrefs(appContext, p, allowImmediateRecheck = true)
            }
        }
        detoxPrefsListener = listener
        registeredDetoxPrefs = prefs
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun detach() {
        val listener = detoxPrefsListener
        val prefs = registeredDetoxPrefs
        if (listener != null && prefs != null) {
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        detoxPrefsListener = null
        registeredDetoxPrefs = null
        mainHandler.removeCallbacks(expiryRunnable)
        detoxActive = false
        detoxEndTimeMs = 0L
    }

    fun checkExpiryIfDue(context: Context, trigger: String) {
        val endMs = detoxEndTimeMs
        if (!detoxActive || endMs <= 0L) return
        if (System.currentTimeMillis() < endMs) return
        if (!reconcileInFlight.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        runCatching {
            backgroundExecutor.execute {
                try {
                    Log.i(TAG, "SettingsGuard background expiry trigger[$trigger]: reconciling Digital Detox")
                    DigitalDetoxManager.reconcile(appContext)
                } catch (e: Exception) {
                    Log.w(TAG, "SettingsGuard Detox expiry trigger[$trigger] failed", e)
                } finally {
                    reconcileInFlight.set(false)
                    val prefs = registeredDetoxPrefs ?: DigitalDetoxStore.getDirectBootSharedPreferences(appContext)
                    refreshFromPrefs(appContext, prefs, allowImmediateRecheck = false)
                }
            }
        }.onFailure { reconcileInFlight.set(false) }
    }

    private fun refreshFromPrefs(
        appContext: Context,
        prefs: SharedPreferences,
        allowImmediateRecheck: Boolean
    ) {
        val state = DigitalDetoxMath.decodeSessionState(
            prefs.getString(DigitalDetoxStore.DE_KEY_SESSION_STATE, null)
        )
        detoxActive = state.active && state.endTimeMs > 0L
        detoxEndTimeMs = if (detoxActive) state.endTimeMs else 0L

        mainHandler.removeCallbacks(expiryRunnable)
        if (detoxActive && detoxEndTimeMs > 0L) {
            val remainingMs = detoxEndTimeMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                if (allowImmediateRecheck) {
                    checkExpiryIfDue(appContext, "cache_refresh_due")
                } else {
                    mainHandler.postDelayed(expiryRunnable, 1_000L)
                }
            } else {
                mainHandler.postDelayed(
                    expiryRunnable,
                    remainingMs.coerceAtMost(3_600_000L) + EXPIRY_HANDLER_BUFFER_MS
                )
            }
        }
    }
}
