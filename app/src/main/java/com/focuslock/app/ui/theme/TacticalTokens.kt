package com.focuslock.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Semantic state driving accent color, sprite selection, and anthem inlays
 * across the Tactical Pixel HUD.
 */
enum class HudMood {
    READY,
    FOCUS,
    RESET,
    LOCKED
}

/**
 * 3-tier OLED-first semantic design tokens for the FocusLock Tactical Pixel HUD.
 * High contrast (APCA-safe), crisp geometry, zero blur.
 */
@Immutable
object TacticalTokens {
    // Tier 1: Surfaces & Borders
    val BgCanvas = Color(0xFF050608)
    val BgSurface = Color(0xFF0C0F14)
    val BgElevated = Color(0xFF131822)
    val BorderHairline = Color(0xFF1F2633)
    val BorderStrong = Color(0xFF2E3A4E)

    // Tier 2: Typography
    val TextPrimary = Color(0xFFF4F7FA)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    // Tier 3: Semantic Status Accents (single-focus discipline)
    val AccentShield = Color(0xFF00F0FF)
    val AccentReady = Color(0xFF00E676)
    val AccentReset = Color(0xFFFFB020)
    val AccentLocked = Color(0xFFFF2A5F)

    // Geometry & Ergonomics
    val CardRadius = 4.dp
    val BorderWidth = 1.dp
    val MinTouchTarget = 48.dp
    val CardPadding = 12.dp
    val CompactGap = 8.dp

    /**
     * Pure state-to-accent mapper so every card and sprite derives its accent
     * from [HudMood] instead of hardcoded colors.
     */
    fun accentFor(mood: HudMood): Color = when (mood) {
        HudMood.READY -> AccentReady
        HudMood.FOCUS -> AccentShield
        HudMood.RESET -> AccentReset
        HudMood.LOCKED -> AccentLocked
    }
}
