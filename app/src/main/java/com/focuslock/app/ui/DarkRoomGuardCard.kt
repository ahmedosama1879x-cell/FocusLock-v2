package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.focuslock.app.CooldownManager
import com.focuslock.app.DarkRoomGuardManager
import com.focuslock.app.DarkRoomGuardStatus
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.DarkRoomLuxPhase
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Calibrated Galaxy A14 (`STK33512`) Dark-Room Guard Tactical HUD card
 * (`enter 2.0 lx / exit 6.0 lx`, screen-ON-only sensor, `LockFeatureCard` switch + timer UX).
 */
@Composable
internal fun DarkRoomGuardCard(appContext: Context, resumeTick: Int) {
    val scope = rememberCoroutineScope()
    val statusState = remember { mutableStateOf(DarkRoomGuardStatus()) }
    val localTick = remember { mutableStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshStatus() {
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching {
                DarkRoomGuardManager.syncLifecycle(appContext)
                DarkRoomGuardManager.getStatus(appContext)
            }.getOrNull()
            if (loaded != null) withContext(Dispatchers.Main) { statusState.value = loaded }
        }
    }

    LaunchedEffect(appContext, resumeTick) {
        statusState.value = withContext(Dispatchers.IO) {
            DarkRoomGuardManager.syncLifecycle(appContext)
            DarkRoomGuardManager.getStatus(appContext)
        }
    }

    LaunchedEffect(statusState.value.isArmed) {
        if (!statusState.value.isArmed) return@LaunchedEffect
        while (true) {
            delay(2_000L)
            statusState.value = withContext(Dispatchers.IO) { DarkRoomGuardManager.getStatus(appContext) }
        }
    }

    val status = statusState.value
    val isLockedOn = status.isArmed && status.isEffectivelyLocked
    val isLockedVisual = isLockedOn || status.isCardLockArmed
    val lockReason = ShieldCardLockMath.lockReasonLabel(status.isCardLockArmed, status.isCoreTimerArmed)
    val mood = when {
        isLockedVisual || status.phase == DarkRoomLuxPhase.DARK_TRIGGERED -> HudMood.LOCKED
        status.isArmed -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        status.phase == DarkRoomLuxPhase.DARK_TRIGGERED -> "DARK TRIGGERED"
        isLockedOn -> "LOCKED ON"
        status.isArmed -> "ARMED"
        else -> "OFF"
    }
    val luxSummary = status.lastSeenLux?.let { String.format(Locale.US, "%.1f lx", it) } ?: "awaiting"

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedVisual) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader(
                title = "DARK-ROOM GUARD",
                badge = badge,
                accent = accent,
                lockedIcon = isLockedVisual || status.isArmed,
                badgeColor = if (isLockedVisual) TacticalTokens.AccentLocked else accent
            )
            BehaviorToggleRow(
                title = "AUTO GREYSCALE IN DARK ROOM",
                subtitle = when {
                    !status.hasLightSensor -> "Light sensor unavailable on this device."
                    isLockedOn -> "Toggle OFF to start unlock cooldown ($lockReason) · enter 2.0 lx / exit 6.0 lx · now $luxSummary."
                    status.isArmed -> "Active (screen ON only) · enter 2.0 lx / exit 6.0 lx · now $luxSummary (${status.phase.name})."
                    else -> "Calibrated STK33512: enter 2.0 lx / exit 6.0 lx (screen ON only, zero sleep drain)."
                },
                checked = status.isArmed,
                lockedOn = isLockedOn,
                enabled = !busyState.value && status.hasLightSensor,
                onToggle = { nextArmed ->
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val msgPair = if (nextArmed) {
                                val res = DarkRoomGuardManager.setArmed(appContext, true)
                                if (res.success) {
                                    val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_DARK_ROOM_GUARD)
                                    "Dark-Room Guard locked (${CooldownManager.formatDurationShort(dur)})." to false
                                } else {
                                    res.message to true
                                }
                            } else {
                                requestShieldCardUnlockOnIo(
                                    appContext = appContext,
                                    lockKey = CooldownManager.LOCK_KEY_DARK_ROOM_GUARD,
                                    isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
                                    label = "Dark-Room Guard"
                                ) {
                                    val res = DarkRoomGuardManager.setArmed(appContext, false)
                                    res.message to !res.success
                                }
                            }
                            msgPair to DarkRoomGuardManager.getStatus(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            localTick.value += 1
                            outcome.onSuccess { (msgPair, refreshed) ->
                                statusState.value = refreshed
                                feedbackState.value = msgPair
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Dark-Room Guard update failed.") to true
                            }
                        }
                    }
                }
            )
            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_DARK_ROOM_GUARD,
                labelPrefix = "DARK-ROOM GUARD",
                isFeatureArmed = status.isArmed,
                enabled = !busyState.value,
                refreshSignal = resumeTick + localTick.value,
                onConfirmUnlock = {
                    val res = DarkRoomGuardManager.setArmed(appContext, false)
                    res.message to !res.success
                },
                onStateChanged = { refreshStatus() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}
