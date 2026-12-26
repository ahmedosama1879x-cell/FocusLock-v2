package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.AppSuspensionManager
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.domain.DarkRoomCalibrationMath
import com.focuslock.app.domain.DarkRoomCalibrationState
import com.focuslock.app.domain.DarkRoomGuardMath
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ExtraShape = RoundedCornerShape(TacticalTokens.CardRadius)

@Composable
internal fun DarkRoomWarningInlineBanner(
    warningRemainingMs: Long,
    exitLux: Float,
    lightCancelRemainingMs: Long
) {
    val sec = ((warningRemainingMs.coerceAtLeast(1L) + 999L) / 1_000L).coerceAtLeast(1L)
    val exitLuxText = String.format(Locale.US, "%.1f lx", exitLux)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ExtraShape)
            .background(TacticalTokens.AccentLocked.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked, ExtraShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "Dark-Room trigger in ${sec}s — uncover sensor / turn on light (≥ $exitLuxText) to cancel",
            color = TacticalTokens.AccentLocked,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        if (lightCancelRemainingMs > 0L) {
            val holdSec = ((lightCancelRemainingMs + 999L) / 1_000L).coerceAtLeast(1L)
            Text(
                text = "Ambient light detected — hold light for ${holdSec}s to cancel.",
                color = TacticalTokens.AccentReady,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
internal fun DarkRoomDistractionAppsPanel(
    appContext: Context,
    monitoredPackages: Set<String>,
    isTimerLocked: Boolean,
    enabled: Boolean,
    onUpdatePackages: (Set<String>) -> Unit
) {
    val expandedState = remember { mutableStateOf(false) }
    val appsState = remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    val loadingState = remember { mutableStateOf(false) }

    LaunchedEffect(expandedState.value) {
        if (!expandedState.value || appsState.value.isNotEmpty()) return@LaunchedEffect
        loadingState.value = true
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                AppSuspensionManager.loadLaunchableApps(appContext)
                    .filter { app ->
                        app.packageName != appContext.packageName &&
                            app.packageName !in DarkRoomGuardMath.BENIGN_ALWAYS_EXCLUDED_PACKAGES &&
                            !app.packageName.startsWith("com.sec.android.")
                    }
                    .sortedBy { it.label.lowercase(Locale.ROOT) }
            }.getOrDefault(emptyList())
        }
        appsState.value = loaded
        loadingState.value = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ExtraShape)
            .background(TacticalTokens.BgElevated)
            .border(
                TacticalTokens.BorderWidth,
                if (isTimerLocked && monitoredPackages.isNotEmpty()) TacticalTokens.AccentLocked.copy(alpha = 0.45f) else TacticalTokens.BorderHairline,
                ExtraShape
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { expandedState.value = !expandedState.value },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "DISTRACTION APPS (${monitoredPackages.size} MONITORED)",
                    color = TacticalTokens.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        isTimerLocked -> "Timer Lock active · Add-only (selected apps locked until Timer Lock expires)."
                        monitoredPackages.isEmpty() -> "Select distraction apps to activate Layer 1 gate (never fires on benign apps)."
                        else -> "Layer 1 gate active · Home, Dialer, Camera, Clock, Settings & FocusLock excluded."
                    },
                    color = if (isTimerLocked) TacticalTokens.AccentReset else TacticalTokens.TextSecondary,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expandedState.value) "HIDE" else if (isTimerLocked) "ADD" else "EDIT",
                color = TacticalTokens.AccentShield,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        if (expandedState.value) {
            if (loadingState.value) {
                Text("Loading apps...", color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            } else if (appsState.value.isEmpty()) {
                Text("No selectable user apps found.", color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 176.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (app in appsState.value) {
                        val selected = app.packageName in monitoredPackages
                        val rowLocked = selected && isTimerLocked
                        val rowAccent = if (rowLocked) TacticalTokens.AccentLocked else TacticalTokens.AccentShield
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ExtraShape)
                                .background(if (selected) rowAccent.copy(alpha = 0.14f) else TacticalTokens.BgCanvas)
                                .border(
                                    TacticalTokens.BorderWidth,
                                    if (selected) rowAccent else TacticalTokens.BorderHairline,
                                    ExtraShape
                                )
                                .clickable(enabled = enabled && !rowLocked) {
                                    if (rowLocked) return@clickable
                                    val next = if (selected) monitoredPackages - app.packageName else monitoredPackages + app.packageName
                                    onUpdatePackages(next)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = app.label,
                                color = if (selected) TacticalTokens.TextPrimary else TacticalTokens.TextSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Text(
                                text = when {
                                    rowLocked -> "[LOCKED]"
                                    selected -> "[ON]"
                                    else -> "[  ]"
                                },
                                color = when {
                                    rowLocked -> TacticalTokens.AccentLocked
                                    selected -> TacticalTokens.AccentShield
                                    else -> TacticalTokens.TextMuted
                                },
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DarkRoomCalibrationPanel(
    calibrationState: DarkRoomCalibrationState,
    enabled: Boolean,
    onApply: () -> Unit,
    onRollback: () -> Unit,
    onResetDefaults: () -> Unit
) {
    if (!DarkRoomCalibrationMath.shouldShowCalibrationBanner(calibrationState)) return

    val pending = calibrationState.pendingSuggestion
    val active = DarkRoomCalibrationMath.clampParameters(calibrationState.active)
    val isCustom = DarkRoomCalibrationMath.isCustomCalibrationActive(calibrationState)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ExtraShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentShield.copy(alpha = 0.6f), ExtraShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (pending != null) "CALIBRATION SUGGESTION (BOUNDED)" else "CUSTOM CALIBRATION ACTIVE",
            color = TacticalTokens.AccentShield,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        if (pending != null) {
            val p = pending.proposed
            Text(
                text = "${pending.reason} · Suggest ${formatCalibrationParams(p.enterLux, p.exitLux, p.dwellSeconds)} (1h Greyscale & 15m QuickBlock unchanged).",
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            ShieldActionButton(
                label = "Apply Calibration",
                accent = TacticalTokens.AccentReady,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                onClick = onApply
            )
        } else {
            Text(
                text = "Active: ${formatCalibrationParams(active.enterLux, active.exitLux, active.dwellSeconds)} (clamped [1.0–4.0 lx / 15–45s]).",
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (calibrationState.previous != null) {
            ShieldActionButton(
                label = "Rollback",
                accent = TacticalTokens.AccentReset,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                onClick = onRollback
            )
        }

        if (isCustom) {
            OutlinedButton(
                onClick = onResetDefaults,
                enabled = enabled,
                shape = ExtraShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget)
            ) {
                Text(
                    text = "Reset to Galaxy A14 defaults: 2.0 lx / 6.0 lx / 20s",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
            }
        }
    }
}

internal fun formatCalibrationParams(enterLux: Float, exitLux: Float, dwellSeconds: Int): String =
    String.format(Locale.US, "%.1f lx / %.1f lx / %ds", enterLux, exitLux, dwellSeconds)
