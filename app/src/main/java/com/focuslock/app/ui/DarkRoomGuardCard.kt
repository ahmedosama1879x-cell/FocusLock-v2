package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.focuslock.app.CooldownManager
import com.focuslock.app.DarkRoomGuardManager
import com.focuslock.app.DarkRoomGuardStatus
import com.focuslock.app.DarkRoomGuardToggleResult
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.DarkRoomGuardPhase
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
 * M18C 3-Layer Dark-Room Guard Tactical HUD card:
 * - Layer 1: Distraction-apps-only foreground gate
 * - Layer 2: 20s dwell + 10s heads-up warning (`Accidental / Cancel`)
 * - Layer 3: Toggleable `22:00–06:00` night window (default ON)
 * - Hard enforcement: 1h upward-only Greyscale Lock + optional `"Suspend distraction apps (15m)"`
 * - Conditional bounded calibration suggestion / rollback / Galaxy A14 defaults reset
 */
@Composable
internal fun DarkRoomGuardCard(appContext: Context, resumeTick: Int) {
    val scope = rememberCoroutineScope()
    val statusState = remember { mutableStateOf(DarkRoomGuardStatus()) }
    val localTick = remember { mutableIntStateOf(0) }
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

    fun runAction(block: () -> DarkRoomGuardToggleResult) {
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching { block() }
            withContext(Dispatchers.Main) {
                busyState.value = false
                localTick.intValue += 1
                outcome.onSuccess { res ->
                    statusState.value = res.status
                    feedbackState.value = res.message to !res.success
                }.onFailure { err ->
                    feedbackState.value = (err.localizedMessage ?: "Dark-Room Guard update failed.") to true
                }
            }
        }
    }

    LaunchedEffect(appContext, resumeTick) {
        statusState.value = withContext(Dispatchers.IO) {
            DarkRoomGuardManager.syncLifecycle(appContext)
            DarkRoomGuardManager.getStatus(appContext)
        }
    }

    LaunchedEffect(statusState.value.isArmed, statusState.value.activeSuspendedCount) {
        if (!statusState.value.isArmed && statusState.value.activeSuspendedCount == 0) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            statusState.value = withContext(Dispatchers.IO) { DarkRoomGuardManager.getStatus(appContext) }
        }
    }

    val status = statusState.value
    val isLockedOn = status.isArmed && status.isEffectivelyLocked
    val isLockedVisual = isLockedOn || status.isCardLockArmed || status.phase == DarkRoomGuardPhase.ENFORCED
    val lockReason = ShieldCardLockMath.lockReasonLabel(status.isCardLockArmed, status.isCoreTimerArmed)
    val mood = when {
        isLockedVisual || status.phase == DarkRoomGuardPhase.WARNING -> HudMood.LOCKED
        status.isArmed -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        status.phase == DarkRoomGuardPhase.WARNING -> "WARN ${(status.warningRemainingMs + 999L) / 1_000L}s"
        status.phase == DarkRoomGuardPhase.ENFORCED -> "ENFORCED"
        status.phase == DarkRoomGuardPhase.DWELLING -> "DWELL ${(status.dwellRemainingMs + 999L) / 1_000L}s"
        isLockedOn -> "LOCKED ON"
        status.isArmed -> "ARMED"
        else -> "OFF"
    }
    val luxSummary = status.lastSeenLux?.let { String.format(Locale.US, "%.1f lx", it) } ?: "awaiting"
    val paramSummary = formatCalibrationParams(status.enterLux, status.exitLux, status.dwellSeconds)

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
                badgeColor = if (isLockedVisual || status.phase == DarkRoomGuardPhase.WARNING) TacticalTokens.AccentLocked else accent
            )

            BehaviorToggleRow(
                title = "AUTO GREYSCALE IN DARK ROOM",
                subtitle = when {
                    !status.hasLightSensor -> "Light sensor unavailable on this device."
                    !status.hasUsageAccess && status.isArmed -> "Grant Usage Access below for Layer 1 distraction-app gate · $paramSummary."
                    isLockedOn -> "Toggle OFF to start unlock cooldown ($lockReason) · $paramSummary · now $luxSummary (${status.phase.name})."
                    status.isArmed -> "3-layer active · $paramSummary + 10s warn -> 1h Greyscale Lock · now $luxSummary (${status.phase.name})."
                    else -> "STK33512 $paramSummary + 10s warning -> 1h Greyscale Lock (screen ON only)."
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
                            localTick.intValue += 1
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

            if (status.phase == DarkRoomGuardPhase.WARNING) {
                DarkRoomWarningInlineBanner(
                    warningRemainingMs = status.warningRemainingMs,
                    enabled = !busyState.value,
                    onCancelWarning = {
                        runAction {
                            val cancelled = DarkRoomGuardManager.handleWarningCancelled(appContext)
                            DarkRoomGuardToggleResult(
                                cancelled,
                                DarkRoomGuardManager.getStatus(appContext),
                                if (cancelled) "Dark-Room warning cancelled (false alarm recorded)." else "Warning already cleared."
                            )
                        }
                    }
                )
            }

            if (status.activeSuspendedCount > 0 && status.activeSuspensionRemainingMs > 0L) {
                Text(
                    text = "15M PAUSE ACTIVE: ${status.activeSuspendedCount} distraction app(s) suspended (${formatHmsCountdown(status.activeSuspensionRemainingMs)} left)",
                    color = TacticalTokens.AccentLocked,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            BehaviorToggleRow(
                title = "NIGHT WINDOW (22:00–06:00)",
                subtitle = if (status.nightWindowEnabled) {
                    "Layer 3 ON · Dark-Room enforcement restricted to 22:00–06:00 local time."
                } else {
                    "Layer 3 OFF · Dark-Room Guard active 24h whenever distraction apps are open."
                },
                checked = status.nightWindowEnabled,
                lockedOn = false,
                enabled = !busyState.value,
                onToggle = { next -> runAction { DarkRoomGuardManager.setNightWindowEnabled(appContext, next) } }
            )

            BehaviorToggleRow(
                title = "Suspend distraction apps (15m)",
                subtitle = if (status.suspendDistractionAppsEnabled) {
                    "ON · Uncancelled warning also suspends selected distraction apps for 15m (auto-unsuspends)."
                } else {
                    "OFF · Enforcement enables 1h upward-only Greyscale Lock only."
                },
                checked = status.suspendDistractionAppsEnabled,
                lockedOn = false,
                enabled = !busyState.value,
                onToggle = { next -> runAction { DarkRoomGuardManager.setSuspendDistractionAppsEnabled(appContext, next) } }
            )

            DarkRoomDistractionAppsPanel(
                appContext = appContext,
                monitoredPackages = status.monitoredPackages,
                enabled = !busyState.value,
                onUpdatePackages = { next -> runAction { DarkRoomGuardManager.setMonitoredPackages(appContext, next) } }
            )

            DarkRoomCalibrationPanel(
                calibrationState = status.calibrationState,
                enabled = !busyState.value,
                onApply = { runAction { DarkRoomGuardManager.applyPendingCalibration(appContext) } },
                onRollback = { runAction { DarkRoomGuardManager.rollbackCalibration(appContext) } },
                onResetDefaults = { runAction { DarkRoomGuardManager.resetCalibrationToDefaults(appContext) } }
            )

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_DARK_ROOM_GUARD,
                labelPrefix = "DARK-ROOM GUARD",
                isFeatureArmed = status.isArmed,
                enabled = !busyState.value,
                refreshSignal = resumeTick + localTick.intValue,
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
