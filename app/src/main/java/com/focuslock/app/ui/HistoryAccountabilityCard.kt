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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.BrowserDnsPolicyManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.HistoryAccountabilityLockState
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HistoryCardShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Per-card CooldownManager + Core Timer OR-gated History Accountability card:
 * - Free to toggle ON or OFF when both card lock timer and Core Timer are disarmed.
 * - Upward-only tighten while EITHER card CooldownManager timer OR Core Timer is armed.
 */
@Composable
internal fun HistoryAccountabilityCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lockState = remember { mutableStateOf(HistoryAccountabilityLockState()) }
    val refreshTick = remember { mutableStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshState() {
        scope.launch(Dispatchers.IO) {
            val refreshed = BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
            withContext(Dispatchers.Main) { lockState.value = refreshed }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner) {
        lockState.value = withContext(Dispatchers.IO) {
            BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
        }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick.value += 1
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(lockState.value.isCoreTimerArmed) {
        if (!lockState.value.isCoreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            val stillArmed = withContext(Dispatchers.IO) {
                WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            }
            if (!stillArmed) {
                lockState.value = withContext(Dispatchers.IO) {
                    BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
                }
                break
            }
        }
    }

    val current = lockState.value
    val isPolicyArmed = isDeviceOwner && current.isPolicyArmed
    val isEffectivelyLocked = current.isEffectivelyLocked
    val isLockedOn = isPolicyArmed && isEffectivelyLocked
    val lockReason = ShieldCardLockMath.lockReasonLabel(current.isCardLockArmed, current.isCoreTimerArmed)
    val switchEnabled = isDeviceOwner && !busyState.value && !isLockedOn

    val mood = when {
        !isDeviceOwner -> HudMood.RESET
        isLockedOn || current.isCardLockArmed -> HudMood.LOCKED
        isPolicyArmed -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !isDeviceOwner -> "NOT DEVICE OWNER"
        isLockedOn -> "LOCKED ON"
        isPolicyArmed -> "ARMED"
        current.isCardLockArmed -> "CARD LOCKED"
        else -> "OFF"
    }
    val badgeColor = if (isLockedOn || current.isCardLockArmed) TacticalTokens.AccentLocked else accent

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedOn || current.isCardLockArmed) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader(
                title = "HISTORY ACCOUNTABILITY",
                badge = badge,
                accent = accent,
                lockedIcon = isLockedOn || isPolicyArmed || current.isCardLockArmed,
                badgeColor = badgeColor
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HistoryCardShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, HistoryCardShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = when {
                            !isDeviceOwner -> "Device Owner inactive"
                            isLockedOn -> "LOCKED ON · $lockReason"
                            isPolicyArmed -> "Chrome, Google App & GMS guarded"
                            isEffectivelyLocked -> "$lockReason active · toggle ON to lock"
                            else -> "History + Gemini-safe guard"
                        },
                        color = if (isLockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isLockedOn) {
                            "Cannot disable while $lockReason is armed."
                        } else {
                            "Chrome Incognito/Guest/Delete OFF · Blocks myactivity, Chrome History & Google App (Gemini safe)."
                        },
                        color = TacticalTokens.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 3
                    )
                }
                Switch(
                    checked = isPolicyArmed,
                    enabled = switchEnabled,
                    onCheckedChange = { nextEnabled ->
                        busyState.value = true
                        feedbackState.value = null
                        scope.launch(Dispatchers.IO) {
                            val outcome = runCatching {
                                val res = BrowserDnsPolicyManager.setHistoryAccountabilityLock(
                                    context = appContext,
                                    enabled = nextEnabled
                                )
                                res to BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
                            }
                            withContext(Dispatchers.Main) {
                                busyState.value = false
                                outcome.onSuccess { (res, refreshed) ->
                                    lockState.value = refreshed
                                    feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Updated.") to !res.success
                                }.onFailure { err ->
                                    feedbackState.value = (err.localizedMessage ?: "History lock update failed.") to true
                                }
                            }
                        }
                    }
                )
            }
            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_HISTORY_ACCOUNTABILITY,
                accent = accent,
                enabled = isDeviceOwner && !busyState.value,
                refreshSignal = refreshTick.value,
                onStateChanged = { refreshState() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}
