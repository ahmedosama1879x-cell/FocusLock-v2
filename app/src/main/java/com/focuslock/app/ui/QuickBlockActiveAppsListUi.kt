package com.focuslock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.domain.QuickBlockEngine
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale

private val ActiveAppRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

internal data class QuickBlockActiveAppRow(
    val packageName: String,
    val label: String,
    val endsAtElapsedMs: Long
)

/**
 * Modular per-app active Quick Block list showing each blocked app's own independent live countdown
 * and a dedicated per-app `+Extend` button (`+15m` / `+30m` / `+1h` / `+2h`, upward-only cap 24h).
 */
@Composable
internal fun QuickBlockActiveAppsList(
    activeEntries: List<QuickBlockActiveAppRow>,
    nowElapsedMs: Long,
    selectedPresetLabel: String,
    isApplying: Boolean,
    onExtendPackage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (activeEntries.isEmpty()) return
    val nextRemainingMs = activeEntries
        .minOfOrNull { (it.endsAtElapsedMs - nowElapsedMs).coerceAtLeast(0L) }
        ?: 0L

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ActiveAppRowShape)
            .background(TacticalTokens.AccentLocked.copy(alpha = 0.10f))
            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.45f), ActiveAppRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${activeEntries.size} ${if (activeEntries.size == 1) "APP" else "APPS"} LOCKED",
                color = TacticalTokens.AccentLocked,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
            Text(
                text = "NEXT: ${formatQuickBlockCountdown(nextRemainingMs)}",
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            activeEntries.forEach { entry ->
                val remainingMs = (entry.endsAtElapsedMs - nowElapsedMs).coerceIn(0L, QuickBlockEngine.MAX_DURATION_MS)
                val atMaxCap = remainingMs >= QuickBlockEngine.MAX_DURATION_MS - 1_000L
                val extendEnabled = !isApplying && !atMaxCap
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ActiveAppRowShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, ActiveAppRowShape)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = entry.label,
                        color = TacticalTokens.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = formatQuickBlockCountdown(remainingMs),
                        color = TacticalTokens.AccentLocked,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                    Box(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(ActiveAppRowShape)
                            .background(
                                if (extendEnabled) TacticalTokens.AccentReady.copy(alpha = 0.14f)
                                else TacticalTokens.BgSurface
                            )
                            .border(
                                TacticalTokens.BorderWidth,
                                if (extendEnabled) TacticalTokens.AccentReady.copy(alpha = 0.6f)
                                else TacticalTokens.BorderHairline,
                                ActiveAppRowShape
                            )
                            .clickable(enabled = extendEnabled) { onExtendPackage(entry.packageName) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (atMaxCap) "MAX" else "+$selectedPresetLabel",
                            color = if (extendEnabled) TacticalTokens.AccentReady else TacticalTokens.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        Text(
            text = "Independent per-app timers · Auto-unblocks each app on 00:00 (max 24h).",
            color = TacticalTokens.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun QuickBlockBadge(text: String, accent: Color) {
    Box(
        Modifier
            .clip(ActiveAppRowShape)
            .background(accent.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.6f), ActiveAppRowShape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        Alignment.Center
    ) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun QuickBlockTargetAppsPicker(
    blockableApps: List<InstalledAppItem>,
    selectedPackages: Set<String>,
    activePackages: Set<String>,
    accent: Color,
    isApplying: Boolean,
    onTogglePackage: (String) -> Unit
) {
    if (blockableApps.isEmpty()) {
        Text("No eligible user apps loaded yet.", color = TacticalTokens.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 180.dp)
            .verticalScroll(rememberScrollState())
            .clip(ActiveAppRowShape)
            .background(TacticalTokens.BgCanvas)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, ActiveAppRowShape)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        blockableApps.forEach { app ->
            val isSelected = app.packageName in selectedPackages
            val alreadyLocked = app.packageName in activePackages
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = TacticalTokens.MinTouchTarget)
                    .clip(ActiveAppRowShape)
                    .background(if (isSelected) accent.copy(alpha = 0.14f) else TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, if (isSelected) accent else TacticalTokens.BorderHairline, ActiveAppRowShape)
                    .clickable(enabled = !isApplying) { onTogglePackage(app.packageName) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(app.label, color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(app.packageName, color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    text = when { alreadyLocked -> "LOCKED"; isSelected -> "[X]"; else -> "[ ]" },
                    color = if (isSelected || alreadyLocked) accent else TacticalTokens.TextMuted,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

internal fun formatQuickBlockCountdown(remainingMs: Long): String {
    val s = (remainingMs.coerceIn(0L, QuickBlockEngine.MAX_DURATION_MS) + 999L) / 1_000L
    val h = s / 3_600L
    val m = (s % 3_600L) / 60L
    val sec = s % 60L
    return if (h > 0L) String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}
