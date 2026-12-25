package com.focuslock.app.ui.theme

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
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
 * Persisted 3-theme palette selector for the Tactical Pixel HUD.
 * Stored in Direct-Boot storage so theme choice survives restarts cleanly.
 */
enum class TacticalThemeId(
    val displayName: String,
    val accent: Color,
    val secondary: Color,
    val tagline: String,
    val subtitle: String
) {
    FAINT(
        displayName = "FAINT",
        accent = Color(0xFF00F0FF),
        secondary = Color(0xFF00E5A0),
        tagline = "LP // FAINT",
        subtitle = "DON'T TURN AWAY // STAY IN THE ROOM"
    ),
    CROWN(
        displayName = "CROWN",
        accent = Color(0xFFFF2A5F),
        secondary = Color(0xFFFF6B8A),
        tagline = "LP // HEAVY IS THE CROWN",
        subtitle = "HOLD THE LINE // EARN THE WEIGHT"
    ),
    NUMB(
        displayName = "NUMB",
        accent = Color(0xFFFFB020),
        secondary = Color(0xFFFFD166),
        tagline = "LP // NUMB",
        subtitle = "BREAK THE STATIC // OWN YOUR GROUND"
    );

    companion object {
        private const val DE_PREFS_NAME = "focuslock_watchdog_de"
        private const val DE_KEY_THEME_ID = "tactical_theme_id"

        val DEFAULT: TacticalThemeId = FAINT

        fun fromStorageKey(raw: String?): TacticalThemeId =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT

        fun loadDirectBoot(context: Context): TacticalThemeId = runCatching {
            val prefs = context.applicationContext
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            fromStorageKey(prefs.getString(DE_KEY_THEME_ID, DEFAULT.name))
        }.getOrDefault(DEFAULT)

        fun saveDirectBoot(context: Context, themeId: TacticalThemeId): Boolean = runCatching {
            val prefs = context.applicationContext
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(DE_KEY_THEME_ID, themeId.name).commit()
        }.getOrDefault(false)
    }
}

/**
 * Active live theme palette exposed through [LocalTacticalPalette].
 */
@Immutable
data class TacticalPalette(
    val themeId: TacticalThemeId = TacticalThemeId.DEFAULT,
    val accent: Color = themeId.accent,
    val secondary: Color = themeId.secondary,
    val tagline: String = themeId.tagline,
    val subtitle: String = themeId.subtitle
) {
    fun accentFor(mood: HudMood): Color = when (mood) {
        HudMood.FOCUS -> accent
        HudMood.READY -> TacticalTokens.AccentReady
        HudMood.RESET -> TacticalTokens.AccentReset
        HudMood.LOCKED -> TacticalTokens.AccentLocked
    }
}

val LocalTacticalPalette = compositionLocalOf { TacticalPalette() }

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

