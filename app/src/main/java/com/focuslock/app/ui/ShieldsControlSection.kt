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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import com.focuslock.app.ContentShieldManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.WatchdogPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import com.focuslock.app.ui.components.PixelBoltSprite
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale

private val ShieldShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Tactical Pixel HUD Shields stack: Private DNS DoT,
 * Chrome History Accountability Lock, Chrome URL Blocklist, and Greyscale Lock.
 */
@Composable
fun ShieldsControlSection(
    context: Context,
    isDeviceOwner: Boolean,
    onPrivateDnsHostApplied: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val appContext = remember(context) { context.applicationContext }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PrivateDnsDotCard(appContext = appContext, isDeviceOwner = isDeviceOwner, onPrivateDnsHostApplied = onPrivateDnsHostApplied)
        HistoryAccountabilityCard(appContext = appContext, isDeviceOwner = isDeviceOwner)
        CustomUrlBlocklistCard(appContext = appContext, isDeviceOwner = isDeviceOwner)
        ZenGrayscaleCard(appContext = appContext)
    }
}

@Composable
fun ContentShieldCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val tick = remember { mutableIntStateOf(0) }
    val note = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val key = CooldownManager.LOCK_KEY_CONTENT_SHIELD // M20 Timer Lock (upward-only)
    val armed = remember(tick.intValue) { WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, key) }
    fun io(block: () -> String) = scope.launch(Dispatchers.IO) {
        val m = block()
        withContext(Dispatchers.Main) {
            note.value = m to false
            tick.intValue++
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ShieldCardHeader(
            "BROWSER, SEARCH & DNS SHIELD (LEGACY — SPLITTING IN NEXT UPDATE)",
            if (armed) "LOCKED" else "OFF",
            TacticalTokens.AccentLocked,
            lockedIcon = armed
        )
        ShieldActionButton("ARM SHIELD", TacticalTokens.AccentLocked, isDeviceOwner && !armed, Modifier.fillMaxWidth()) {
            io { armShieldCardLockOnIo(appContext, key); ContentShieldManager.applyContentShield(appContext) }
        }
        ShieldActionButton("CAPTIVE PORTAL LEASE 5m", TacticalTokens.AccentLocked, isDeviceOwner && armed, Modifier.fillMaxWidth()) {
            io { ContentShieldManager.startM20Pass(appContext, true); "Captive portal lease (5m) started; auto-reverts to strict." }
        }
        ShieldCardTimerBar(appContext, key, "CONTENT SHIELD", armed, isDeviceOwner, tick.intValue,
            onConfirmUnlock = { ContentShieldManager.applyContentShield(appContext) to false }, onStateChanged = { tick.intValue++ })
        ShieldFeedbackLine(note.value)
    }
}

@Composable
internal fun ShieldCardHeader(
    title: String,
    badge: String,
    accent: Color,
    lockedIcon: Boolean = false,
    boltIcon: Boolean = false,
    badgeColor: Color = accent
) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(TacticalTokens.CompactGap), Alignment.CenterVertically) {
            when {
                boltIcon -> PixelBoltSprite(accent, Modifier.size(16.dp))
                lockedIcon -> PixelLockSprite(accent, Modifier.size(16.dp))
                else -> PixelShieldSprite(accent, Modifier.size(16.dp))
            }
            Text(
                title,
                color = TacticalTokens.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            Modifier
                .padding(start = 6.dp)
                .clip(ShieldShape)
                .background(badgeColor.copy(alpha = 0.14f))
                .border(TacticalTokens.BorderWidth, badgeColor.copy(alpha = 0.6f), ShieldShape)
                .padding(horizontal = 6.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(badge, color = badgeColor, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
internal fun ShieldChip(
    label: String,
    selected: Boolean,
    accent: Color,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier
            .heightIn(min = TacticalTokens.MinTouchTarget)
            .clip(ShieldShape)
            .background(if (selected) accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (selected) accent else TacticalTokens.BorderHairline, ShieldShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) accent else TacticalTokens.TextSecondary,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun ShieldActionButton(
    label: String,
    accent: Color,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier
            .heightIn(min = TacticalTokens.MinTouchTarget)
            .clip(ShieldShape)
            .background(if (enabled) accent.copy(alpha = 0.18f) else TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (enabled) accent else TacticalTokens.BorderHairline, ShieldShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (enabled) accent else TacticalTokens.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun ShieldFeedbackLine(feedback: Pair<String, Boolean>?) {
    feedback?.let { (msg, isErr) ->
        if (msg.isBlank()) return@let
        Text(
            msg,
            color = if (isErr) TacticalTokens.AccentLocked else TacticalTokens.AccentReady,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun formatBoundedRemaining(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    val days = totalSec / 86_400L
    val hours = (totalSec % 86_400L) / 3_600L
    val mins = (totalSec % 3_600L) / 60L
    val secs = totalSec % 60L
    return when {
        days > 0L -> String.format(Locale.US, "%dd %02dh %02dm", days, hours, mins)
        hours > 0L -> String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)
        else -> String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
