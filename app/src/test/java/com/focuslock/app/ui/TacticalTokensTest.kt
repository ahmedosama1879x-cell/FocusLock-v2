package com.focuslock.app.ui

import com.focuslock.app.ui.components.anthemLineFor
import com.focuslock.app.ui.components.clampShieldSegments
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.TacticalTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TacticalTokensTest {

    @Test
    fun allMoodsMapToDistinctNonEmptyAnthemStrings() {
        val moods = HudMood.entries
        assertEquals(4, moods.size)

        val lines = moods.map { anthemLineFor(it) }
        assertTrue("All anthem lines must be non-blank", lines.all { it.isNotBlank() })
        assertEquals(
            "Every HudMood must map to a distinct anthem line",
            moods.size,
            lines.toSet().size
        )

        assertEquals("HEAVY IS THE CROWN // HOLD THE LINE", anthemLineFor(HudMood.READY))
        assertEquals("HEAVY IS THE CROWN // LOCKED IN", anthemLineFor(HudMood.FOCUS))
        assertEquals("FAINT // DON'T TURN YOUR BACK", anthemLineFor(HudMood.RESET))
        assertEquals("NUMB // ZERO BYPASS", anthemLineFor(HudMood.LOCKED))
    }

    @Test
    fun allMoodsMapToDistinctAccentColors() {
        val moods = HudMood.entries
        val accents = moods.map { TacticalTokens.accentFor(it) }
        assertEquals(
            "Every HudMood must map to a distinct accent color",
            moods.size,
            accents.toSet().size
        )

        assertEquals(TacticalTokens.AccentReady, TacticalTokens.accentFor(HudMood.READY))
        assertEquals(TacticalTokens.AccentShield, TacticalTokens.accentFor(HudMood.FOCUS))
        assertEquals(TacticalTokens.AccentReset, TacticalTokens.accentFor(HudMood.RESET))
        assertEquals(TacticalTokens.AccentLocked, TacticalTokens.accentFor(HudMood.LOCKED))
    }

    @Test
    fun clampShieldSegmentsClampsBoundsSafely() {
        assertEquals(0, clampShieldSegments(active = -5, total = 10))
        assertEquals(0, clampShieldSegments(active = 0, total = 10))
        assertEquals(4, clampShieldSegments(active = 4, total = 10))
        assertEquals(10, clampShieldSegments(active = 10, total = 10))
        assertEquals(10, clampShieldSegments(active = 18, total = 10))
        assertEquals(0, clampShieldSegments(active = 3, total = 0))
        assertEquals(0, clampShieldSegments(active = 3, total = -4))
    }
}
