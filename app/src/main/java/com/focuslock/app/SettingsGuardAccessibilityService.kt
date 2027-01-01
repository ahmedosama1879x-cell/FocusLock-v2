package com.focuslock.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import com.focuslock.app.domain.DetoxGuardFastPathMath
import com.focuslock.app.domain.FastPathAction
import com.focuslock.app.domain.GoogleAppGuardAction
import com.focuslock.app.domain.GoogleAppGuardMath
import com.focuslock.app.domain.ResetTimerMath
import com.focuslock.app.domain.ResetTimerState
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated AccessibilityService for M7.5 / M8A Vault guards:
 * - Guards Accessibility Settings & Samsung Device Care sleeping rules when `watchdog_lock` is armed.
 * - Surgically guards "Appear on top" (SYSTEM_ALERT_WINDOW) Settings screens when `overlay_guard_lock`
 *   is armed, without touching DISALLOW_APPS_CONTROL.
 * - Uses zero-timeout runtime serviceInfo, pre-emptive TYPE_VIEW_CLICKED interception, an instant
 *   touch-eating TYPE_ACCESSIBILITY_OVERLAY shield (auto-dismissed safely), and direct
 *   GLOBAL_ACTION_HOME bouncing.
 *
 * Strictly scoped via XML packageNames and runtime fast-path checks; zero disk I/O per event.
 */
class SettingsGuardAccessibilityService : AccessibilityService() {

