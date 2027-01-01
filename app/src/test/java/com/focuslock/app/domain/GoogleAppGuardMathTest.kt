package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleAppGuardMathTest {

    @Test
    fun allowsNonGoogleAppPackagesEvenWithHistoryText() {
        val decision = GoogleAppGuardMath.evaluate(
            packageName = "com.android.chrome",
            activityClassName = "org.chromium.chrome.browser.ChromeTabbedActivity",
            nodeTexts = listOf("My Activity", "Delete activity", "Home", "Search")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, decision.action)
    }

    @Test
    fun allowsGeminiRobinActivityBeforeBlockSignals() {
        val decision = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.RobinActivity",
            nodeTexts = listOf("My Activity", "Home", "Search", "Notifications")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, decision.action)
        assertTrue(decision.reason.startsWith("gemini_class:"))
    }

    @Test
    fun allowsGeminiAndAssistantClassNamesCaseInsensitively() {
        val gemini = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.apps.GEMINI.MainActivity",
            nodeTexts = listOf("AI Mode history", "Delete last 15")
        )
        val assistant = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.apps.AssistantOverlayActivity",
            nodeTexts = listOf("Home", "Activity")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, gemini.action)
        assertEquals(GoogleAppGuardAction.ALLOW, assistant.action)
    }

    @Test
    fun allowsWhenNodeTextContainsAskGeminiOrGemini() {
        val askGemini = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.googlequicksearchbox.SearchActivity",
            nodeTexts = listOf("Ask Gemini", "My Activity", "Home", "Search")
        )
        val geminiTitle = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = null,
            nodeTexts = listOf("Gemini", "Web & App Activity")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, askGemini.action)
        assertEquals(GoogleAppGuardAction.ALLOW, geminiTitle.action)
    }

    @Test
    fun blocksAllActivityAndHistoryDeletionScreens() {
        val targets = listOf(
            "AI Mode history",
            "My Activity",
            "Web & App Activity",
            "Delete activity by date",
            "Delete last 15 min"
        )
        for (label in targets) {
            val decision = GoogleAppGuardMath.evaluate(
                packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
                activityClassName = "com.google.android.googlequicksearchbox.SearchActivity",
                nodeTexts = listOf("Google Account", label)
            )
            assertEquals("Expected BLOCK for '$label'", GoogleAppGuardAction.BLOCK, decision.action)
            assertTrue(decision.reason.startsWith("activity_history:"))
        }
    }

    @Test
    fun blocksGoogleAppBottomBarWhenTwoOrMoreTabsPresent() {
        val decision = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.googlequicksearchbox.SearchActivity",
            nodeTexts = listOf("Discover", "Home", "Search")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, decision.action)
        assertTrue(decision.reason.startsWith("google_bottom_bar:"))

        val withBadges = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = null,
            nodeTexts = listOf("Notifications, 3 unread", "Activity, tab 4 of 4")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, withBadges.action)
    }

    @Test
    fun allowsSingleBottomBarLabelOrUnrelatedOverlay() {
        val singleTab = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.googlequicksearchbox.LensActivity",
            nodeTexts = listOf("Search", "Translate")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, singleTab.action)

        val unrelatedText = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            activityClassName = "com.google.android.googlequicksearchbox.VoiceActivity",
            nodeTexts = listOf("Listening...", "Search the web", "Home screen")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, unrelatedText.action)
    }

    @Test
    fun bounceDebounceEnforcesCooldownWindow() {
        assertTrue(GoogleAppGuardMath.shouldBounce(nowElapsedMs = 1_000L, lastBounceElapsedMs = 0L))
        assertFalse(GoogleAppGuardMath.shouldBounce(nowElapsedMs = 1_200L, lastBounceElapsedMs = 1_000L, debounceMs = 350L))
        assertTrue(GoogleAppGuardMath.shouldBounce(nowElapsedMs = 1_350L, lastBounceElapsedMs = 1_000L, debounceMs = 350L))
    }

    @Test
    fun fastPathAllowsGeminiAndBlocksGoogleSearchOrActivityBeforeTreeScan() {
        val allowedClasses = listOf(
            "com.google.android.apps.search.assistant.surfaces.voice.robin.main.RobinActivity",
            "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            "com.google.android.apps.gemini.MainActivity",
            "com.google.android.voiceinteraction.VoiceInteractionSessionActivity",
            "com.google.android.apps.digitalassistant.DigitalAssistantActivity"
        )
        for (cls in allowedClasses) {
            val fast = GoogleAppGuardMath.evaluateFastPath(GoogleAppGuardMath.GOOGLE_APP_PACKAGE, cls)
            assertEquals("Expected fast ALLOW for $cls", FastPathAction.ALLOW, fast.action)
        }

        val blockedClasses = listOf(
            "com.google.android.googlequicksearchbox.SearchActivity",
            "com.google.android.apps.search.googleapp.launcher.minusone.DiscoverActivity",
            "com.google.android.apps.search.feed.FeedActivity",
            "com.google.android.apps.search.myactivity.MyActivityViewer",
            "com.google.android.apps.search.history.HistoryActivity",
            "com.google.android.apps.search.inappbrowser.CustomTabBrowserActivity"
        )
        for (cls in blockedClasses) {
            val fast = GoogleAppGuardMath.evaluateFastPath(GoogleAppGuardMath.GOOGLE_APP_PACKAGE, cls)
            assertEquals("Expected fast BLOCK for $cls", FastPathAction.BLOCK, fast.action)
        }

        val ambiguous = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.GOOGLE_APP_PACKAGE,
            "com.google.android.googlequicksearchbox.LensActivity"
        )
        assertEquals(FastPathAction.INSPECT_TREE, ambiguous.action)
    }

    @Test
    fun gmsBlocksActivityDeletionAndAllowsBenignSignInAndAutofill() {
        val myActivity = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GMS_PACKAGE,
            activityClassName = "com.google.android.gms.accountsettings.mg.ui.main.MainActivity",
            nodeTexts = listOf("Manage your Google Account", "My Activity", "Web & App Activity")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, myActivity.action)

        val privacyDelete = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GMS_PACKAGE,
            activityClassName = "com.google.android.gms.accountsettings.mg.ui.main.MainActivity",
            nodeTexts = listOf("Manage your Google Account", "Data & privacy", "Delete activity")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, privacyDelete.action)

        val settingsGoogleActivity = GoogleAppGuardMath.evaluate(
            packageName = "com.android.settings",
            activityClassName = "com.android.settings.SubSettings",
            nodeTexts = listOf("Google", "Activity controls", "AI Mode history")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, settingsGoogleActivity.action)

        val signInFast = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.GMS_PACKAGE,
            "com.google.android.gms.auth.uiflows.minutemaid.MinuteMaidActivity"
        )
        assertEquals(FastPathAction.ALLOW, signInFast.action)

        val autofill = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GMS_PACKAGE,
            activityClassName = "com.google.android.gms.autofill.ui.AutofillActivity",
            nodeTexts = listOf("Autofill with Google", "Use saved password")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, autofill.action)

        val passkey = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GMS_PACKAGE,
            activityClassName = "com.google.android.gms.fido.fido2.ui.Fido2Activity",
            nodeTexts = listOf("Use your passkey", "Verify it's you")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, passkey.action)

        val playProtect = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.GMS_PACKAGE,
            activityClassName = "com.google.android.gms.security.verifyapps.PlayProtectActivity",
            nodeTexts = listOf("Play Protect", "No harmful apps found")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, playProtect.action)
    }

    @Test
    fun chromeBlocksHistoryAndDeleteBrowsingDataAndAllowsNormalBrowsing() {
        val historyFast = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.CHROME_PACKAGE,
            "org.chromium.chrome.browser.history.HistoryActivity"
        )
        assertEquals(FastPathAction.BLOCK, historyFast.action)

        val quickDeleteFast = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.CHROME_PACKAGE,
            "org.chromium.chrome.browser.quick_delete.QuickDeleteDialogDelegate"
        )
        assertEquals(FastPathAction.BLOCK, quickDeleteFast.action)

        val clearBrowsingFast = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.CHROME_PACKAGE,
            "org.chromium.chrome.browser.browsing_data.ClearBrowsingDataActivity"
        )
        assertEquals(FastPathAction.BLOCK, clearBrowsingFast.action)

        val deleteDialog = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.CHROME_PACKAGE,
            activityClassName = "org.chromium.chrome.browser.settings.SettingsActivity",
            nodeTexts = listOf("Privacy and security", "Delete browsing data", "Delete last 15 minutes")
        )
        assertEquals(GoogleAppGuardAction.BLOCK, deleteDialog.action)

        val tabbedFast = GoogleAppGuardMath.evaluateFastPath(
            GoogleAppGuardMath.CHROME_PACKAGE,
            "org.chromium.chrome.browser.ChromeTabbedActivity"
        )
        assertEquals(FastPathAction.ALLOW, tabbedFast.action)

        val geminiInChrome = GoogleAppGuardMath.evaluate(
            packageName = GoogleAppGuardMath.CHROME_PACKAGE,
            activityClassName = "org.chromium.chrome.browser.ChromeTabbedActivity",
            nodeTexts = listOf("gemini.google.com", "Ask Gemini", "Delete data")
        )
        assertEquals(GoogleAppGuardAction.ALLOW, geminiInChrome.action)
    }

    @Test
    fun colorCorrectionSettingsScreenMatchesSamsungAndAospLabels() {
        assertTrue(
            GoogleAppGuardMath.isColorCorrectionSettingsScreen(
                activityClassName = "com.android.settings.SubSettings",
                nodeTexts = listOf("Vision enhancements", "Colour correction", "Greyscale")
            )
        )
        assertTrue(
            GoogleAppGuardMath.isColorCorrectionSettingsScreen(
                activityClassName = "com.android.settings.accessibility.DaltonizerPreferenceFragment",
                nodeTexts = emptyList()
            )
        )
        assertFalse(
            GoogleAppGuardMath.isColorCorrectionSettingsScreen(
                activityClassName = "com.android.settings.SubSettings",
                nodeTexts = listOf("Display", "Brightness", "Dark mode")
            )
        )
    }

    @Test
    fun coreTimerLockGatingForZenGrayscaleAndHistoryToggle() {
        val activeTimer = ResetTimerState(
            preset = ResetTimerPreset.FOCUS_50M,
            durationMs = ResetTimerPreset.FOCUS_50M.durationMs,
            startedElapsedMs = 10_000L,
            startedWallMs = 1_000_000L,
            startedBootCount = 3,
            active = true
        )
        assertTrue(
            ResetTimerMath.isCoreTimerArmed(
                state = activeTimer,
                nowElapsedMs = 20_000L,
                nowWallMs = 1_010_000L,
                currentBootCount = 3
            )
        )
        assertFalse(
            ResetTimerMath.isCoreTimerArmed(
                state = activeTimer,
                nowElapsedMs = 10_000L + activeTimer.durationMs,
                nowWallMs = 1_000_000L + activeTimer.durationMs,
                currentBootCount = 3
            )
        )

        // Reject turning OFF while Core Timer is armed
        assertEquals(
            CoreTimerToggleDecision.REJECT_CORE_TIMER_LOCKED,
            ResetTimerMath.evaluateCoreTimerLockedToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                coreTimerArmed = true,
                forceEmergencyClear = false
            )
        )
        // Allow turning ON (upward-only tighten) while Core Timer is armed
        assertEquals(
            CoreTimerToggleDecision.ALLOW,
            ResetTimerMath.evaluateCoreTimerLockedToggle(
                currentlyEnabled = false,
                requestedEnabled = true,
                coreTimerArmed = true,
                forceEmergencyClear = false
            )
        )
        // Allow turning OFF when Core Timer is disarmed
        assertEquals(
            CoreTimerToggleDecision.ALLOW,
            ResetTimerMath.evaluateCoreTimerLockedToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                coreTimerArmed = false,
                forceEmergencyClear = false
            )
        )
        // Allow turning OFF during Emergency Recovery teardown even while Core Timer is armed
        assertEquals(
            CoreTimerToggleDecision.ALLOW,
            ResetTimerMath.evaluateCoreTimerLockedToggle(
                currentlyEnabled = true,
                requestedEnabled = false,
                coreTimerArmed = true,
                forceEmergencyClear = true
            )
        )
    }

    @Test
    fun chromeOverflowMenuPopupsAreAllowedWhileDeleteAndHistoryRemainBlocked() {
        val overflowPopupClasses = listOf(
            "android.widget.PopupWindow",
            "android.widget.ListPopupWindow",
            "androidx.appcompat.widget.MenuPopupWindow",
            "android.widget.DropDownListView",
            "android.widget.PopupWindow\$PopupDecorView"
        )
        val overflowMenuTexts = listOf(
            "New tab",
            "Bookmarks",
            "Downloads",
            "History",
            "Delete browsing data",
            "Find in page",
            "Desktop site",
            "Share"
        )

        for (cls in overflowPopupClasses) {
            val fast = GoogleAppGuardMath.evaluateFastPath(GoogleAppGuardMath.CHROME_PACKAGE, cls)
            assertEquals("Expected fast-path ALLOW for $cls", FastPathAction.ALLOW, fast.action)

            val decision = GoogleAppGuardMath.evaluate(
                packageName = GoogleAppGuardMath.CHROME_PACKAGE,
                activityClassName = cls,
                nodeTexts = overflowMenuTexts
            )
            assertEquals("Expected ALLOW for $cls", GoogleAppGuardAction.ALLOW, decision.action)
        }

        // HistoryActivity, QuickDelete, ClearBrowsingData, and SettingsActivity with delete text still BLOCK
        assertEquals(
            FastPathAction.BLOCK,
            GoogleAppGuardMath.evaluateFastPath(
                GoogleAppGuardMath.CHROME_PACKAGE,
                "org.chromium.chrome.browser.history.HistoryActivity"
            ).action
        )
        assertEquals(
            GoogleAppGuardAction.BLOCK,
            GoogleAppGuardMath.evaluate(
                packageName = GoogleAppGuardMath.CHROME_PACKAGE,
                activityClassName = "org.chromium.chrome.browser.quick_delete.QuickDeleteDialogDelegate",
                nodeTexts = listOf("Delete browsing data", "Delete last 15 minutes")
            ).action
        )
        assertEquals(
            GoogleAppGuardAction.BLOCK,
            GoogleAppGuardMath.evaluate(
                packageName = GoogleAppGuardMath.CHROME_PACKAGE,
                activityClassName = "org.chromium.chrome.browser.settings.SettingsActivity",
                nodeTexts = listOf("Privacy and security", "Delete browsing data")
            ).action
        )
    }
}
