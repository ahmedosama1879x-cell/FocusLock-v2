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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.CooldownManager
import com.focuslock.app.PlayStoreLockManager
import com.focuslock.app.PlayStoreLockUiState
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PlayCardShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Unified Play Store & Install Lock card (M20.3a):
 * - OS-level lock toggle (suspends Play Store + blocks installs & APK sideloading)
 * - Upward-only Timer Lock (30s-7d, truly additive extend; cannot turn off while active)
 * - Weekly Auto-Update Window toggle (04:30-04:45 AM, hidden random day — never reveals weekday)
 */
@Composable
fun PlayStoreLockCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState = remember { mutableStateOf(PlayStoreLockUiState()) }
    val refreshTick = remember { mutableIntStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshState() {
        scope.launch(Dispatchers.IO) {
            val loaded = PlayStoreLockManager.getUiState(appContext)
            withContext(Dispatchers.Main) { uiState.value = loaded }
        }
    }

    fun runMutation(block: () -> Pair<String, Boolean>) {
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val msg = runCatching { block() }.getOrElse { err ->
                (err.localizedMessage ?: "Play Store lock update failed.") to true
            }
            val loaded = PlayStoreLockManager.getUiState(appContext)
            withContext(Dispatchers.Main) {
                busyState.value = false
                uiState.value = loaded
                feedbackState.value = msg
                refreshTick.intValue += 1
            }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner, refreshTick.intValue) {
        uiState.value = withContext(Dispatchers.IO) { PlayStoreLockManager.getUiState(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick.intValue += 1
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    PlayStoreLockCardContent(
        appContext = appContext,
        isDeviceOwner = isDeviceOwner,
        current = uiState.value,
        busy = busyState.value,
        refreshTick = refreshTick.intValue,
        feedback = feedbackState.value,
        onFeedback = { feedbackState.value = it },
        onMutate = ::runMutation,
        onRefresh = {
            refreshTick.intValue += 1
            refreshState()
        }
    )
}

@Composable
private fun PlayStoreLockCardContent(
    appContext: Context,
    isDeviceOwner: Boolean,
    current: PlayStoreLockUiState,
    busy: Boolean,
    refreshTick: Int,
    feedback: Pair<String, Boolean>?,
    onFeedback: (Pair<String, Boolean>) -> Unit,
    onMutate: (() -> Pair<String, Boolean>) -> Unit,
    onRefresh: () -> Unit
) {
    val isLocked = isDeviceOwner && current.isLocked
    val mood = when {
        !isDeviceOwner -> HudMood.RESET
        current.isInAutoUpdateWindow -> HudMood.FOCUS
        isLocked -> HudMood.LOCKED
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !isDeviceOwner -> "NOT DEVICE OWNER"
        current.isInAutoUpdateWindow -> "AUTO-UPDATE WINDOW"
        isLocked -> "PLAY STORE HIDDEN"
        else -> "OFF"
    }

    TacticalCard(mood = mood, contentPadding = PaddingValues(12.dp), modifier = Modifier.fillMaxWidth()) {
        ShieldCardHeader("GOOGLE PLAY LOCK", badge, accent, lockedIcon = isLocked)
        PlayLockToggleRow(
            title = "OS-Level Google Play Lock",
            subtitle = "Hides Google Play Store at OS level without touching Global Install Lock.",
            checked = isLocked,
            enabled = isDeviceOwner && !busy,
            onCheckedChange = { wantLock ->
                onMutate {
                    if (wantLock) {
                        armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_PLAY_STORE)
                        val res = PlayStoreLockManager.reconcileDetailed(appContext)
                        (res.errorDetail ?: res.message) to !res.applied
                    } else {
                        requestShieldCardUnlockOnIo(
                            appContext = appContext,
                            lockKey = CooldownManager.LOCK_KEY_PLAY_STORE,
                            isCoreTimerArmed = current.isCoreTimerArmed,
                            label = "Google Play Lock",
                            onImmediateDisarm = {
                                val res = PlayStoreLockManager.reconcileDetailed(appContext)
                                (res.errorDetail ?: res.message) to !res.applied
                            }
                        )
                    }
                }
            }
        )
        PlayLockToggleRow(
            title = "Weekly Auto-Update Window",
            subtitle = "02:30–04:30 AM on a hidden random night. Unhides Play Store and temporarily lifts install lock for 2h.",
            checked = current.autoUpdateWindowEnabled,
            enabled = isDeviceOwner && !busy,
            onCheckedChange = { enabled ->
                onMutate { PlayStoreLockManager.setAutoUpdateWindowEnabled(appContext, enabled) to false }
            }
        )
        ShieldCardTimerBar(
            appContext = appContext,
            lockKey = CooldownManager.LOCK_KEY_PLAY_STORE,
            labelPrefix = "GOOGLE PLAY LOCK",
            isFeatureArmed = isLocked,
            enabled = isDeviceOwner && !busy,
            refreshSignal = refreshTick,
            onConfirmUnlock = {
                val res = PlayStoreLockManager.reconcileDetailed(appContext)
                onFeedback((res.errorDetail ?: res.message) to !res.applied)
                "" to false
            },
            onStateChanged = onRefresh
        )
        ShieldFeedbackLine(feedback)
    }
}

@Composable
private fun PlayLockToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PlayCardShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PlayCardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = TacticalTokens.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = subtitle,
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
