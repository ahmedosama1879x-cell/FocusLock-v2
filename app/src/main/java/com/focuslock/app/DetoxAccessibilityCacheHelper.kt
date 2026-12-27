package com.focuslock.app

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.focuslock.app.domain.DetoxGuardFastPathMath
import com.focuslock.app.domain.DigitalDetoxMath
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-I/O in-memory Digital Detox cache, expiry scheduler, and foreground overlay guard
 * attached to [SettingsGuardAccessibilityService].
 *
 * - Maintains zero-I/O volatile snapshots refreshed only on Direct-Boot SharedPreferences writes.
 * - Triggers zero-tap background [DigitalDetoxManager.reconcile] at `endTimeMs` via handler timer,
 *   screen-ON / unlock broadcasts, and window events.
 * - Redirects Home launcher or non-whitelisted user apps to [DigitalDetoxOverlayActivity] strictly
 *   on `TYPE_WINDOW_STATE_CHANGED` with zero allocations, 0ms delay on package switch, and <=250ms
 *   same-package coalescing.
 */
internal class DetoxAccessibilityCacheHelper(
    private val mainHandler: Handler,
    private val backgroundExecutor: Executor,
    private val onActiveModeChanged: () -> Unit
) {

    companion object {
        private const val TAG = DigitalDetoxManager.TAG
        private const val OVERLAY_LAUNCH_THROTTLE_MS = DetoxGuardFastPathMath.SAME_PACKAGE_REDIRECT_DEBOUNCE_MS
        private const val EXPIRY_HANDLER_BUFFER_MS = 300L
    }

    @Volatile private var appContextRef: Context? = null
    @Volatile private var detoxActive: Boolean = false
    @Volatile private var detoxEndTimeMs: Long = 0L
    @Volatile private var whitelistPackages: Set<String> = emptySet()
    @Volatile private var effectiveWhitelistPackages: Set<String> = emptySet()
    @Volatile private var appliedPackages: Set<String> = emptySet()
    @Volatile private var manualAndScheduleLocked: Set<String> = emptySet()
    @Volatile private var quickBlockLocked: Set<String> = emptySet()
    @Volatile private var homeLauncherPackages: Set<String> = DigitalDetoxMath.DEFAULT_HOME_LAUNCHER_PACKAGES
    @Volatile private var exemptPackages: Set<String> = DigitalDetoxMath.ALWAYS_EXEMPT_FOREGROUND_PACKAGES
    @Volatile private var launchableUserPackages: Set<String> = emptySet()
    @Volatile private var lastRedirectPackage: String = ""
    @Volatile private var lastOverlayLaunchElapsedMs: Long = 0L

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

    fun isDetoxActiveNow(): Boolean = detoxActive && detoxEndTimeMs > System.currentTimeMillis()

    fun resetRedirectDebounce() {
        lastRedirectPackage = ""
        lastOverlayLaunchElapsedMs = 0L
    }

    fun attach(context: Context) {
        val appContext = context.applicationContext
        appContextRef = appContext
        val prefs = DigitalDetoxStore.getDirectBootSharedPreferences(appContext)
        refreshFromPrefs(appContext, prefs, allowImmediateRecheck = true)
        refreshRuntimeSetsAsync(appContext)
        if (detoxPrefsListener != null && registeredDetoxPrefs === prefs) return
        detach()
        appContextRef = appContext
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == null ||
                key == DigitalDetoxStore.DE_KEY_SESSION_STATE ||
                key == DigitalDetoxStore.DE_KEY_APPLIED_PACKAGES
            ) {
                refreshFromPrefs(appContext, p, allowImmediateRecheck = true)
                refreshRuntimeSetsAsync(appContext)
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
        resetRedirectDebounce()
    }

    /** Called when QuickBlock or Watchdog policy prefs mutate so effective whitelist updates immediately. */
    fun refreshHigherLocksAsync(context: Context) {
        if (!detoxActive) return
        refreshRuntimeSetsAsync(context.applicationContext)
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

    /**
     * Must be invoked strictly on `TYPE_WINDOW_STATE_CHANGED` AFTER Protected Settings checks.
     * Zero `rootInActiveWindow` IPC, zero disk/SharedPreferences I/O, pure in-memory `Set<String>` check.
     */
    fun onForegroundWindowEvent(context: Context, eventPackage: String?) {
        val appContext = context.applicationContext
        checkExpiryIfDue(appContext, "window_event")
        if (!isDetoxActiveNow()) return
        val pkg = eventPackage?.trim().orEmpty()
        if (pkg.isEmpty()) return

        // Fast-path: FocusLock, Settings, SystemUI, calls/alarms, or whitelisted apps never redirect;
        // clear lastRedirectPackage so returning from Settings/whitelisted app to Launcher snaps in at 0ms.
        if (pkg == DigitalDetoxMath.FOCUSLOCK_PACKAGE ||
            DigitalDetoxMath.ALWAYS_EXEMPT_FOREGROUND_PACKAGES.contains(pkg) ||
            exemptPackages.contains(pkg) ||
            effectiveWhitelistPackages.contains(pkg)
        ) {
            resetRedirectDebounce()
            return
        }

        val isRedirectCandidate = homeLauncherPackages.contains(pkg) ||
            appliedPackages.contains(pkg) ||
            launchableUserPackages.contains(pkg)
        if (!isRedirectCandidate) {
            resetRedirectDebounce()
            return
        }

        if (DarkRoomGuardManager.isWarningActive()) return
        val keyguardLocked = runCatching {
            appContext.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        if (keyguardLocked) return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (!DetoxGuardFastPathMath.shouldDispatchDetoxRedirect(
                targetPackage = pkg,
                lastRedirectPackage = lastRedirectPackage,
                nowElapsedMs = nowElapsed,
                lastRedirectElapsedMs = lastOverlayLaunchElapsedMs,
                samePackageDebounceMs = OVERLAY_LAUNCH_THROTTLE_MS
            )
        ) {
            return
        }
        lastRedirectPackage = pkg
        lastOverlayLaunchElapsedMs = nowElapsed
        DigitalDetoxManager.launchOverlayActivity(appContext)
    }

    private fun recomputeEffectiveWhitelist() {
        effectiveWhitelistPackages = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelistPackages = whitelistPackages,
            manualSuspendedPackages = manualAndScheduleLocked,
            quickBlockActivePackages = quickBlockLocked,
            scheduleActivePackages = emptySet()
        )
    }

    private fun refreshFromPrefs(
        appContext: Context,
        prefs: SharedPreferences,
        allowImmediateRecheck: Boolean
    ) {
        val state = DigitalDetoxMath.decodeSessionState(
            prefs.getString(DigitalDetoxStore.DE_KEY_SESSION_STATE, null)
        )
        val applied = prefs.getStringSet(DigitalDetoxStore.DE_KEY_APPLIED_PACKAGES, emptySet())
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        val wasActive = detoxActive
        detoxActive = state.active && state.endTimeMs > 0L
        detoxEndTimeMs = if (detoxActive) state.endTimeMs else 0L
        whitelistPackages = state.whitelistPackages
        appliedPackages = applied
        recomputeEffectiveWhitelist()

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
        if (wasActive != detoxActive) {
            resetRedirectDebounce()
            mainHandler.post { onActiveModeChanged() }
        }
    }

    private fun refreshRuntimeSetsAsync(appContext: Context) {
        runCatching {
            backgroundExecutor.execute {
                val locks = runCatching { DigitalDetoxStore.collectLockSources(appContext) }.getOrNull()
                if (locks != null) {
                    manualAndScheduleLocked = locks.manualSuspendedPackages + locks.scheduleActivePackages
                    quickBlockLocked = locks.quickBlockActivePackages
                    recomputeEffectiveWhitelist()
                }
                homeLauncherPackages = runCatching {
                    DigitalDetoxStore.collectDynamicHomeLauncherPackages(appContext)
                }.getOrDefault(DigitalDetoxMath.DEFAULT_HOME_LAUNCHER_PACKAGES)
                exemptPackages = runCatching {
                    DigitalDetoxMath.ALWAYS_EXEMPT_FOREGROUND_PACKAGES +
                        DigitalDetoxStore.collectDynamicCallAndAlarmPackages(appContext)
                }.getOrDefault(DigitalDetoxMath.ALWAYS_EXEMPT_FOREGROUND_PACKAGES)
                launchableUserPackages = runCatching {
                    DigitalDetoxStore.collectLaunchableUserPackages(appContext)
                }.getOrDefault(emptySet())
            }
        }
    }
}
