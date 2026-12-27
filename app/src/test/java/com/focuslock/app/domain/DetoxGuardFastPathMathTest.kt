package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetoxGuardFastPathMathTest {

    private val historyPackages = setOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.gms",
        "com.android.chrome"
    )

    @Test
    fun nonSettingsContentChangedEvents_areIgnoredDuringDetoxZeroFlood() {
        // Non-guarded packages (Launcher, SystemUI, user apps) are immediately dropped
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.sec.android.app.launcher"))
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.android.systemui"))
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.whatsapp"))
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.instagram.android"))
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent(null))
        assertFalse(DetoxGuardFastPathMath.shouldProcessContentChangedEvent(""))

        // Chrome/Google ignored when history guard is off, processed only when armed
        assertFalse(
            DetoxGuardFastPathMath.shouldProcessContentChangedEvent(
                "com.android.chrome", historyGuardArmed = false, historyGuardedPackages = historyPackages
            )
        )
        assertTrue(
            DetoxGuardFastPathMath.shouldProcessContentChangedEvent(
                "com.android.chrome", historyGuardArmed = true, historyGuardedPackages = historyPackages
            )
        )

        // Guarded settings/accessibility/packageinstaller packages are processed
        assertTrue(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.android.settings"))
        assertTrue(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.samsung.accessibility"))
        assertTrue(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.samsung.android.lool"))
        assertTrue(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.android.packageinstaller"))
        assertTrue(DetoxGuardFastPathMath.shouldProcessContentChangedEvent("com.google.android.packageinstaller"))

        // Dispatch priority returns IGNORE_CONTENT_FLOOD for non-settings content events
        val decision = DetoxGuardFastPathMath.resolveEventDispatchPriority(
            isContentChanged = true,
            isStateChanged = false,
            packageName = "com.sec.android.app.launcher",
            className = "android.widget.FrameLayout",
            eventTexts = emptyList(),
            watchArmed = true,
            detoxShouldRedirect = true
        )
        assertEquals(AccessibilityDispatchDecision.IGNORE_CONTENT_FLOOD, decision)
    }

    @Test
    fun windowStateChanged_triggersZeroMsRedirectOnPackageChangeAndCoalescesDuplicatesWithin250ms() {
        val launcher = "com.sec.android.app.launcher"
        val instagram = "com.instagram.android"

        // 0ms delay when switching from Settings/whitelisted app (lastRedirectPackage cleared to "")
        assertTrue(
            DetoxGuardFastPathMath.shouldDispatchDetoxRedirect(
                targetPackage = launcher,
                lastRedirectPackage = "",
                nowElapsedMs = 10_000L,
                lastRedirectElapsedMs = 0L
            )
        )

        // Duplicate same-package event within 200ms (<= 250ms) is cleanly coalesced
        assertFalse(
            DetoxGuardFastPathMath.shouldDispatchDetoxRedirect(
                targetPackage = launcher,
                lastRedirectPackage = launcher,
                nowElapsedMs = 10_150L,
                lastRedirectElapsedMs = 10_000L
            )
        )

        // Same-package event at/after debounce window (>= 200ms, <= 250ms) dispatches again
        assertTrue(DetoxGuardFastPathMath.SAME_PACKAGE_REDIRECT_DEBOUNCE_MS <= 250L)
        assertTrue(
            DetoxGuardFastPathMath.shouldDispatchDetoxRedirect(
                targetPackage = launcher,
                lastRedirectPackage = launcher,
                nowElapsedMs = 10_200L,
                lastRedirectElapsedMs = 10_000L
            )
        )

        // Switching to a different non-whitelisted app triggers at 0ms even 10ms after previous redirect
        assertTrue(
            DetoxGuardFastPathMath.shouldDispatchDetoxRedirect(
                targetPackage = instagram,
                lastRedirectPackage = launcher,
                nowElapsedMs = 10_010L,
                lastRedirectElapsedMs = 10_000L
            )
        )

        // Dispatch priority routes launcher/non-whitelisted TYPE_WINDOW_STATE_CHANGED to DETOX_REDIRECT
        val decision = DetoxGuardFastPathMath.resolveEventDispatchPriority(
            isContentChanged = false,
            isStateChanged = true,
            packageName = launcher,
            className = "com.sec.android.app.launcher.Launcher",
            eventTexts = emptyList(),
            watchArmed = true,
            detoxShouldRedirect = true
        )
        assertEquals(AccessibilityDispatchDecision.DETOX_REDIRECT, decision)
    }

    @Test
    fun protectedSettingsGuard_takesStrictPriorityOverDetoxAndAllowsNormalSettings() {
        // Accessibility -> Installed apps via event.text (SubSettings) matches synchronously
        assertNotNull(
            DetoxGuardFastPathMath.matchesPriorityZeroProtectedSettings(
                packageName = "com.android.settings",
                className = "com.android.settings.SubSettings",
                eventTexts = listOf("Installed apps"),
                watchArmed = true
            )
        )

        // Samsung Accessibility InstalledAppsActivity matches synchronously by className
        assertNotNull(
            DetoxGuardFastPathMath.matchesPriorityZeroProtectedSettings(
                packageName = "com.samsung.accessibility",
                className = "com.samsung.accessibility.installedapps.InstalledAppsActivity",
                eventTexts = emptyList(),
                watchArmed = true
            )
        )

        // Device admin settings matches synchronously
        assertNotNull(
            DetoxGuardFastPathMath.matchesPriorityZeroProtectedSettings(
                packageName = "com.android.settings",
                className = "com.android.settings.DeviceAdminAdd",
                eventTexts = listOf("Device admin apps"),
                watchArmed = true
            )
        )

        // Priority resolver chooses PROTECTED_SETTINGS_GUARD strictly BEFORE DETOX_REDIRECT
        val priorityDecision = DetoxGuardFastPathMath.resolveEventDispatchPriority(
            isContentChanged = false,
            isStateChanged = true,
            packageName = "com.samsung.accessibility",
            className = "com.samsung.accessibility.installedapps.InstalledAppsActivity",
            eventTexts = listOf("Installed apps", "FocusLock Guard"),
            watchArmed = true,
            detoxShouldRedirect = true
        )
        assertEquals(AccessibilityDispatchDecision.PROTECTED_SETTINGS_GUARD, priorityDecision)

        // Normal Settings -> Apps (Loading...) is NOT blocked by Priority-0 and does NOT trigger Detox
        assertNull(
            DetoxGuardFastPathMath.matchesPriorityZeroProtectedSettings(
                packageName = "com.android.settings",
                className = "com.android.settings.applications.ManageApplications",
                eventTexts = listOf("Apps"),
                watchArmed = true
            )
        )
        val normalSettingsDecision = DetoxGuardFastPathMath.resolveEventDispatchPriority(
            isContentChanged = false,
            isStateChanged = true,
            packageName = "com.android.settings",
            className = "com.android.settings.SubSettings",
            eventTexts = listOf("Wi-Fi"),
            watchArmed = true,
            detoxShouldRedirect = false
        )
        assertEquals(AccessibilityDispatchDecision.NONE, normalSettingsDecision)

        // Settings content-scan throttle coalesces Settings -> Apps content storms
        assertTrue(DetoxGuardFastPathMath.shouldThrottleSettingsContentScan(10_100L, 10_000L))
        assertFalse(DetoxGuardFastPathMath.shouldThrottleSettingsContentScan(10_250L, 10_000L))
    }

    @Test
    fun detoxActiveSettingsBlock_bouncesSettingsAndAccessibilityButNeverSystemUi() {
        // Active Detox immediately blocks com.android.settings and com.samsung.accessibility
        assertTrue(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.android.settings", detoxActive = true))
        assertTrue(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.samsung.accessibility", detoxActive = true))

        // Quick Settings (SystemUI) is NEVER bounced during Detox
        assertFalse(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.android.systemui", detoxActive = true))
        assertFalse(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.focuslock.app", detoxActive = true))
        assertFalse(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox(null, detoxActive = true))

        // Once Detox expires (detoxActive = false), Settings is allowed normally (subject to standard Protected Settings rules)
        assertFalse(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.android.settings", detoxActive = false))
        assertFalse(DetoxGuardFastPathMath.shouldBlockSettingsDuringDetox("com.samsung.accessibility", detoxActive = false))
    }
}
