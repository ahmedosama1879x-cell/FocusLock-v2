package com.focuslock.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.ArrayDeque
import java.util.Locale

/**
 * Dedicated AccessibilityService for M7.5 Vault guards:
 * - Guards Accessibility Settings & Samsung Device Care sleeping rules when `watchdog_lock` is armed.
 * - Surgically guards "Appear on top" (SYSTEM_ALERT_WINDOW) Settings screens when `overlay_guard_lock`
 *   is armed, without touching DISALLOW_APPS_CONTROL.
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

        val GUARDED_SETTINGS_PACKAGES: Set<String> =
            ACCESSIBILITY_SETTINGS_PACKAGES + DEVICE_CARE_PACKAGE

        private const val MAX_NODES = 120
        private const val MAX_DEPTH = 10
        private const val DEBOUNCE_MS = 450L
        private const val ESCALATION_WINDOW_MS = 1_500L
        private const val LOG_RATE_LIMIT_MS = 1_500L
        private const val CLASS_FRESHNESS_MS = 2_000L

        private val WATCHED_PREF_KEYS: Set<String> = setOf(
            WatchdogPreferences.DE_KEY_WATCHDOG_LOCK_ENABLED,
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_LOCK_ENABLED,
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN,
            WatchdogPreferences.DE_KEY_PROTECTED_COMPANION_PACKAGES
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

    // Strong reference prevents SharedPreferences' WeakHashMap from collecting the listener
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var registeredPrefs: SharedPreferences? = null

    private var lastSettingsPackage: String? = null
    private var lastSettingsActivityClass: String = ""
    private var lastSettingsClassUpdatedElapsedMs: Long = 0L
    private var lastBounceElapsedMs: Long = 0L
    private var lastMatchedSurfaceKey: String? = null
    private var consecutiveMatches: Int = 0
    private var lastLogElapsedMs: Long = 0L
    private var lastLoggedKey: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val dePrefs = WatchdogPreferences.getDirectBootSharedPreferences(applicationContext)
        refreshCachedPolicyState(dePrefs)
        registerPrefsListener(dePrefs)
        Log.i(
            TAG,
            "SettingsGuardAccessibilityService connected (watchdogLock=$watchdogLockArmed, overlayGuard=$overlayGuardLockArmed, blockEntire=$overlayBlockEntireScreen)"
        )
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

    private fun refreshCachedPolicyState(dePrefs: SharedPreferences) {
        val watchdog = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_WATCHDOG_LOCK_ENABLED, false)
        val overlay = dePrefs.getBoolean(WatchdogPreferences.DE_KEY_OVERLAY_GUARD_LOCK_ENABLED, false)
        val blockEntire = dePrefs.getBoolean(
            WatchdogPreferences.DE_KEY_OVERLAY_GUARD_BLOCK_ENTIRE_SCREEN,
            true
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

        if (!watchdog && !overlay) {
            resetBounceState()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val watchArmed = watchdogLockArmed
        val overlayArmed = overlayGuardLockArmed
        if (!watchArmed && !overlayArmed) return

        val selfPkg = packageName
        val eventPkg = event.packageName?.toString()
        if (eventPkg == selfPkg) {
            resetBounceState()
            return
        }

        val eventType = event.eventType
        val isWindowEvent = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (!isWindowEvent) return

        if (eventPkg != null && !GUARDED_SETTINGS_PACKAGES.contains(eventPkg)) {
            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                lastSettingsPackage = null
                lastSettingsActivityClass = ""
                lastSettingsClassUpdatedElapsedMs = 0L
                resetBounceState()
            }
            return
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && eventPkg != null) {
            val rawClass = event.className?.toString()?.trim().orEmpty()
            if (rawClass.isNotEmpty() &&
                !rawClass.startsWith("android.widget.") &&
                !rawClass.startsWith("android.view.")
            ) {
                lastSettingsPackage = eventPkg
                lastSettingsActivityClass = rawClass.lowercase(Locale.US)
                lastSettingsClassUpdatedElapsedMs = SystemClock.elapsedRealtime()
            }
        }

        val candidateWindows = collectCandidateRoots(selfPkg)
        if (candidateWindows.isEmpty()) return

        var matched: MatchDecision? = null
        val nowElapsed = SystemClock.elapsedRealtime()
        try {
            for ((winPkg, root) in candidateWindows) {
                val activityClassLower = if (
                    lastSettingsPackage == winPkg &&
                    lastSettingsClassUpdatedElapsedMs > 0L &&
                    (nowElapsed - lastSettingsClassUpdatedElapsedMs) <= CLASS_FRESHNESS_MS
                ) {
                    lastSettingsActivityClass
                } else {
                    ""
                }
                val scan = scanWindowBounded(root)
                val decision = evaluateWindow(
                    windowPkg = winPkg,
                    activityClassLower = activityClassLower,
                    scan = scan,
                    watchArmed = watchArmed,
                    overlayArmed = overlayArmed,
                    blockEntireOverlay = overlayBlockEntireScreen,
                    protectedTokens = protectedOverlayTokens
                )
                if (decision != null) {
                    matched = decision
                    break
                }
            }
        } finally {
            for ((_, root) in candidateWindows) {
                recycleQuietly(root)
            }
        }

        if (matched == null) {
            resetBounceState()
            return
        }

        triggerDebouncedBounce(matched)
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
        blockEntireOverlay: Boolean,
        protectedTokens: Set<String>
    ): MatchDecision? {
        val texts = scan.textsLower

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

        return null
    }

    private fun triggerDebouncedBounce(decision: MatchDecision) {
        val now = SystemClock.elapsedRealtime()
        val elapsedSinceLast = now - lastBounceElapsedMs
        if (lastBounceElapsedMs > 0L && elapsedSinceLast < DEBOUNCE_MS) {
            return
        }

        val escalateHome = lastMatchedSurfaceKey == decision.surfaceKey &&
            consecutiveMatches >= 1 &&
            elapsedSinceLast in DEBOUNCE_MS..ESCALATION_WINDOW_MS

        val action = if (escalateHome) {
            GLOBAL_ACTION_HOME
        } else {
            GLOBAL_ACTION_BACK
        }

        performGlobalAction(action)
        lastSettingsPackage = null
        lastSettingsActivityClass = ""
        lastSettingsClassUpdatedElapsedMs = 0L
        lastBounceElapsedMs = now
        if (escalateHome) {
            consecutiveMatches = 0
            lastMatchedSurfaceKey = null
        } else {
            consecutiveMatches = 1
            lastMatchedSurfaceKey = decision.surfaceKey
        }

        val logKey = "${decision.surfaceKey}:${if (escalateHome) "HOME" else "BACK"}"
        if (lastLoggedKey != logKey || (now - lastLogElapsedMs) >= LOG_RATE_LIMIT_MS) {
            lastLoggedKey = logKey
            lastLogElapsedMs = now
            val actionLabel = if (escalateHome) "HOME" else "BACK"
            if (decision.isOverlayGuard) {
                val modeLabel = if (overlayBlockEntireScreen) "entire_screen" else "protected_only"
                Log.i(
                    TAG,
                    "Overlay guard blocked Appear-on-top Settings (mode=$modeLabel, action=$actionLabel, reason=${decision.reason})"
                )
            } else {
                Log.i(
                    TAG,
                    "Watchdog self-defense blocked Accessibility Settings (action=$actionLabel, reason=${decision.reason})"
                )
            }
        }
    }

    private fun resetBounceState() {
        consecutiveMatches = 0
        lastMatchedSurfaceKey = null
    }

    private fun recycleQuietly(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    override fun onInterrupt() {
        resetBounceState()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        unregisterPrefsListener()
        resetBounceState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterPrefsListener()
        resetBounceState()
        super.onDestroy()
    }
}
