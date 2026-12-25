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
}
