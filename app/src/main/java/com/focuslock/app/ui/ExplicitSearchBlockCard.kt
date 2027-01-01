package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.BrowserSearchPosture
import com.focuslock.app.ContentShieldManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SearchRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

/** Piece 3 — Explicit Search Block (`LOCK_KEY_EXPLICIT_SEARCH`): Arabic/English rasm search evasion + GSA guard (Gemini/NotebookLM safe). */
@Composable
internal fun ExplicitSearchBlockCard(
    appContext: Context,
    isDeviceOwner: Boolean,
    posture: BrowserSearchPosture,
    refreshTick: Int,
    onMutated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val busy = remember { mutableStateOf(false) }
    val feedback = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val armed = isDeviceOwner && posture.searchLocked
    val lockReason = ShieldCardLockMath.lockReasonLabel(posture.searchLocked, posture.isCoreTimerArmed)
    val mood = when { !isDeviceOwner -> HudMood.RESET; armed -> HudMood.LOCKED; else -> HudMood.READY }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when { !isDeviceOwner -> "NOT DEVICE OWNER"; armed -> "LOCKED ON"; else -> "OFF" }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (armed) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("EXPLICIT SEARCH BLOCK", badge, accent, lockedIcon = armed, badgeColor = if (armed) TacticalTokens.AccentLocked else accent)
            ExplicitSearchToggleRow(isDeviceOwner, armed, lockReason, isDeviceOwner && !busy.value) { next ->
                busy.value = true; feedback.value = null
                scope.launch(Dispatchers.IO) {
                    val res = runCatching { toggleExplicitSearchOnIo(appContext, next) }
                        .getOrElse { (it.localizedMessage ?: "Explicit Search Block update failed.") to true }
                    withContext(Dispatchers.Main) { busy.value = false; feedback.value = res; onMutated() }
                }
            }
            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_EXPLICIT_SEARCH,
                labelPrefix = "EXPLICIT SEARCH",
                isFeatureArmed = armed,
                enabled = isDeviceOwner && !busy.value,
                refreshSignal = refreshTick,
                onConfirmUnlock = {
                    ContentShieldManager.refreshArmedCache(appContext)
                    "Explicit Search Block unlocked." to false
                },
                onStateChanged = onMutated
            )
            ShieldFeedbackLine(feedback.value)
        }
    }
}

private fun toggleExplicitSearchOnIo(appContext: Context, nextEnabled: Boolean): Pair<String, Boolean> {
    if (nextEnabled) {
        val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_EXPLICIT_SEARCH)
        ContentShieldManager.refreshArmedCache(appContext)
        CooldownManager.notifyLockStateChanged()
        return "Explicit Search Block locked (${CooldownManager.formatDurationShort(dur)})." to false
    }
    return requestShieldCardUnlockOnIo(
        appContext = appContext,
        lockKey = CooldownManager.LOCK_KEY_EXPLICIT_SEARCH,
        isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
        label = "Explicit Search Block"
    ) {
        ContentShieldManager.refreshArmedCache(appContext)
        "Explicit Search Block unlocked." to false
    }
}

@Composable
private fun ExplicitSearchToggleRow(
    isDeviceOwner: Boolean,
    armed: Boolean,
    lockReason: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SearchRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SearchRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = when {
                    !isDeviceOwner -> "Device Owner inactive"
                    armed -> "LOCKED ON · $lockReason"
                    else -> "English / Arabic / Arabizi Search Guard"
                },
                color = if (armed) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (armed) {
                    "Toggle OFF to start unlock cooldown ($lockReason). Gemini, NotebookLM & Settings stay safe."
                } else {
                    "Blocks explicit English, Arabic & Arabizi search queries in Chrome & Google Search (Gemini, NotebookLM & Settings whitelisted)."
                },
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 3
            )
        }
        Switch(checked = armed, enabled = enabled, onCheckedChange = onToggle)
    }
}
