package com.focuslock.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens

/**
 * Pure helper mapping each [HudMood] to its contextual anthem status inlay.
 */
fun anthemLineFor(mood: HudMood): String = when (mood) {
    HudMood.READY -> "HEAVY IS THE CROWN // HOLD THE LINE"
    HudMood.FOCUS -> "HEAVY IS THE CROWN // LOCKED IN"
    HudMood.RESET -> "FAINT // DON'T TURN YOUR BACK"
    HudMood.LOCKED -> "NUMB // ZERO BYPASS"
}

/**
 * Pure helper clamping active shield segments into `[0, max(total, 0)]`.
 */
fun clampShieldSegments(active: Int, total: Int): Int {
    val safeTotal = total.coerceAtLeast(0)
    return active.coerceIn(0, safeTotal)
}

/**
 * Sharp 1dp hairline bordered container with optional 2dp left accent bar colored
 * by [LocalTacticalPalette] / [HudMood]. Strictly zero drop-shadow and zero blur.
 */
@Composable
fun TacticalCard(
    modifier: Modifier = Modifier,
    mood: HudMood? = null,
    accentOverride: Color? = null,
    containerColor: Color = TacticalTokens.BgSurface,
    borderColor: Color = TacticalTokens.BorderHairline,
    contentPadding: PaddingValues = PaddingValues(TacticalTokens.CardPadding),
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalTacticalPalette.current
    val shape = RoundedCornerShape(TacticalTokens.CardRadius)
    val barColor = accentOverride ?: mood?.let { palette.accentFor(it) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(containerColor)
            .border(TacticalTokens.BorderWidth, borderColor, shape)
    ) {
        if (barColor != null) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(barColor)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * 360dp-safe segmented pixel integrity meter with crisp rectangular cells
 * separated by 2dp gaps. Reads its active fill from [LocalTacticalPalette].
 */
@Composable
fun ShieldIntegrityBar(
    activeSegments: Int,
    totalSegments: Int = 10,
    mood: HudMood,
    modifier: Modifier = Modifier,
    activeColor: Color = LocalTacticalPalette.current.accent
) {
    if (totalSegments <= 0) return
    val clampedActive = clampShieldSegments(activeSegments, totalSegments)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until totalSegments) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .background(
                        if (i < clampedActive) activeColor else TacticalTokens.BorderHairline
                    )
            )
        }
    }
}

/**
 * Compact, single-row 360dp-safe status strip displaying a pixel mood sprite
 * and contextual monospace anthem inlay. Zero flashing animation.
 */
@Composable
fun AnthemInlayStrip(
    mood: HudMood,
    modifier: Modifier = Modifier
) {
    val palette = LocalTacticalPalette.current
    val accent = palette.accentFor(mood)
    val shape = RoundedCornerShape(TacticalTokens.CardRadius)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (mood) {
            HudMood.READY -> PixelCrownSprite(tint = accent, modifier = Modifier.size(12.dp))
            HudMood.FOCUS -> PixelShieldSprite(tint = accent, modifier = Modifier.size(12.dp))
            HudMood.RESET -> PixelBoltSprite(tint = accent, modifier = Modifier.size(12.dp))
            HudMood.LOCKED -> PixelLockSprite(tint = accent, modifier = Modifier.size(12.dp))
        }
        Text(
            text = anthemLineFor(mood),
            color = TacticalTokens.TextMuted,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 10.sp,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

