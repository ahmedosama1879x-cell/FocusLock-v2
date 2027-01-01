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
import com.focuslock.app.BrowserSearchPuzzleManager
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

private val PolicyRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

/** Piece 1 — Chrome Policies Lock (`LOCK_KEY_CHROME_POLICIES`): 15 verified Android Chrome 159 policies + core bypass URLs. */
@Composable
internal fun ChromePoliciesLockCard(
    appContext: Context,
    isDeviceOwner: Boolean,
    posture: BrowserSearchPosture,
    refreshTick: Int,
    onMutated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val busy = remember { mutableStateOf(false) }
    val feedback = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val armed = isDeviceOwner && posture.policiesLocked
    val lockReason = ShieldCardLockMath.lockReasonLabel(posture.policiesLocked, posture.isCoreTimerArmed)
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
            ShieldCardHeader("CHROME POLICIES LOCK", badge, accent, lockedIcon = armed, badgeColor = if (armed) TacticalTokens.AccentLocked else accent)
            ChromePoliciesToggleRow(isDeviceOwner, armed, lockReason, isDeviceOwner && !busy.value) { next ->
                busy.value = true; feedback.value = null
                scope.launch(Dispatchers.IO) {
                    val res = runCatching { toggleChromePoliciesOnIo(appContext, next) }
                        .getOrElse { (it.localizedMessage ?: "Chrome Policies update failed.") to true }
                    withContext(Dispatchers.Main) { busy.value = false; feedback.value = res; onMutated() }
                }
            }
            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_CHROME_POLICIES,
                labelPrefix = "CHROME POLICIES",
                isFeatureArmed = armed,
                enabled = isDeviceOwner && !busy.value,
                refreshSignal = refreshTick,
                onConfirmUnlock = { BrowserSearchPuzzleManager.applyChromeRestrictions(appContext) },
                onStateChanged = onMutated
            )
            ShieldFeedbackLine(feedback.value)
        }
    }
}

private fun toggleChromePoliciesOnIo(appContext: Context, nextEnabled: Boolean): Pair<String, Boolean> {
    if (nextEnabled) {
        val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_CHROME_POLICIES)
        val (msg, isErr) = BrowserSearchPuzzleManager.applyChromeRestrictions(appContext)
        return if (isErr) msg to true else "Chrome Policies locked (${CooldownManager.formatDurationShort(dur)})." to false
    }
    return requestShieldCardUnlockOnIo(
        appContext = appContext,
        lockKey = CooldownManager.LOCK_KEY_CHROME_POLICIES,
        isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
        label = "Chrome Policies"
    ) { BrowserSearchPuzzleManager.applyChromeRestrictions(appContext) }
}

@Composable
private fun ChromePoliciesToggleRow(
    isDeviceOwner: Boolean,
    armed: Boolean,
    lockReason: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PolicyRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PolicyRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = when {
                    !isDeviceOwner -> "Device Owner inactive"
                    armed -> "LOCKED ON · $lockReason"
                    else -> "15 Verified Chrome 159 Policies"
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
                    "Toggle OFF to start unlock cooldown ($lockReason). Restart Chrome to enforce Incognito."
                } else {
                    "Incognito/DevTools/DoH/Proxy/Downloads/Suggest OFF · SafeSearch & Strict YouTube ON · Blocks myactivity, chrome://history & play.google.com."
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
