package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.collectAsState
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
import com.focuslock.app.CooldownManager
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.ZenRuleManager
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val GreyscaleRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

private data class GreyscaleLockUiSnapshot(
    val grayscaleOn: Boolean = false,
    val coreTimerArmed: Boolean = false,
    val cardLockArmed: Boolean = false
)

private fun readGreyscaleLockSnapshot(appContext: Context): GreyscaleLockUiSnapshot = GreyscaleLockUiSnapshot(
    grayscaleOn = ZenRuleManager.isGrayscaleObservedOn(appContext) ||
        WatchdogPreferences.isGrayscaleEnabledDirectBoot(appContext),
    coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
    cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_ZEN_GRAYSCALE)
)

/**
 * Clean Greyscale Lock Tactical HUD card matching `LockFeatureCard` UX:
 * flipping Switch ON enables Samsung Colour Correction Greyscale (`mode 0`) and arms the selected
 * duration immediately; flipping Switch OFF while locked triggers the inline unlock cooldown flow.
 */
@Composable
internal fun ZenGrayscaleCard(appContext: Context) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lockStateVersion = CooldownManager.lockStateVersion.collectAsState()
    val snapState = remember { mutableStateOf(GreyscaleLockUiSnapshot()) }
    val refreshTick = remember { mutableStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshSnapshot() {
        scope.launch(Dispatchers.IO) {
            val refreshed = runCatching { readGreyscaleLockSnapshot(appContext) }.getOrNull()
            if (refreshed != null) withContext(Dispatchers.Main) { snapState.value = refreshed }
        }
    }

    LaunchedEffect(appContext, lockStateVersion.value) {
        snapState.value = withContext(Dispatchers.IO) { readGreyscaleLockSnapshot(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick.value += 1
                refreshSnapshot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(snapState.value.coreTimerArmed) {
        if (!snapState.value.coreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            if (!withContext(Dispatchers.IO) { WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext) }) {
                snapState.value = withContext(Dispatchers.IO) { readGreyscaleLockSnapshot(appContext) }
                break
            }
        }
    }

    val snap = snapState.value
    val effectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(snap.cardLockArmed, snap.coreTimerArmed)
    val lockReason = ShieldCardLockMath.lockReasonLabel(snap.cardLockArmed, snap.coreTimerArmed)
    val grayscaleLockedOn = snap.grayscaleOn && effectivelyLocked
    val isLockedVisual = grayscaleLockedOn || snap.cardLockArmed
    val mood = when {
        isLockedVisual -> HudMood.LOCKED
        snap.grayscaleOn -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val headerBadge = when {
        grayscaleLockedOn -> "LOCKED ON"
        snap.grayscaleOn -> "ARMED"
        else -> "OFF"
    }
    val headerBadgeColor = if (isLockedVisual) TacticalTokens.AccentLocked else accent

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedVisual) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("GREYSCALE LOCK", headerBadge, accent, lockedIcon = isLockedVisual || snap.grayscaleOn, badgeColor = headerBadgeColor)

            GreyscaleToggleRow(
                title = "GREYSCALE (Colour Correction)",
                subtitle = when {
                    grayscaleLockedOn -> "Toggle OFF to start unlock cooldown ($lockReason)."
                    snap.grayscaleOn -> "Active via Settings.Secure daltonizer (mode 0)."
                    else -> "Direct Samsung Colour correction Greyscale (mode 0)."
                },
                checked = snap.grayscaleOn,
                lockedOn = grayscaleLockedOn,
                enabled = !busyState.value,
                onToggle = { nextEnabled ->
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val msgPair = if (nextEnabled) {
                                val res = ZenRuleManager.setGrayscaleEnabled(appContext, true)
                                if (res.success) {
                                    val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_ZEN_GRAYSCALE)
                                    "Greyscale locked (${CooldownManager.formatDurationShort(dur)})." to false
                                } else {
                                    res.message to true
                                }
                            } else {
                                requestShieldCardUnlockOnIo(
                                    appContext = appContext,
                                    lockKey = CooldownManager.LOCK_KEY_ZEN_GRAYSCALE,
                                    isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
                                    label = "Greyscale Lock"
                                ) {
                                    val res = ZenRuleManager.setGrayscaleEnabled(appContext, false)
                                    res.message to !res.success
                                }
                            }
                            msgPair to readGreyscaleLockSnapshot(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            refreshTick.value += 1
                            outcome.onSuccess { (msgPair, refreshed) ->
                                snapState.value = refreshed
                                feedbackState.value = msgPair
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Greyscale update failed.") to true
                            }
                        }
                    }
                }
            )

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_ZEN_GRAYSCALE,
                labelPrefix = "GREYSCALE LOCK",
                isFeatureArmed = snap.grayscaleOn,
                enabled = !busyState.value,
                refreshSignal = refreshTick.value,
                onConfirmUnlock = {
                    val res = ZenRuleManager.setGrayscaleEnabled(appContext, false)
                    res.message to !res.success
                },
                onStateChanged = { refreshSnapshot() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun GreyscaleToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    lockedOn: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(GreyscaleRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (lockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, GreyscaleRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = title,
                    color = if (lockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (lockedOn) {
                    Box(
                        Modifier
                            .clip(GreyscaleRowShape)
                            .background(TacticalTokens.AccentLocked.copy(alpha = 0.16f))
                            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), GreyscaleRowShape)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text("LOCKED ON", color = TacticalTokens.AccentLocked, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                    }
                }
            }
            Text(subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}
