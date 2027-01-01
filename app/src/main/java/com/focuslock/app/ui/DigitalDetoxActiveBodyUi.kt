package com.focuslock.app.ui

import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.UsageBehaviorMonitor
import com.focuslock.app.domain.DetoxHomePinStatus
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.ui.theme.TacticalTokens

internal val DetoxCardShape = RoundedCornerShape(TacticalTokens.CardRadius)

internal data class DetoxDurationPreset(val label: String, val durationMs: Long)

internal val DETOX_CARD_EXTENDS = listOf(
    DetoxDurationPreset("+15m", 15L * 60L * 1_000L),
    DetoxDurationPreset("+30m", 30L * 60L * 1_000L),
    DetoxDurationPreset("+1h", 60L * 60L * 1_000L),
    DetoxDurationPreset("+2h", 120L * 60L * 1_000L)
)

/**
 * Active-session body, shared chrome helpers, and Zero-Mercy start confirmation dialog
 * for [DigitalDetoxCard].
 */
@Composable
internal fun ActiveDetoxBody(
    appContext: Context,
    remainingMs: Long,
    mutedEnabled: Boolean,
    mutedCount: Int,
    homePinStatus: DetoxHomePinStatus,
    notifAccessGranted: Boolean,
    activeWhitelist: Set<String>,
    atMaxCap: Boolean,
    isApplying: Boolean,
    accent: Color,
    onOpenScreen: () -> Unit,
    onGrantNotificationAccess: () -> Unit,
    onExtend: (Long) -> Unit,
    onRemoveMidSession: (String) -> Unit
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(DetoxCardShape)
                .background(accent.copy(alpha = 0.10f))
                .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.45f), DetoxCardShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = DigitalDetoxMath.formatHhMmSs(remainingMs),
                    color = TacticalTokens.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (mutedEnabled) "Zero-Mercy · Muted: $mutedCount" else "Zero-Mercy · Auto-unblocks at 00:00",
                    color = TacticalTokens.TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = homePinStatus.label,
                    color = if (homePinStatus.isActive) TacticalTokens.AccentReady else TacticalTokens.AccentLocked,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(DetoxCardShape)
                    .background(accent.copy(alpha = 0.18f))
                    .border(TacticalTokens.BorderWidth, accent, DetoxCardShape)
                    .clickable(onClick = onOpenScreen)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("OPEN DETOX SCREEN", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
        }

        if (mutedEnabled && !notifAccessGranted) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 38.dp)
                    .clip(DetoxCardShape)
                    .background(TacticalTokens.AccentReset.copy(alpha = 0.14f))
                    .border(TacticalTokens.BorderWidth, TacticalTokens.AccentReset, DetoxCardShape)
                    .clickable(onClick = onGrantNotificationAccess)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("GRANT NOTIFICATION ACCESS", color = TacticalTokens.AccentReset, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DETOX_CARD_EXTENDS.forEach { chip ->
                val enabled = !isApplying && !atMaxCap
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(DetoxCardShape)
                        .background(if (enabled) TacticalTokens.BgElevated else TacticalTokens.BgCanvas)
                        .border(TacticalTokens.BorderWidth, if (enabled) TacticalTokens.AccentReady.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, DetoxCardShape)
                        .clickable(enabled = enabled) { onExtend(chip.durationMs) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (atMaxCap) "MAX" else chip.label,
                        color = if (enabled) TacticalTokens.AccentReady else TacticalTokens.TextMuted,
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center
                    )
                }
            }
        }

        if (activeWhitelist.isNotEmpty()) {
            Text(
                text = "ACTIVE WHITELIST (REMOVE-ONLY MID-SESSION)",
                color = TacticalTokens.TextMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            activeWhitelist.sorted().forEach { pkg ->
                val label = remember(pkg) { UsageBehaviorMonitor.resolveAppLabel(appContext, pkg) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DetoxCardShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, DetoxCardShape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(
                        text = "LOCK NOW",
                        color = TacticalTokens.AccentLocked,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable(enabled = !isApplying) { onRemoveMidSession(pkg) }.padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun DetoxExpanderBar(title: String, actionLabel: String, accent: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TacticalTokens.MinTouchTarget)
            .clip(DetoxCardShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, DetoxCardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(actionLabel, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun DetoxCardBadge(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(DetoxCardShape)
            .background(accent.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.6f), DetoxCardShape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}

/** Concise 1-step Zero-Mercy confirmation dialog shown before starting Digital Detox. */
@Composable
internal fun DigitalDetoxConfirmDialog(
    durationLabel: String,
    whitelistCount: Int,
    muteEnabled: Boolean,
    allowedNotifCount: Int,
    onDismiss: () -> Unit,
    onConfirmStart: () -> Unit
) {
    val notifLine = if (muteEnabled) {
        "Notifications muted except Calls, Alarms, FocusLock + $allowedNotifCount selected app(s)."
    } else {
        "Custom Notification Mute is OFF."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TacticalTokens.BgSurface,
        title = {
            Text(
                text = "START ZERO-MERCY DETOX ($durationLabel)?",
                color = TacticalTokens.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        },
        text = {
            Text(
                text = "All non-whitelisted user apps will be suspended until 00:00 ($whitelistCount whitelisted + Phone/Alarms).\n\n" +
                    "$notifLine\n\n" +
                    "ZERO-MERCY: There is no on-device early cancel. You may extend time or remove apps from the whitelist mid-session, but never add new apps until 00:00.",
                color = TacticalTokens.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirmStart) {
                Text("START DETOX", color = TacticalTokens.AccentLocked, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = TacticalTokens.TextSecondary, fontFamily = FontFamily.Monospace)
            }
        }
    )
}