    companion object {
        const val TAG = "FocusLock"
        const val DEVICE_CARE_PACKAGE = "com.samsung.android.lool"

        val ACCESSIBILITY_SETTINGS_PACKAGES: Set<String> = setOf(
            "com.android.settings",
            "com.android.settings.intelligence",
            "com.samsung.android.settings.intelligence",
            "com.samsung.accessibility"
        )

        const val GOOGLE_APP_PACKAGE = GoogleAppGuardMath.GOOGLE_APP_PACKAGE
        const val GMS_PACKAGE = GoogleAppGuardMath.GMS_PACKAGE
        const val CHROME_PACKAGE = GoogleAppGuardMath.CHROME_PACKAGE

        val GUARDED_SETTINGS_PACKAGES: Set<String> =
            ACCESSIBILITY_SETTINGS_PACKAGES + DEVICE_CARE_PACKAGE

        val HISTORY_GUARDED_PACKAGES: Set<String> = setOf(
            GOOGLE_APP_PACKAGE,
            GMS_PACKAGE,
            CHROME_PACKAGE
        )

        val MONITORED_PACKAGES: Set<String> =
            GUARDED_SETTINGS_PACKAGES + HISTORY_GUARDED_PACKAGES

        private const val MAX_NODES = 120
        private const val MAX_DEPTH = 10
        private const val MAX_CLICK_NODES = 16
        private const val MAX_CLICK_DEPTH = 2
        private const val MAX_CLICK_PARENT_CHILDREN = 12
        private const val BOUNCE_THROTTLE_MS = 120L
        private const val SHIELD_NON_SETTINGS_DISMISS_MS = 350L
        private const val SHIELD_HARD_TTL_MS = 1_500L
        private const val LOG_RATE_LIMIT_MS = 1_500L
        private const val CLASS_FRESHNESS_MS = 2_000L

        private val WATCHED_PREF_KEYS: Set<String> = setOf(
            WatchdogPreferences.DE_KEY_WATCHDOG_LOCK_ENABLED,
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_LOCK_ENABLED,
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN,
            WatchdogPreferences.DE_KEY_PROTECTED_COMPANION_PACKAGES,
            WatchdogPreferences.DE_KEY_HISTORY_ACCOUNTABILITY_LOCK_ENABLED,
            WatchdogPreferences.DE_KEY_GRAYSCALE_ENABLED,
            WatchdogPreferences.DE_KEY_RESET_TIMER_STATE_JSON,
            WatchdogPreferences.DE_KEY_ZEN_GRAYSCALE_CARD_LOCK_ARMED,
            WatchdogPreferences.DE_KEY_USAGE_ACCESS_EXEMPT_UNTIL_ELAPSED_MS,
            WatchdogPreferences.DE_KEY_CONTENT_SHIELD_LOCK_ARMED,
            WatchdogPreferences.DE_KEY_EXPLICIT_SEARCH_LOCK_ARMED
        )

        private val USAGE_ACCESS_SETTINGS_CLASS_MARKERS: List<String> = listOf(
            "usageaccess",
            "usagestats",
            "usage_access",
            "appopsusage"
        )

        private val USAGE_ACCESS_TEXT_MARKERS: List<String> = listOf(
            "usage data access",
            "usage access",
            "apps with usage access",
            "allow usage tracking"
        )

        private val ACCESSIBILITY_CLASS_SUBSTRINGS: List<String> = listOf(
            "toggleaccessibilityservice",
            "installedservices",
            "accessibilityinstalledservices",
            "accessibilityservicesettings",
            "accessibilitydetails",
            "accessibilityshortcut",
            "accessibilitybutton"
        )

        private val ACCESSIBILITY_MARKERS: List<String> = listOf(
            "accessibility",
            "use focuslock",
            "installed apps",
            "downloaded apps",
            "installed services",
            "shortcut",
            "accessibility button",
            "side and volume up",
            "volume up and down",
            "إمكانية الوصول",
            "التطبيقات المثبتة"
        )

        private val INSTALLED_APPS_LIST_MARKERS: List<String> = listOf(
            "installed apps",
            "downloaded apps",
            "التطبيقات المثبتة"
        )

        private val FOCUSLOCK_IDENTITY_MARKERS: List<String> = listOf(
            "focuslock",
            "com.focuslock.app",
            "settingsguardaccessibilityservice"
        )

        private val FOCUSLOCK_GUARD_EXPLICIT_MARKERS: List<String> = listOf(
            "focuslock guard",
            "settingsguardaccessibilityservice"
        )

        private val FOCUSLOCK_DISABLE_DIALOG_MARKERS: List<String> = listOf(
            "turn off focuslock",
            "stop focuslock",
            "stop using focuslock"
        )

        private val DEVICE_CARE_SLEEP_MARKERS: List<String> = listOf(
            "deep sleeping",
            "sleeping apps",
            "background usage limits",
            "put unused apps to sleep",
            "never auto sleeping",
            "power saving",
            "limit apps",
            "السكون العميق",
            "التطبيقات في وضع السكون",
            "توفير الطاقة"
        )

        private val OVERLAY_CLASS_SUBSTRINGS: List<String> = listOf(
            "overlaysettingsactivity",
            "drawoverlaydetails",
            "manageoverlaypermission",
            "appdrawoverlaysettings",
            "changeoverlaysettings"
        )

        private val OVERLAY_TEXT_MARKERS: List<String> = listOf(
            "appear on top",
            "display over other apps",
            "draw over other apps",
            "allow display over other apps",
            "الظهور في الأعلى",
            "الظهور فوق التطبيقات"
        )

        private val APP_INFO_CLASS_SUBSTRINGS: List<String> = listOf(
            "installedappdetails",
            "appinfodashboard",
            "applicationsdetails"
        )

        private val APP_INFO_SECONDARY_MARKERS: List<String> = listOf(
            "storage",
            "mobile data",
            "uninstall",
            "clear cache",
            "permissions",
            "التخزين",
            "إلغاء التثبيت"
        )

        fun componentName(context: Context): ComponentName {
            return ComponentName(
                context.applicationContext.packageName,
                SettingsGuardAccessibilityService::class.java.name
            )
        }

        fun isServiceEnabledInSettings(context: Context): Boolean {
            val appContext = context.applicationContext
            val target = componentName(appContext)
            val secureCheck = runCatching {
                val masterEnabled = Settings.Secure.getInt(
                    appContext.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0
                ) == 1
                if (!masterEnabled) return@runCatching false
                val enabledRaw = Settings.Secure.getString(
                    appContext.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabledRaw.split(":").any { entry ->
                    ComponentName.unflattenFromString(entry.trim()) == target
                }
            }.getOrDefault(false)
            if (secureCheck) return true

            return runCatching {
                val am = appContext.getSystemService(AccessibilityManager::class.java)
                    ?: return@runCatching false
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any { info ->
                        val si = info.resolveInfo?.serviceInfo ?: return@any false
                        si.packageName == target.packageName && si.name == target.className
                    }
            }.getOrDefault(false)
        }
    }

    private data class MatchDecision(
        val surfaceKey: String,
        val isOverlayGuard: Boolean,
        val reason: String
    )

    private data class WindowScanResult(
        val textsLower: List<String>,
        val hasAnyFocusLockIdentity: Boolean
    )

    private data class NodeFrame(
        val node: AccessibilityNodeInfo,
        val depth: Int
    )

    @Volatile
    private var watchdogLockArmed: Boolean = false

    @Volatile
    private var overlayGuardLockArmed: Boolean = false

    @Volatile
    private var overlayBlockEntireScreen: Boolean = true

    @Volatile
    private var protectedOverlayTokens: Set<String> = emptySet()

    @Volatile
    private var historyAccountabilityLockArmed: Boolean = false

    @Volatile
    private var grayscaleDesiredEnabled: Boolean = false

    @Volatile
    private var zenGrayscaleCardLockArmed: Boolean = false

    @Volatile
    private var usageAccessExemptUntilElapsedMs: Long = 0L

    @Volatile
    private var cachedCoreTimerState: ResetTimerState? = null

    @Volatile
    private var cachedBootCount: Int = WatchdogPreferences.BOOT_COUNT_UNSET

    private var lastAppliedPackageNames: Set<String>? = emptySet()

    @Volatile
    private var nextQuickBlockExpiryMs: Long = 0L

    private val quickBlockReconcileInFlight = AtomicBoolean(false)
    private val quickBlockExecutor = Executors.newSingleThreadExecutor()

    // Strong reference prevents SharedPreferences' WeakHashMap from collecting the listener
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var registeredPrefs: SharedPreferences? = null
    private var quickBlockPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var registeredQuickBlockPrefs: SharedPreferences? = null
    private var screenStateReceiverRegistered: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val detoxCacheHelper by lazy {
        DetoxAccessibilityCacheHelper(
            mainHandler = mainHandler,
            backgroundExecutor = quickBlockExecutor
        )
    }
    private var shieldOverlayView: View? = null
    private var shieldAttached: Boolean = false
    private var nonSettingsDismissScheduled: Boolean = false

    private val quickBlockExpiryRunnable = object : Runnable {
        override fun run() {
            val expiryMs = nextQuickBlockExpiryMs
            if (expiryMs <= 0L) return
            val remainingMs = expiryMs - SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) {
                checkQuickBlockExpiryIfDue("handler_due")
            } else {
                mainHandler.removeCallbacks(this)
                mainHandler.postDelayed(this, remainingMs + 300L)
            }
        }
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val trigger = intent.action ?: "screen_on"
                    checkQuickBlockExpiryIfDue(trigger)
                    detoxCacheHelper.checkExpiryIfDue(applicationContext, trigger)
                }
            }
        }
    }

    private val hardFailsafeDismissRunnable = Runnable {
        dismissShieldOverlayImmediate("hard_ttl_1500ms")
    }
    private val nonSettingsDismissRunnable = Runnable {
        dismissShieldOverlayImmediate("non_settings_350ms")
    }
    private val postHomeWindowCheckRunnable = Runnable {
        checkActiveWindowForEarlyDismiss()
    }

    private var lastSettingsPackage: String? = null
    private var lastSettingsActivityClass: String = ""
    private var lastSettingsClassUpdatedElapsedMs: Long = 0L
    private var lastBounceElapsedMs: Long = 0L
    private var lastSettingsContentScanElapsedMs: Long = 0L
    private val lastHistoryAppClass = HashMap<String, String>(4)
    private val lastHistoryAppClassUpdatedMs = HashMap<String, Long>(4)
    private var lastHistoryAppBounceElapsedMs: Long = 0L
    private var lastLogElapsedMs: Long = 0L
    private var lastLoggedKey: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        cachedBootCount = WatchdogPreferences.getCurrentBootCount(applicationContext)
        val dePrefs = WatchdogPreferences.getDirectBootSharedPreferences(applicationContext)
        detoxCacheHelper.attach(applicationContext)
        refreshCachedPolicyState(dePrefs, forceUpdateServiceInfo = true)
        registerPrefsListener(dePrefs)
        val qbPrefs = QuickBlockStorageAlarmHelper.getDirectBootSharedPreferences(applicationContext)
        refreshQuickBlockExpiryCache(qbPrefs)
        registerQuickBlockPrefsListener(qbPrefs)
        registerScreenStateReceiver()
        checkQuickBlockExpiryIfDue("service_connected")
        detoxCacheHelper.checkExpiryIfDue(applicationContext, "service_connected")
        runCatching { SystemPolicyManager.reconcileInstallLockRestriction(applicationContext) }
        runCatching { AppStoreLockManager.restoreLegacyHeldPackagesIfAny(applicationContext) }
        runCatching { DarkRoomGuardManager.syncLifecycle(applicationContext) }
        runCatching { ContentShieldManager.warmCache(applicationContext) }
        Log.i(
            TAG,
            "SettingsGuardAccessibilityService connected (timeout=0ms, clickIntercept=ON, watchdogLock=$watchdogLockArmed, overlayGuard=$overlayGuardLockArmed, historyGuard=$historyAccountabilityLockArmed, grayscaleDesired=$grayscaleDesiredEnabled, detoxActive=${detoxCacheHelper.isDetoxActiveNow()}, blockEntire=$overlayBlockEntireScreen, pkgs=${lastAppliedPackageNames?.size ?: -1})"
        )
    }

    private fun applyDynamicServiceInfo(force: Boolean = false) {
        val desired: Set<String> = LinkedHashSet<String>(GUARDED_SETTINGS_PACKAGES).apply {
            if (historyAccountabilityLockArmed) {
                addAll(HISTORY_GUARDED_PACKAGES)
            }
            if (ContentShieldManager.isArmed(applicationContext)) addAll(ContentShieldManager.A11Y_PACKAGES) // M20
        }
        if (!force && desired == lastAppliedPackageNames) return
        runCatching {
            val info = serviceInfo
            if (info != null) {
                // M20.2: 150ms only while Content Shield is armed (Exynos 850 load); 0ms keeps the M8A Settings anti-race otherwise.
                info.notificationTimeout = if (ContentShieldManager.isArmed(applicationContext)) 150L else 0L
                info.eventTypes = info.eventTypes or
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_CLICKED or
                    AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                info.flags = info.flags or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                info.flags = info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
                info.packageNames = desired.toTypedArray()
                serviceInfo = info
                lastAppliedPackageNames = desired.toSet()
            }
        }.onFailure { err ->
            Log.w(TAG, "SettingsGuardAccessibilityService: runtime serviceInfo update failed", err)
        }
    }

    private fun isGrayscaleCoreLockedNow(): Boolean {
        if (!grayscaleDesiredEnabled) return false
        if (zenGrayscaleCardLockArmed) return true
        val timer = cachedCoreTimerState ?: return false
        return ResetTimerMath.isCoreTimerArmed(
            state = timer,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            nowWallMs = System.currentTimeMillis(),
            currentBootCount = cachedBootCount
        )
    }

    private fun isUsageAccessSettingsTemporarilyExempt(
        activityClassLower: String,
        textsLower: List<String> = emptyList()
    ): Boolean {
        val until = usageAccessExemptUntilElapsedMs
        if (until <= 0L || SystemClock.elapsedRealtime() > until) return false
        if (UsageBehaviorMonitor.hasUsageAccess(applicationContext)) {
            usageAccessExemptUntilElapsedMs = 0L
            return false
        }
        if (USAGE_ACCESS_SETTINGS_CLASS_MARKERS.any { activityClassLower.contains(it) }) {
            return true
        }
        return textsLower.any { text -> USAGE_ACCESS_TEXT_MARKERS.any { text.contains(it) } }
    }

    private fun registerPrefsListener(dePrefs: SharedPreferences) {
        if (prefsListener != null && registeredPrefs === dePrefs) return
        unregisterPrefsListener()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || WATCHED_PREF_KEYS.contains(key)) {
                refreshCachedPolicyState(prefs)
            }
        }
        prefsListener = listener
        registeredPrefs = dePrefs
        dePrefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun unregisterPrefsListener() {
        val listener = prefsListener
        val prefs = registeredPrefs
        if (listener != null && prefs != null) {
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        prefsListener = null
        registeredPrefs = null
    }

    private fun registerQuickBlockPrefsListener(qbPrefs: SharedPreferences) {
        if (quickBlockPrefsListener != null && registeredQuickBlockPrefs === qbPrefs) return
        unregisterQuickBlockPrefsListener()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null ||
                key == QuickBlockStorageAlarmHelper.DE_KEY_SESSIONS ||
                key == QuickBlockStorageAlarmHelper.DE_KEY_BOOT_COUNT
            ) {
                refreshQuickBlockExpiryCache(prefs)
            }
        }
        quickBlockPrefsListener = listener
        registeredQuickBlockPrefs = qbPrefs
        qbPrefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun unregisterQuickBlockPrefsListener() {
        val listener = quickBlockPrefsListener
        val prefs = registeredQuickBlockPrefs
        if (listener != null && prefs != null) {
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        quickBlockPrefsListener = null
        registeredQuickBlockPrefs = null
        mainHandler.removeCallbacks(quickBlockExpiryRunnable)
        nextQuickBlockExpiryMs = 0L
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenStateReceiver, filter)
            }
            screenStateReceiverRegistered = true
        }.onFailure { err ->
            Log.w(TAG, "SettingsGuardAccessibilityService: failed registering screen receiver", err)
        }
    }

    private fun unregisterScreenStateReceiver() {
        if (!screenStateReceiverRegistered) return
        screenStateReceiverRegistered = false
        runCatching { unregisterReceiver(screenStateReceiver) }
    }

    private fun refreshQuickBlockExpiryCache(
        qbPrefs: SharedPreferences,
        allowImmediateRecheck: Boolean = true
    ) {
        val expiryMs = runCatching {
            QuickBlockStorageAlarmHelper.readNextExpiryElapsedMs(qbPrefs, cachedBootCount)
        }.getOrDefault(0L)
        nextQuickBlockExpiryMs = expiryMs
        mainHandler.removeCallbacks(quickBlockExpiryRunnable)
        if (expiryMs > 0L) {
            val remainingMs = expiryMs - SystemClock.elapsedRealtime()
            if (remainingMs <= 0L) {
                if (allowImmediateRecheck) {
                    checkQuickBlockExpiryIfDue("cache_refresh_due")
                } else {
                    mainHandler.postDelayed(quickBlockExpiryRunnable, 1_000L)
                }
            } else {
                mainHandler.postDelayed(quickBlockExpiryRunnable, remainingMs + 300L)
            }
        }
    }

    private fun checkQuickBlockExpiryIfDue(trigger: String) {
        val expiryMs = nextQuickBlockExpiryMs
        if (expiryMs <= 0L) return
        if (SystemClock.elapsedRealtime() < expiryMs) return
        if (!quickBlockReconcileInFlight.compareAndSet(false, true)) return
        runCatching {
            quickBlockExecutor.execute {
                try {
                    Log.i(QuickBlockManager.TAG, "SettingsGuard background expiry trigger[$trigger]: reconciling QuickBlock")
                    QuickBlockManager.reconcileActiveQuickBlocks(applicationContext)
                } catch (e: Exception) {
                    Log.w(QuickBlockManager.TAG, "SettingsGuard background expiry trigger[$trigger] failed", e)
                } finally {
                    quickBlockReconcileInFlight.set(false)
                    val qbPrefs = registeredQuickBlockPrefs
                        ?: QuickBlockStorageAlarmHelper.getDirectBootSharedPreferences(applicationContext)
                    refreshQuickBlockExpiryCache(qbPrefs, allowImmediateRecheck = false)
                }
            }
        }.onFailure {
            quickBlockReconcileInFlight.set(false)
        }
    }

    private fun refreshCachedPolicyState(
        dePrefs: SharedPreferences,
        forceUpdateServiceInfo: Boolean = false
    ) {
        val watchdog = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_WATCHDOG_LOCK_ENABLED, false)
        val overlay = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_OVERLAY_GUARD_LOCK_ENABLED, false)
        val blockEntire = dePrefs.getBoolean(
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN,
            true
        )
        val historyPref = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_HISTORY_ACCOUNTABILITY_LOCK_ENABLED, false)
        val historyArmed = historyPref || runCatching {
            BrowserDnsPolicyManager.isHistoryAccountabilityLockActive(applicationContext)
        }.getOrDefault(false)
        val grayscaleDesired = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_GRAYSCALE_ENABLED, false)
        val zenCardArmed = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_ZEN_GRAYSCALE_CARD_LOCK_ARMED, false)
        val usageExemptUntil = dePrefs.getLong(WatchdogPreferences.DE_KEY_USAGE_ACCESS_EXEMPT_UNTIL_ELAPSED_MS, 0L)
        val coreTimer = WatchdogPreferences.parseResetTimerStateJson(
            dePrefs.getString(WatchdogPreferences.DE_KEY_RESET_TIMER_STATE_JSON, null)
        )
        val selfPkg = applicationContext.packageName.lowercase(Locale.US)
        val tokens = LinkedHashSet<String>()
        tokens.add("focuslock")
        tokens.add("focuslock guard")
        tokens.add(selfPkg)

        val companions = dePrefs.getStringSet(
            WatchdogPreferences.DE_KEY_PROTECTED_COMPANION_PACKAGES,
            null
        )?.toSet().orEmpty()
        val pm = applicationContext.packageManager
        for (pkg in companions) {
            val trimmed = pkg.trim()
            if (trimmed.isEmpty() || trimmed.equals(selfPkg, ignoreCase = true)) continue
            tokens.add(trimmed.lowercase(Locale.US))
            val label = runCatching {
                val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(trimmed, android.content.pm.PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(trimmed, 0)
                }
                pm.getApplicationLabel(appInfo)?.toString()?.trim()?.lowercase(Locale.US)
            }.getOrNull()
            if (!label.isNullOrEmpty() && label.length >= 3) {
                tokens.add(label)
            }
        }

        watchdogLockArmed = watchdog
        overlayGuardLockArmed = overlay
        overlayBlockEntireScreen = blockEntire
        protectedOverlayTokens = tokens.toSet()
        historyAccountabilityLockArmed = historyArmed
        grayscaleDesiredEnabled = grayscaleDesired
        zenGrayscaleCardLockArmed = zenCardArmed
        usageAccessExemptUntilElapsedMs = usageExemptUntil
        cachedCoreTimerState = coreTimer
        runCatching { ContentShieldManager.refreshArmedCache(applicationContext) }

        applyDynamicServiceInfo(force = forceUpdateServiceInfo)

        if (!watchdog && !overlay && !historyArmed && !isGrayscaleCoreLockedNow()) {
            dismissShieldOverlayImmediate("all_locks_disarmed")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        val eventPkg = event.packageName?.toString()
        // M20 Content Shield: delegate to pure-JVM guards, bounce with BACK (no recycle()).
        if (eventPkg in ContentShieldManager.A11Y_PACKAGES &&
            ContentShieldManager.shouldBack(applicationContext, event, { performGlobalAction(GLOBAL_ACTION_BACK) }) { rootInActiveWindow ?: event.source }
        ) { performGlobalAction(GLOBAL_ACTION_BACK); return }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            !DetoxGuardFastPathMath.shouldProcessContentChangedEvent(
                eventPkg, historyAccountabilityLockArmed, HISTORY_GUARDED_PACKAGES
            )
        ) {
            return
        }
        val isClickEvent = eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        val isStateChanged = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isWindowEvent = isStateChanged ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (!isWindowEvent && !isClickEvent) return

        if (isStateChanged) {
            detoxCacheHelper.checkExpiryIfDue(applicationContext, "window_event")
            if (DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox(eventPkg, detoxCacheHelper.isDetoxActiveNow())) {
                triggerGuardBounce(
                    MatchDecision("detox_settings_lock:${eventPkg.orEmpty()}", false, "detox_active_settings_locked"),
                    bypassThrottle = true, pressBackFirst = false
                )
                return
            }
        }

        val watchArmed = watchdogLockArmed
        val overlayArmed = overlayGuardLockArmed
        val historyArmed = historyAccountabilityLockArmed
        val grayscaleLocked = isGrayscaleCoreLockedNow()
        if (!watchArmed && !overlayArmed && !historyArmed && !grayscaleLocked) {
            if (shieldAttached) dismissShieldOverlayImmediate("locks_inactive_event")
        } else {
            dispatchProtectedGuards(
                event, eventType, eventPkg, isClickEvent, isStateChanged, isWindowEvent,
                watchArmed, overlayArmed, historyArmed, grayscaleLocked
            )
        }

        if (isStateChanged || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            checkQuickBlockExpiryIfDue("window_event")
            detoxCacheHelper.checkExpiryIfDue(applicationContext, "window_event")
        }
    }

    private fun dispatchProtectedGuards(
        event: AccessibilityEvent, eventType: Int, eventPkg: String?, isClickEvent: Boolean,
        isStateChanged: Boolean, isWindowEvent: Boolean, watchArmed: Boolean,
        overlayArmed: Boolean, historyArmed: Boolean, grayscaleLocked: Boolean
    ): Boolean {
        val selfPkg = packageName
        if (eventPkg == selfPkg) {
            if (shieldAttached) scheduleShieldDismissAfterNonSettings()
            return false
        }
        if (eventPkg != null && HISTORY_GUARDED_PACKAGES.contains(eventPkg)) {
            if (isStateChanged) {
                lastSettingsPackage = null; lastSettingsActivityClass = ""; lastSettingsClassUpdatedElapsedMs = 0L
                if (shieldAttached) scheduleShieldDismissAfterNonSettings()
            }
            if (historyArmed && isWindowEvent) handleHistoryGuardedAppEvent(event, eventPkg, eventType)
            return false
        }
        if (isStateChanged && eventPkg != null) {
            lastHistoryAppClass.clear(); lastHistoryAppClassUpdatedMs.clear()
        }
        if (eventPkg != null && !GUARDED_SETTINGS_PACKAGES.contains(eventPkg)) {
            if (isStateChanged) {
                lastSettingsPackage = null; lastSettingsActivityClass = ""; lastSettingsClassUpdatedElapsedMs = 0L
                if (shieldAttached) scheduleShieldDismissAfterNonSettings()
            }
            return false
        }
        if (isClickEvent) {
            val clickDecision = evaluateClickedEvent(
                event, eventPkg ?: return false, selfPkg, watchArmed, overlayArmed,
                grayscaleLocked, overlayBlockEntireScreen, protectedOverlayTokens
            ) ?: return false
            triggerGuardBounce(clickDecision, bypassThrottle = true, pressBackFirst = true)
            return true
        }
        if (isStateChanged && eventPkg != null) {
            val rawClass = event.className?.toString()?.trim().orEmpty()
            if (rawClass.isNotEmpty() && !rawClass.startsWith("android.widget.") && !rawClass.startsWith("android.view.")) {
                lastSettingsPackage = eventPkg
                lastSettingsActivityClass = rawClass.lowercase(Locale.US)
                lastSettingsClassUpdatedElapsedMs = SystemClock.elapsedRealtime()
            }
            val p0Reason = DetoxGuardFastPathMath.matchesPriorityZeroProtectedSettings(
                eventPkg, rawClass, event.text ?: emptyList(), watchArmed, overlayArmed,
                overlayBlockEntireScreen, usageAccessExemptUntilElapsedMs > SystemClock.elapsedRealtime()
            )
            if (p0Reason != null) {
                triggerGuardBounce(
                    MatchDecision("p0_protected:$eventPkg", p0Reason == "p0_overlay_class", p0Reason),
                    bypassThrottle = true, pressBackFirst = true
                )
                return true
            }
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            DetoxGuardFastPathMath.shouldThrottleSettingsContentScan(nowElapsed, lastSettingsContentScanElapsedMs)
        ) {
            return false
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            lastSettingsContentScanElapsedMs = nowElapsed
        }
        val candidateWindows = collectCandidateRoots(selfPkg)
        if (candidateWindows.isEmpty()) {
            if (shieldAttached && eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) scheduleShieldDismissAfterNonSettings()
            return false
        }
        var matched: MatchDecision? = null
        try {
            for ((winPkg, root) in candidateWindows) {
                val activityClassLower = if (
                    lastSettingsPackage == winPkg && lastSettingsClassUpdatedElapsedMs > 0L &&
                    (nowElapsed - lastSettingsClassUpdatedElapsedMs) <= CLASS_FRESHNESS_MS
                ) lastSettingsActivityClass else ""
                val decision = evaluateWindow(
                    winPkg, activityClassLower, scanWindowBounded(root), watchArmed, overlayArmed,
                    historyArmed, grayscaleLocked, overlayBlockEntireScreen, protectedOverlayTokens
                )
                if (decision != null) {
                    matched = decision
                    break
                }
            }
        } finally {
            for ((_, root) in candidateWindows) recycleQuietly(root)
        }
        val hit = matched ?: return false
        triggerGuardBounce(hit, bypassThrottle = isStateChanged, pressBackFirst = isStateChanged)
        return true
    }

    private fun evaluateClickedEvent(
        event: AccessibilityEvent,
        eventPkg: String,
        selfPkg: String,
        watchArmed: Boolean,
        overlayArmed: Boolean,
        grayscaleLocked: Boolean,
        blockEntireOverlay: Boolean,
        protectedTokens: Set<String>
    ): MatchDecision? {
        val clickedTexts = LinkedHashSet<String>()
        event.text?.forEach { cs ->
            val t = cs?.toString()?.trim()?.lowercase(Locale.US)
            if (!t.isNullOrEmpty()) clickedTexts.add(t)
        }
        val eventDesc = event.contentDescription?.toString()?.trim()?.lowercase(Locale.US)
        if (!eventDesc.isNullOrEmpty()) {
            clickedTexts.add(eventDesc)
        }
        val sourceNode = runCatching { event.source }.getOrNull()
        if (sourceNode != null) {
            try {
                collectClickedRowTexts(sourceNode, clickedTexts)
            } finally {
                recycleQuietly(sourceNode)
            }
        }
        if (clickedTexts.isEmpty()) return null
        if (ACCESSIBILITY_SETTINGS_PACKAGES.contains(eventPkg) &&
            isUsageAccessSettingsTemporarilyExempt(lastSettingsActivityClass, clickedTexts.toList())
        ) {
            return null
        }

        // Pre-emptive Colour Correction click intercept while Grayscale is ON and Core-Timer-locked
        if (grayscaleLocked && ACCESSIBILITY_SETTINGS_PACKAGES.contains(eventPkg)) {
            if (GoogleAppGuardMath.isColorCorrectionSettingsScreen(null, clickedTexts)) {
                return MatchDecision(
                    surfaceKey = "grayscale_color_correction_click:$eventPkg",
                    isOverlayGuard = false,
                    reason = "click_color_correction"
                )
            }
        }

        // Pre-emptive Appear-on-Top row click intercept (never blocks normal App Info actions)
        if (overlayArmed && ACCESSIBILITY_SETTINGS_PACKAGES.contains(eventPkg)) {
            val clickedOverlayRow = clickedTexts.any { txt ->
                OVERLAY_TEXT_MARKERS.any { marker -> txt.contains(marker) }
            }
            if (clickedOverlayRow) {
                if (blockEntireOverlay) {
                    return MatchDecision(
                        surfaceKey = "overlay_click_all:$eventPkg",
                        isOverlayGuard = true,
                        reason = "click_appear_on_top"
                    )
                }
                val isProtectedAppScreen = scanCandidateWindowsMatch(selfPkg) { _, _, scan ->
                    scan.hasAnyFocusLockIdentity || scan.textsLower.any { t ->
                        protectedTokens.any { token -> t.contains(token) }
                    }
                }
                if (isProtectedAppScreen) {
                    return MatchDecision(
                        surfaceKey = "overlay_click_protected:$eventPkg",
                        isOverlayGuard = true,
                        reason = "click_appear_on_top_protected"
                    )
                }
            }
        }

        // Pre-emptive Watchdog self-defense click intercept inside Accessibility Settings / Device Care
        if (watchArmed && ACCESSIBILITY_SETTINGS_PACKAGES.contains(eventPkg)) {
            val clickedGuardExplicit = clickedTexts.any { txt ->
                FOCUSLOCK_GUARD_EXPLICIT_MARKERS.any { marker -> txt.contains(marker) } ||
                    INSTALLED_APPS_LIST_MARKERS.any { marker -> txt.contains(marker) } ||
                    txt.contains("device admin")
            }
            val clickedFocusLock = clickedGuardExplicit || clickedTexts.any { txt ->
                FOCUSLOCK_IDENTITY_MARKERS.any { marker -> txt.contains(marker) }
            }
            val clickedDisableVerb = clickedTexts.any { txt ->
                txt == "turn off" || txt == "stop" || txt.contains("turn off ") ||
                    FOCUSLOCK_DISABLE_DIALOG_MARKERS.any { m -> txt.contains(m) }
            }

            if (clickedGuardExplicit) {
                return MatchDecision(
                    surfaceKey = "watchdog_click_guard:$eventPkg",
                    isOverlayGuard = false,
                    reason = "click_focuslock_guard"
                )
            }

            if (clickedFocusLock || clickedDisableVerb) {
                val nowElapsed = SystemClock.elapsedRealtime()
                val freshClassLower = if (
                    lastSettingsPackage == eventPkg &&
                    lastSettingsClassUpdatedElapsedMs > 0L &&
                    (nowElapsed - lastSettingsClassUpdatedElapsedMs) <= CLASS_FRESHNESS_MS
                ) {
                    lastSettingsActivityClass
                } else {
                    ""
                }
                val inKnownA11yContext = eventPkg == "com.samsung.accessibility" ||
                    ACCESSIBILITY_CLASS_SUBSTRINGS.any { freshClassLower.contains(it) } ||
                    freshClassLower.contains("accessibility")
                if (inKnownA11yContext) {
                    return MatchDecision(
                        surfaceKey = "watchdog_click_a11y:$eventPkg",
                        isOverlayGuard = false,
                        reason = if (clickedFocusLock) "click_focuslock_in_a11y" else "click_disable_in_a11y"
                    )
                }

                // Guard against false positives when opening Settings -> Apps -> FocusLock (App Info)
                val confirmedA11ySurface = scanCandidateWindowsMatch(selfPkg) { winPkg, clsLower, scan ->
                    if (APP_INFO_CLASS_SUBSTRINGS.any { clsLower.contains(it) }) return@scanCandidateWindowsMatch false
                    val texts = scan.textsLower
                    val isGeneralAppInfo = texts.any { it == "force stop" || it.contains("إيقاف إجباري") } &&
                        texts.any { t -> APP_INFO_SECONDARY_MARKERS.any { t.contains(it) } }
                    if (isGeneralAppInfo) return@scanCandidateWindowsMatch false

                    val isA11ySurface = texts.any { t ->
                        INSTALLED_APPS_LIST_MARKERS.any { t.contains(it) } ||
                            ACCESSIBILITY_MARKERS.any { t.contains(it) } ||
                            FOCUSLOCK_DISABLE_DIALOG_MARKERS.any { t.contains(it) }
                    } || winPkg == "com.samsung.accessibility"
                    isA11ySurface && (clickedFocusLock || scan.hasAnyFocusLockIdentity)
                }
                if (confirmedA11ySurface) {
                    return MatchDecision(
                        surfaceKey = "watchdog_click_a11y:$eventPkg",
                        isOverlayGuard = false,
                        reason = "click_focuslock_a11y_surface"
                    )
                }
            }
        }

        if (watchArmed && eventPkg == DEVICE_CARE_PACKAGE) {
            val clickedFocusLock = clickedTexts.any { txt ->
                FOCUSLOCK_IDENTITY_MARKERS.any { marker -> txt.contains(marker) }
            }
            if (clickedFocusLock) {
                val confirmedSleepSurface = scanCandidateWindowsMatch(selfPkg) { _, _, scan ->
                    scan.textsLower.any { t ->
                        DEVICE_CARE_SLEEP_MARKERS.any { t.contains(it) }
                    }
                }
                if (confirmedSleepSurface) {
                    return MatchDecision(
                        surfaceKey = "watchdog_click_device_care:$eventPkg",
                        isOverlayGuard = false,
                        reason = "click_device_care_focuslock"
                    )
                }
            }
        }

        return null
    }

    private fun scanCandidateWindowsMatch(
        selfPkg: String,
        predicate: (windowPkg: String, activityClassLower: String, scan: WindowScanResult) -> Boolean
    ): Boolean {
        val candidateWindows = collectCandidateRoots(selfPkg)
        if (candidateWindows.isEmpty()) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        try {
            for ((winPkg, root) in candidateWindows) {
                val clsLower = if (
                    lastSettingsPackage == winPkg &&
                    lastSettingsClassUpdatedElapsedMs > 0L &&
                    (nowElapsed - lastSettingsClassUpdatedElapsedMs) <= CLASS_FRESHNESS_MS
                ) {
                    lastSettingsActivityClass
                } else {
                    ""
                }
                val scan = scanWindowBounded(root)
                if (predicate(winPkg, clsLower, scan)) {
                    return true
                }
            }
            return false
        } finally {
            for ((_, root) in candidateWindows) {
                recycleQuietly(root)
            }
        }
    }

    private fun collectClickedRowTexts(
        source: AccessibilityNodeInfo,
        out: MutableSet<String>
    ) {
        val beforeSize = out.size
        val queue = ArrayDeque<NodeFrame>()
        queue.add(NodeFrame(source, 0))
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < MAX_CLICK_NODES) {
                val frame = queue.removeFirst()
                val node = frame.node
                visited++

                node.text?.toString()?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let {
                    out.add(it)
                }
                node.contentDescription?.toString()?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let {
                    out.add(it)
                }

                if (frame.depth < MAX_CLICK_DEPTH && visited < MAX_CLICK_NODES) {
                    val childCount = node.childCount
                    for (i in 0 until childCount) {
                        if (visited + queue.size >= MAX_CLICK_NODES) break
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        queue.addLast(NodeFrame(child, frame.depth + 1))
                    }
                }
                if (node !== source) {
                    recycleQuietly(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                val rem = queue.removeFirst().node
                if (rem !== source) {
                    recycleQuietly(rem)
                }
            }
        }

        // If the tapped node itself had no label (e.g. a switch inside a row container), peek at siblings once
        if (out.size == beforeSize) {
            val parent = runCatching { source.parent }.getOrNull() ?: return
            try {
                val siblingCount = parent.childCount.coerceAtMost(MAX_CLICK_PARENT_CHILDREN)
                for (i in 0 until siblingCount) {
                    val sib = runCatching { parent.getChild(i) }.getOrNull() ?: continue
                    try {
                        sib.text?.toString()?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let {
                            out.add(it)
                        }
                        sib.contentDescription?.toString()?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let {
                            out.add(it)
                        }
                    } finally {
                        if (sib !== source) {
                            recycleQuietly(sib)
                        }
                    }
                }
            } finally {
                recycleQuietly(parent)
            }
        }
    }

    private fun collectCandidateRoots(selfPkg: String): List<Pair<String, AccessibilityNodeInfo>> {
        val result = ArrayList<Pair<String, AccessibilityNodeInfo>>(4)
        val interactiveWindows = runCatching { windows }.getOrNull()
        if (!interactiveWindows.isNullOrEmpty()) {
            for (win in interactiveWindows) {
                val winType = win.type
                if (winType != AccessibilityWindowInfo.TYPE_APPLICATION &&
                    winType != AccessibilityWindowInfo.TYPE_SYSTEM
                ) {
                    continue
                }
                val root = runCatching { win.root }.getOrNull() ?: continue
                val winPkg = root.packageName?.toString()
                if (winPkg == null || winPkg == selfPkg || !GUARDED_SETTINGS_PACKAGES.contains(winPkg)) {
                    recycleQuietly(root)
                    continue
                }
                result.add(winPkg to root)
            }
        }

        if (result.isEmpty()) {
            val fallback = runCatching { rootInActiveWindow }.getOrNull()
            if (fallback != null) {
                val pkg = fallback.packageName?.toString()
                if (pkg != null && pkg != selfPkg && GUARDED_SETTINGS_PACKAGES.contains(pkg)) {
                    result.add(pkg to fallback)
                } else {
                    recycleQuietly(fallback)
                }
            }
        }

        return result
    }

    private fun handleHistoryGuardedAppEvent(
        event: AccessibilityEvent,
        targetPkg: String,
        eventType: Int
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        var effectiveClass = ""

        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val rawClass = event.className?.toString()?.trim().orEmpty()
            // Zero-latency fast-path check on (packageName, className) BEFORE any node-tree traversal
            val fast = GoogleAppGuardMath.evaluateFastPath(targetPkg, rawClass)
            when (fast.action) {
                FastPathAction.ALLOW -> {
                    if (rawClass.isNotEmpty() &&
                        !rawClass.startsWith("android.widget.") &&
                        !rawClass.startsWith("android.view.")
                    ) {
                        lastHistoryAppClass[targetPkg] = rawClass
                        lastHistoryAppClassUpdatedMs[targetPkg] = nowElapsed
                    }
                    return
                }

                FastPathAction.BLOCK -> {
                    bounceHistoryGuardedApp(targetPkg, fast.reason, nowElapsed)
                    return
                }

                FastPathAction.INSPECT_TREE -> {
                    if (rawClass.isNotEmpty() &&
                        !rawClass.startsWith("android.widget.") &&
                        !rawClass.startsWith("android.view.")
                    ) {
                        lastHistoryAppClass[targetPkg] = rawClass
                        lastHistoryAppClassUpdatedMs[targetPkg] = nowElapsed
                        effectiveClass = rawClass
                    } else {
                        // Dialog/popup/bottom-sheet over Chrome or GMS: inspect without letting a stale
                        // ChromeTabbedActivity fast-allow suppress the dialog text check.
                        effectiveClass = rawClass
                    }
                }
            }
        } else {
            val updatedMs = lastHistoryAppClassUpdatedMs[targetPkg] ?: 0L
            effectiveClass = if (updatedMs > 0L && (nowElapsed - updatedMs) <= CLASS_FRESHNESS_MS) {
                lastHistoryAppClass[targetPkg].orEmpty()
            } else {
                ""
            }
            if (effectiveClass.isNotEmpty()) {
                val cachedFast = GoogleAppGuardMath.evaluateFastPath(targetPkg, effectiveClass)
                when (cachedFast.action) {
                    FastPathAction.ALLOW -> return
                    FastPathAction.BLOCK -> {
                        bounceHistoryGuardedApp(targetPkg, cachedFast.reason, nowElapsed)
                        return
                    }
                    FastPathAction.INSPECT_TREE -> Unit
                }
            }
        }

        val roots = collectRootsForPackage(targetPkg)
        if (roots.isEmpty()) return

        var blockReason: String? = null
        try {
            for (root in roots) {
                val scan = scanWindowBounded(root)
                val decision = GoogleAppGuardMath.evaluate(
                    packageName = targetPkg,
                    activityClassName = effectiveClass,
                    nodeTexts = scan.textsLower
                )
                if (decision.action == GoogleAppGuardAction.ALLOW && decision.reason.startsWith("gemini_")) {
                    return
                }
                if (decision.action == GoogleAppGuardAction.BLOCK && blockReason == null) {
                    blockReason = decision.reason
                }
            }
        } finally {
            for (root in roots) {
                recycleQuietly(root)
            }
        }

        val reason = blockReason ?: return
        bounceHistoryGuardedApp(targetPkg, reason, nowElapsed)
    }

    private fun bounceHistoryGuardedApp(targetPkg: String, reason: String, nowElapsed: Long) {
        if (!GoogleAppGuardMath.shouldBounce(nowElapsed, lastHistoryAppBounceElapsedMs)) {
            return
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        lastHistoryAppClass.remove(targetPkg)
        lastHistoryAppClassUpdatedMs.remove(targetPkg)
        lastHistoryAppBounceElapsedMs = nowElapsed

        val logKey = "history_guard:$targetPkg:$reason"
        if (lastLoggedKey != logKey || (nowElapsed - lastLogElapsedMs) >= LOG_RATE_LIMIT_MS) {
            lastLoggedKey = logKey
            lastLogElapsedMs = nowElapsed
            Log.i(TAG, "History guard ($targetPkg) bounced to HOME (reason=$reason)")
        }
    }

    private fun collectRootsForPackage(targetPkg: String): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>(2)
        val interactiveWindows = runCatching { windows }.getOrNull()
        if (!interactiveWindows.isNullOrEmpty()) {
            for (win in interactiveWindows) {
                val winType = win.type
                if (winType != AccessibilityWindowInfo.TYPE_APPLICATION &&
                    winType != AccessibilityWindowInfo.TYPE_SYSTEM
                ) {
                    continue
                }
                val root = runCatching { win.root }.getOrNull() ?: continue
                if (root.packageName?.toString() == targetPkg) {
                    result.add(root)
                } else {
                    recycleQuietly(root)
                }
            }
        }
        if (result.isEmpty()) {
            val fallback = runCatching { rootInActiveWindow }.getOrNull()
            if (fallback != null) {
                if (fallback.packageName?.toString() == targetPkg) {
                    result.add(fallback)
                } else {
                    recycleQuietly(fallback)
                }
            }
        }
        return result
    }

    private fun scanWindowBounded(root: AccessibilityNodeInfo): WindowScanResult {
        val texts = ArrayList<String>(48)
        var hasFocusLockIdentity = false
        val queue = ArrayDeque<NodeFrame>()
        queue.add(NodeFrame(root, 0))
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val frame = queue.removeFirst()
                val node = frame.node
                visited++

                val nodeText = node.text?.toString()?.trim()
                if (!nodeText.isNullOrEmpty()) {
                    val lower = nodeText.lowercase(Locale.US)
                    texts.add(lower)
                    if (!hasFocusLockIdentity && FOCUSLOCK_IDENTITY_MARKERS.any { lower.contains(it) }) {
                        hasFocusLockIdentity = true
                    }
                }

                val contentDesc = node.contentDescription?.toString()?.trim()
                if (!contentDesc.isNullOrEmpty()) {
                    val lower = contentDesc.lowercase(Locale.US)
                    texts.add(lower)
                    if (!hasFocusLockIdentity && FOCUSLOCK_IDENTITY_MARKERS.any { lower.contains(it) }) {
                        hasFocusLockIdentity = true
                    }
                }

                if (frame.depth < MAX_DEPTH && visited < MAX_NODES) {
                    val childCount = node.childCount
                    for (i in 0 until childCount) {
                        if (visited + queue.size >= MAX_NODES) break
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        queue.addLast(NodeFrame(child, frame.depth + 1))
                    }
                }

                if (node !== root) {
                    recycleQuietly(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                val remaining = queue.removeFirst().node
                if (remaining !== root) {
                    recycleQuietly(remaining)
                }
            }
        }

        return WindowScanResult(
            textsLower = texts,
            hasAnyFocusLockIdentity = hasFocusLockIdentity
        )
    }

    private fun evaluateWindow(
        windowPkg: String,
        activityClassLower: String,
        scan: WindowScanResult,
        watchArmed: Boolean,
        overlayArmed: Boolean,
        historyArmed: Boolean,
        grayscaleLocked: Boolean,
        blockEntireOverlay: Boolean,
        protectedTokens: Set<String>
    ): MatchDecision? {
        val texts = scan.textsLower

        if (ACCESSIBILITY_SETTINGS_PACKAGES.contains(windowPkg) &&
            isUsageAccessSettingsTemporarilyExempt(activityClassLower, texts)
        ) {
            return null
        }

        // Surface A: Accessibility Settings self-defense (watchdog_lock)
        if (watchArmed && ACCESSIBILITY_SETTINGS_PACKAGES.contains(windowPkg)) {
            val isAccessibilityClass = ACCESSIBILITY_CLASS_SUBSTRINGS.any {
                activityClassLower.contains(it)
            } || (
                activityClassLower.contains("advancedsettings") &&
                    (windowPkg == "com.samsung.accessibility" || activityClassLower.contains("accessibility"))
                )
            if (isAccessibilityClass) {
                return MatchDecision(
                    surfaceKey = "watchdog_a11y_class:$windowPkg",
                    isOverlayGuard = false,
                    reason = "class=$activityClassLower"
                )
            }

            if (scan.hasAnyFocusLockIdentity) {
                val hasDisableDialog = texts.any { t ->
                    FOCUSLOCK_DISABLE_DIALOG_MARKERS.any { t.contains(it) }
                }
                if (hasDisableDialog) {
                    return MatchDecision(
                        surfaceKey = "watchdog_a11y_dialog:$windowPkg",
                        isOverlayGuard = false,
                        reason = "disable_dialog"
                    )
                }

                val hasInstalledList = texts.any { t ->
                    INSTALLED_APPS_LIST_MARKERS.any { t.contains(it) }
                }
                if (hasInstalledList) {
                    return MatchDecision(
                        surfaceKey = "watchdog_a11y_installed:$windowPkg",
                        isOverlayGuard = false,
                        reason = "installed_apps_list"
                    )
                }

                val hasA11yMarker = texts.any { t ->
                    ACCESSIBILITY_MARKERS.any { t.contains(it) }
                }
                val inSamsungA11yPkg = windowPkg == "com.samsung.accessibility"
                val hasTurnOffInA11y = inSamsungA11yPkg && texts.any { t ->
                    t == "turn off" || t == "stop" || t.contains("turn off ")
                }
                if (hasA11yMarker || hasTurnOffInA11y) {
                    return MatchDecision(
                        surfaceKey = "watchdog_a11y_text:$windowPkg",
                        isOverlayGuard = false,
                        reason = if (hasTurnOffInA11y) "samsung_a11y_turn_off" else "focuslock_a11y_controls"
                    )
                }
            }
        }

        // Surface B: Samsung Device Care Deep Sleep / Sleeping Apps / Power Saving (watchdog_lock)
        if (watchArmed && windowPkg == DEVICE_CARE_PACKAGE && scan.hasAnyFocusLockIdentity) {
            val hasSleepMarker = texts.any { t ->
                DEVICE_CARE_SLEEP_MARKERS.any { t.contains(it) }
            }
            if (hasSleepMarker) {
                return MatchDecision(
                    surfaceKey = "watchdog_device_care:$windowPkg",
                    isOverlayGuard = false,
                    reason = "device_care_sleep_focuslock"
                )
            }
        }

        // Surface C: Surgical "Appear on top" guard (overlay_guard_lock)
        if (overlayArmed && ACCESSIBILITY_SETTINGS_PACKAGES.contains(windowPkg)) {
            val isOverlayClass = OVERLAY_CLASS_SUBSTRINGS.any { activityClassLower.contains(it) }

            val isGeneralAppInfo = APP_INFO_CLASS_SUBSTRINGS.any { activityClassLower.contains(it) } ||
                (
                    texts.any { it == "force stop" || it.contains("إيقاف إجباري") } &&
                        texts.any { t -> APP_INFO_SECONDARY_MARKERS.any { t.contains(it) } }
                    )

            val hasOverlayText = !isGeneralAppInfo && (
                texts.any { t -> OVERLAY_TEXT_MARKERS.any { t.contains(it) } } ||
                    (
                        texts.any { it.contains("allow permission") } &&
                            texts.any { it.contains("appear on top") || it.contains("other apps") }
                        )
                )

            if (isOverlayClass || hasOverlayText) {
                val reason = if (isOverlayClass) "class=$activityClassLower" else "appear_on_top_text"
                if (blockEntireOverlay) {
                    return MatchDecision(
                        surfaceKey = "overlay_all:$windowPkg",
                        isOverlayGuard = true,
                        reason = reason
                    )
                }
                val hasProtectedApp = scan.hasAnyFocusLockIdentity || texts.any { t ->
                    protectedTokens.any { token -> t.contains(token) }
                }
                if (hasProtectedApp) {
                    return MatchDecision(
                        surfaceKey = "overlay_protected:$windowPkg",
                        isOverlayGuard = true,
                        reason = "$reason+protected_app"
                    )
                }
            }
        }

        // Surface D: Settings -> Google activity/history deletion guard (History Accountability Lock)
        if (historyArmed && ACCESSIBILITY_SETTINGS_PACKAGES.contains(windowPkg)) {
            val historyDecision = GoogleAppGuardMath.evaluate(
                packageName = windowPkg,
                activityClassName = activityClassLower,
                nodeTexts = texts
            )
            if (historyDecision.action == GoogleAppGuardAction.BLOCK) {
                return MatchDecision(
                    surfaceKey = "history_settings:$windowPkg",
                    isOverlayGuard = false,
                    reason = historyDecision.reason
                )
            }
        }

        // Surface E: Colour/Color correction guard while Grayscale is ON and Core-Timer-locked
        if (grayscaleLocked && ACCESSIBILITY_SETTINGS_PACKAGES.contains(windowPkg)) {
            if (GoogleAppGuardMath.isColorCorrectionSettingsScreen(activityClassLower, texts)) {
                return MatchDecision(
                    surfaceKey = "grayscale_color_correction:$windowPkg",
                    isOverlayGuard = false,
                    reason = "color_correction_settings"
                )
            }
        }

        return null
    }

    private fun triggerGuardBounce(
        decision: MatchDecision,
        bypassThrottle: Boolean = false,
        pressBackFirst: Boolean = false
    ) {
        // Attach the opaque touch-eating shield immediately — zero cooldown gap
        showShieldOverlayImmediate(decision.surfaceKey)

        if (decision.surfaceKey.startsWith("grayscale_color_correction")) {
            runCatching { ZenRuleManager.reconcileGrayscaleIfLocked(applicationContext) }
        }

        val now = SystemClock.elapsedRealtime()
        val elapsedSinceLast = now - lastBounceElapsedMs
        if (!bypassThrottle && lastBounceElapsedMs > 0L && elapsedSinceLast < BOUNCE_THROTTLE_MS) {
            return
        }

        if (pressBackFirst) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        lastSettingsPackage = null
        lastSettingsActivityClass = ""
        lastSettingsClassUpdatedElapsedMs = 0L
        lastBounceElapsedMs = now

        val logKey = "${decision.surfaceKey}:HOME_SHIELD"
        if (lastLoggedKey != logKey || (now - lastLogElapsedMs) >= LOG_RATE_LIMIT_MS) {
            lastLoggedKey = logKey
            lastLogElapsedMs = now
            when {
                decision.isOverlayGuard -> {
                    val modeLabel = if (overlayBlockEntireScreen) "entire_screen" else "protected_only"
                    Log.i(
                        TAG,
                        "Overlay guard blocked Appear-on-top Settings (mode=$modeLabel, action=HOME+SHIELD, reason=${decision.reason})"
                    )
                }
                decision.surfaceKey.startsWith("grayscale_color_correction") -> {
                    Log.i(
                        TAG,
                        "Grayscale guard blocked Colour correction Settings & re-asserted daltonizer (reason=${decision.reason})"
                    )
                }
                decision.surfaceKey.startsWith("history_settings") -> {
                    Log.i(
                        TAG,
                        "History guard blocked Settings Google Activity screen (reason=${decision.reason})"
                    )
                }
                else -> {
                    Log.i(
                        TAG,
                        "Watchdog self-defense blocked Accessibility Settings (action=HOME+SHIELD, reason=${decision.reason})"
                    )
                }
            }
        }
    }

    private fun buildShieldOverlayView(): View {
        val horizontalPadPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            24f,
            resources.displayMetrics
        ).toInt()
        val label = TextView(this).apply {
            text = "FOCUSLOCK SHIELD // PROTECTED SETTING"
            setTextColor(Color.parseColor("#FFB74D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(horizontalPadPx, horizontalPadPx, horizontalPadPx, horizontalPadPx)
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = false
            setOnTouchListener { _, _ -> true }
            addView(
                label,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }
    }

    private fun showShieldOverlayImmediate(triggerReason: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { showShieldOverlayImmediate(triggerReason) }
            return
        }
        mainHandler.removeCallbacks(nonSettingsDismissRunnable)
        mainHandler.removeCallbacks(postHomeWindowCheckRunnable)
        mainHandler.removeCallbacks(hardFailsafeDismissRunnable)
        nonSettingsDismissScheduled = false

        if (!shieldAttached) {
            val wm = getSystemService(WindowManager::class.java)
            if (wm == null) {
                Log.w(TAG, "SettingsGuard overlay skipped: WindowManager unavailable")
                return
            }
            val view = buildShieldOverlayView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                // MUST NOT include FLAG_NOT_TOUCHABLE — eats 100% of rapid double-taps
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            val added = runCatching {
                wm.addView(view, params)
            }.onFailure { err ->
                Log.w(TAG, "SettingsGuard overlay addView failed ($triggerReason)", err)
            }.isSuccess
            if (added) {
                shieldOverlayView = view
                shieldAttached = true
            } else {
                shieldOverlayView = null
                shieldAttached = false
                return
            }
        }

        // Unconditional safety backstops: confirm Home at 350ms and hard-dismiss at 1,500ms
        mainHandler.postDelayed(postHomeWindowCheckRunnable, SHIELD_NON_SETTINGS_DISMISS_MS)
        mainHandler.postDelayed(hardFailsafeDismissRunnable, SHIELD_HARD_TTL_MS)
    }

    private fun scheduleShieldDismissAfterNonSettings() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { scheduleShieldDismissAfterNonSettings() }
            return
        }
        if (!shieldAttached || nonSettingsDismissScheduled) return
        nonSettingsDismissScheduled = true
        mainHandler.postDelayed(nonSettingsDismissRunnable, SHIELD_NON_SETTINGS_DISMISS_MS)
    }

    private fun checkActiveWindowForEarlyDismiss() {
        if (!shieldAttached) return
        val roots = collectCandidateRoots(packageName)
        val hasSettingsWindow = roots.isNotEmpty()
        for ((_, root) in roots) {
            recycleQuietly(root)
        }
        if (!hasSettingsWindow) {
            dismissShieldOverlayImmediate("home_confirmed_350ms")
        } else {
            // Re-check once more soon; hard_ttl_1500ms remains armed as the absolute ceiling
            mainHandler.postDelayed(postHomeWindowCheckRunnable, 150L)
        }
    }

    private fun dismissShieldOverlayImmediate(reason: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dismissShieldOverlayImmediate(reason) }
            return
        }
        mainHandler.removeCallbacks(hardFailsafeDismissRunnable)
        mainHandler.removeCallbacks(nonSettingsDismissRunnable)
        mainHandler.removeCallbacks(postHomeWindowCheckRunnable)
        nonSettingsDismissScheduled = false

        val view = shieldOverlayView
        shieldOverlayView = null
        shieldAttached = false
        if (view != null) {
            val wm = getSystemService(WindowManager::class.java)
            runCatching { wm?.removeViewImmediate(view) }
                .onFailure { runCatching { wm?.removeView(view) } }
            Log.d(TAG, "SettingsGuard overlay dismissed (reason=$reason)")
        }
    }

    private fun recycleQuietly(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    override fun onInterrupt() {
        dismissShieldOverlayImmediate("onInterrupt")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        unregisterPrefsListener()
        unregisterQuickBlockPrefsListener()
        detoxCacheHelper.detach()
        unregisterScreenStateReceiver()
        dismissShieldOverlayImmediate("onUnbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterPrefsListener()
        unregisterQuickBlockPrefsListener()
        detoxCacheHelper.detach()
        unregisterScreenStateReceiver()
        runCatching { quickBlockExecutor.shutdownNow() }
        dismissShieldOverlayImmediate("onDestroy")
        super.onDestroy()
    }
}
