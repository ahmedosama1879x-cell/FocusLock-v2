package com.focuslock.app.domain

import java.util.Locale

/**
 * High-level dispatch decision for [com.focuslock.app.SettingsGuardAccessibilityService]
 * when Digital Detox sets `packageNames = null`.
 */
enum class AccessibilityDispatchDecision {
    IGNORE_CONTENT_FLOOD,
    PROTECTED_SETTINGS_GUARD,
    DETOX_REDIRECT,
    NONE
}

/**
 * Pure-JVM zero-allocation fast-path rules for Accessibility event filtering,
 * Priority-0 Protected Settings detection, and snappy Detox redirect debouncing.
 */
object DetoxGuardFastPathMath {

    const val SAME_PACKAGE_REDIRECT_DEBOUNCE_MS = 200L
    const val SETTINGS_CONTENT_SCAN_THROTTLE_MS = 250L

    val ACCESSIBILITY_SETTINGS_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.android.settings.intelligence",
        "com.samsung.android.settings.intelligence",
        "com.samsung.accessibility"
    )

    val DETOX_BLOCKED_SETTINGS_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.samsung.accessibility"
    )

    val GUARDED_CONTENT_PACKAGES: Set<String> = ACCESSIBILITY_SETTINGS_PACKAGES + setOf(
        "com.samsung.android.lool",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller"
    )

    private val PRIORITY_ZERO_CLASS_MARKERS: List<String> = listOf(
        "toggleaccessibilityservice",
        "installedservices",
        "installedapps",
        "accessibilityinstalledservices",
        "accessibilityservicesettings",
        "accessibilitydetails",
        "accessibilityshortcut",
        "accessibilitybutton",
        "deviceadminadd",
        "deviceadminsettings",
        "deviceadmin"
    )

    private val PRIORITY_ZERO_TEXT_MARKERS: List<String> = listOf(
        "installed apps",
        "installed services",
        "downloaded apps",
        "downloaded services",
        "focuslock guard",
        "focuslock watchdog",
        "device admin",
        "device admin apps",
        "deactivate this device admin"
    )

    private val OVERLAY_PRIORITY_CLASS_MARKERS: List<String> = listOf(
        "drawoverlay",
        "manageoverlay",
        "systemalertwindow"
    )

    private val APP_INFO_CLASS_MARKERS: List<String> = listOf(
        "installedappdetails",
        "appinfo",
        "applicationdetails"
    )

    private val USAGE_ACCESS_CLASS_MARKERS: List<String> = listOf(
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

    /**
     * Priority-0 Detox Settings block: while Digital Detox is active, immediately bounce
     * `com.android.settings` and `com.samsung.accessibility` back to Home (`.DigitalDetoxHomeAlias`)
     * without touching `com.android.systemui` (Quick Settings toggles remain usable).
     */
    fun shouldBlockSettingsDuringDetox(
        packageName: String?,
        detoxActive: Boolean
    ): Boolean {
        if (!detoxActive || packageName.isNullOrBlank()) return false
        return DETOX_BLOCKED_SETTINGS_PACKAGES.contains(packageName.trim())
    }

    /**
     * Fast-path filter for `TYPE_WINDOW_CONTENT_CHANGED`: returns `false` immediately for any
     * non-guarded package so Detox `packageNames = null` never triggers IPC or tree scans on
     * unrelated apps, Launcher, or SystemUI.
     */
    fun shouldProcessContentChangedEvent(
        packageName: String?,
        historyGuardArmed: Boolean = false,
        historyGuardedPackages: Set<String> = emptySet()
    ): Boolean {
        if (packageName.isNullOrEmpty()) return false
        if (GUARDED_CONTENT_PACKAGES.contains(packageName)) return true
        return historyGuardArmed && historyGuardedPackages.contains(packageName)
    }

    /**
     * Synchronous Priority-0 Protected Settings detector using ONLY `event.packageName`,
     * `event.className`, and `event.text` (zero `rootInActiveWindow` / `windows` IPC latency).
     * Returns a non-null reason string when an immediate guard bounce is required.
     */
    fun matchesPriorityZeroProtectedSettings(
        packageName: String?,
        className: String?,
        eventTexts: Iterable<CharSequence?>,
        watchArmed: Boolean,
        overlayArmed: Boolean = false,
        overlayBlockEntireScreen: Boolean = false,
        usageAccessExempt: Boolean = false
    ): String? {
        if (packageName == null || !ACCESSIBILITY_SETTINGS_PACKAGES.contains(packageName)) return null
        val clsLower = className?.trim()?.lowercase(Locale.US).orEmpty()

        if (usageAccessExempt) {
            if (USAGE_ACCESS_CLASS_MARKERS.any { clsLower.contains(it) }) return null
            for (raw in eventTexts) {
                val lower = raw?.toString()?.trim()?.lowercase(Locale.US).orEmpty()
                if (lower.isNotEmpty() && USAGE_ACCESS_TEXT_MARKERS.any { lower.contains(it) }) {
                    return null
                }
            }
        }

        if (watchArmed) {
            val isProtectedClass = PRIORITY_ZERO_CLASS_MARKERS.any { clsLower.contains(it) } || (
                clsLower.contains("advancedsettings") &&
                    (packageName == "com.samsung.accessibility" || clsLower.contains("accessibility"))
                )
            if (isProtectedClass) {
                return if (clsLower.contains("deviceadmin")) "p0_device_admin_class" else "p0_a11y_class"
            }

            val isAppInfoClass = APP_INFO_CLASS_MARKERS.any { clsLower.contains(it) }
            if (!isAppInfoClass) {
                val inSamsungA11y = packageName == "com.samsung.accessibility"
                for (raw in eventTexts) {
                    val lower = raw?.toString()?.trim()?.lowercase(Locale.US).orEmpty()
                    if (lower.isEmpty()) continue
                    if (PRIORITY_ZERO_TEXT_MARKERS.any { lower.contains(it) }) {
                        return if (lower.contains("device admin")) "p0_device_admin_text" else "p0_a11y_text"
                    }
                    if (inSamsungA11y && (lower.contains("focuslock") || lower == "turn off" || lower.contains("turn off "))) {
                        return "p0_samsung_a11y_text"
                    }
                }
            }
        }

        if (overlayArmed && overlayBlockEntireScreen && OVERLAY_PRIORITY_CLASS_MARKERS.any { clsLower.contains(it) }) {
            return "p0_overlay_class"
        }

        return null
    }

    /**
     * Pure-JVM debounce gate for Detox foreground redirect:
     * - `0ms` delay when switching from a different/non-redirected package (e.g. Settings or
     *   whitelisted app -> Launcher or non-whitelisted app).
     * - Coalesces duplicate same-package events within [samePackageDebounceMs] (`<= 250ms`).
     */
    fun shouldDispatchDetoxRedirect(
        targetPackage: String,
        lastRedirectPackage: String,
        nowElapsedMs: Long,
        lastRedirectElapsedMs: Long,
        samePackageDebounceMs: Long = SAME_PACKAGE_REDIRECT_DEBOUNCE_MS
    ): Boolean {
        if (targetPackage.isBlank()) return false
        if (lastRedirectPackage != targetPackage || lastRedirectElapsedMs <= 0L) return true
        val elapsed = nowElapsedMs - lastRedirectElapsedMs
        return elapsed < 0L || elapsed >= samePackageDebounceMs
    }

    /**
     * Pure-JVM throttle gate for `TYPE_WINDOW_CONTENT_CHANGED` tree scans inside guarded Settings
     * packages (never applied to `TYPE_WINDOW_STATE_CHANGED` or `TYPE_VIEW_CLICKED`).
     */
    fun shouldThrottleSettingsContentScan(
        nowElapsedMs: Long,
        lastContentScanElapsedMs: Long,
        throttleMs: Long = SETTINGS_CONTENT_SCAN_THROTTLE_MS
    ): Boolean {
        if (lastContentScanElapsedMs <= 0L) return false
        val elapsed = nowElapsedMs - lastContentScanElapsedMs
        return elapsed in 0L until throttleMs
    }

    /**
     * Deterministic dispatch priority resolver used by unit tests and service orchestration:
     * 1. Non-guarded `TYPE_WINDOW_CONTENT_CHANGED` -> [AccessibilityDispatchDecision.IGNORE_CONTENT_FLOOD].
     * 2. Protected Settings on `TYPE_WINDOW_STATE_CHANGED` -> [AccessibilityDispatchDecision.PROTECTED_SETTINGS_GUARD].
     * 3. Detox redirect on `TYPE_WINDOW_STATE_CHANGED` -> [AccessibilityDispatchDecision.DETOX_REDIRECT].
     */
    fun resolveEventDispatchPriority(
        isContentChanged: Boolean,
        isStateChanged: Boolean,
        packageName: String?,
        className: String?,
        eventTexts: Iterable<CharSequence?>,
        watchArmed: Boolean,
        overlayArmed: Boolean = false,
        overlayBlockEntireScreen: Boolean = false,
        historyGuardArmed: Boolean = false,
        historyGuardedPackages: Set<String> = emptySet(),
        detoxShouldRedirect: Boolean = false
    ): AccessibilityDispatchDecision {
        if (isContentChanged &&
            !shouldProcessContentChangedEvent(packageName, historyGuardArmed, historyGuardedPackages)
        ) {
            return AccessibilityDispatchDecision.IGNORE_CONTENT_FLOOD
        }
        if (isStateChanged &&
            matchesPriorityZeroProtectedSettings(
                packageName = packageName,
                className = className,
                eventTexts = eventTexts,
                watchArmed = watchArmed,
                overlayArmed = overlayArmed,
                overlayBlockEntireScreen = overlayBlockEntireScreen
            ) != null
        ) {
            return AccessibilityDispatchDecision.PROTECTED_SETTINGS_GUARD
        }
        if (isStateChanged && detoxShouldRedirect) {
            return AccessibilityDispatchDecision.DETOX_REDIRECT
        }
        return AccessibilityDispatchDecision.NONE
    }
}
