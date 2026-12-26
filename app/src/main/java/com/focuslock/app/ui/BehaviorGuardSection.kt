package com.focuslock.app.ui

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.BehaviorUsageSnapshot
import com.focuslock.app.CooldownManager
import com.focuslock.app.UsageBehaviorMonitor
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.BingeVelocityConfig
import com.focuslock.app.domain.BingeVelocityMath
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.UsageQuotaMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val USAGE_ACCESS_EXEMPT_WINDOW_MS = 60_000L
private val BehaviorShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Tactical Pixel HUD Behavior Guard section combining:
 * - Calibrated Galaxy A14 Dark-Room Guard (`DarkRoomGuardCard`)
 * - Live `PACKAGE_USAGE_STATS` Binge Velocity + `04:30` Circadian Quotas (`LockFeatureCard` UX)
 *   with an explicit user-triggered `GRANT USAGE ACCESS` button (never auto-launched)
 * - 7-day Akrasia Horizon rule-loosening queue (`AkrasiaHorizonCard`)
 */
@Composable
fun BehaviorGuardSection(context: Context, modifier: Modifier = Modifier) {
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val nowWallMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val nowElapsedMsState = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val resumeTickState = remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTickState.intValue += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            nowWallMsState.longValue = System.currentTimeMillis()
            nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DarkRoomGuardCard(appContext = appContext, resumeTick = resumeTickState.intValue)
        CircadianBingeCard(
            appContext = appContext,
            nowWallMs = nowWallMsState.longValue,
            resumeTick = resumeTickState.intValue
        )
        AkrasiaHorizonCard(
            appContext = appContext,
            nowWallMs = nowWallMsState.longValue,
            nowElapsedMs = nowElapsedMsState.longValue
        )
    }
}

@Composable
private fun CircadianBingeCard(appContext: Context, nowWallMs: Long, resumeTick: Int) {
    val scope = rememberCoroutineScope()
    val bingeConfig = remember { BingeVelocityConfig() }
    val zoneOffsetMinutes = remember(nowWallMs / 60_000L) { ZonedDateTime.now().offset.totalSeconds / 60 }
    val fallbackWindow = remember(nowWallMs, zoneOffsetMinutes) {
        UsageQuotaMath.circadianDayWindow(nowWallMs, zoneOffsetMinutes, UsageQuotaMath.DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY)
    }
    val snapState = remember {
        mutableStateOf(
            BehaviorUsageSnapshot(
                circadianWindow = fallbackWindow,
                bingeDecision = BingeVelocityMath.evaluate(emptyList(), nowWallMs, bingeConfig)
            )
        )
    }
    val localTick = remember { mutableIntStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshUsageSnapshot() {
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching {
                UsageBehaviorMonitor.evaluateLiveSnapshot(appContext, System.currentTimeMillis(), bingeConfig)
            }.getOrNull()
            if (loaded != null) withContext(Dispatchers.Main) { snapState.value = loaded }
        }
    }

    LaunchedEffect(appContext, resumeTick) {
        snapState.value = withContext(Dispatchers.IO) {
            UsageBehaviorMonitor.evaluateLiveSnapshot(appContext, System.currentTimeMillis(), bingeConfig)
        }
    }

    LaunchedEffect(snapState.value.hasUsageAccess, snapState.value.isBingeArmed) {
        if (!snapState.value.hasUsageAccess) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            snapState.value = withContext(Dispatchers.IO) {
                UsageBehaviorMonitor.evaluateLiveSnapshot(appContext, System.currentTimeMillis(), bingeConfig)
            }
        }
    }

    val snap = snapState.value
    val decision = snap.bingeDecision
    val window = fallbackWindow
    val resetClock = formatMinuteOfDay(window.effectiveResetMinuteOfDay)
    val windowMin = (bingeConfig.windowMs / BingeVelocityMath.MILLIS_PER_MINUTE).coerceAtLeast(1L)
    val cooldownMin = (bingeConfig.cooldownMs / BingeVelocityMath.MILLIS_PER_MINUTE).coerceAtLeast(1L)
    val bingeLockedOn = snap.isBingeArmed && snap.isBingeEffectivelyLocked
    val isLockedVisual = bingeLockedOn || snap.isBingeCardLockArmed || decision.triggered
    val lockReason = ShieldCardLockMath.lockReasonLabel(snap.isBingeCardLockArmed, snap.isCoreTimerArmed)
    val mood = when {
        isLockedVisual -> HudMood.LOCKED
        snap.isBingeArmed -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        decision.triggered -> "TRIPPED"
        bingeLockedOn -> "LOCKED ON"
        else -> "RESET $resetClock"
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedVisual) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("CIRCADIAN & BINGE VELOCITY", badge, accent, boltIcon = !isLockedVisual, lockedIcon = isLockedVisual, badgeColor = if (isLockedVisual) TacticalTokens.AccentLocked else accent)

            BehaviorToggleRow(
                title = "BINGE VELOCITY BREAKER",
                subtitle = when {
                    bingeLockedOn -> "Toggle OFF to start unlock cooldown ($lockReason) · ${bingeConfig.maxShortUnlocks} unlocks / ${bingeConfig.maxRapidSwitches} switches in ${windowMin}m."
                    !snap.hasUsageAccess -> "Grant Usage Access below to feed live unlock & app-switch telemetry."
                    snap.isBingeArmed -> "Monitoring live UsageStats · ${bingeConfig.maxShortUnlocks} unlocks / ${bingeConfig.maxRapidSwitches} switches in ${windowMin}m."
                    else -> "Off · toggle ON for automatic ${cooldownMin}m cooldown + Greyscale cue."
                },
                checked = snap.isBingeArmed,
                lockedOn = bingeLockedOn,
                enabled = !busyState.value,
                onToggle = { nextArmed ->
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val msgPair = if (nextArmed) {
                                val res = UsageBehaviorMonitor.setBingeVelocityArmed(appContext, true)
                                if (res.success) {
                                    val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_BINGE_VELOCITY)
                                    "Binge Velocity locked (${CooldownManager.formatDurationShort(dur)})." to false
                                } else {
                                    res.message to true
                                }
                            } else {
                                requestShieldCardUnlockOnIo(
                                    appContext = appContext,
                                    lockKey = CooldownManager.LOCK_KEY_BINGE_VELOCITY,
                                    isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
                                    label = "Binge Velocity"
                                ) {
                                    val res = UsageBehaviorMonitor.setBingeVelocityArmed(appContext, false)
                                    res.message to !res.success
                                }
                            }
                            msgPair to UsageBehaviorMonitor.evaluateLiveSnapshot(appContext, System.currentTimeMillis(), bingeConfig)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            localTick.intValue += 1
                            outcome.onSuccess { (msgPair, refreshed) ->
                                snapState.value = refreshed
                                feedbackState.value = msgPair
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Binge Velocity update failed.") to true
                            }
                        }
                    }
                }
            )

            if (!snap.hasUsageAccess) {
                ShieldActionButton(
                    label = "GRANT USAGE ACCESS",
                    accent = LocalTacticalPalette.current.accent,
                    enabled = !busyState.value,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    scope.launch(Dispatchers.IO) {
                        WatchdogPreferences.setUsageAccessExemptUntilElapsedMsDirectBoot(
                            appContext,
                            SystemClock.elapsedRealtime() + USAGE_ACCESS_EXEMPT_WINDOW_MS
                        )
                        val launched = runCatching {
                            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            appContext.startActivity(intent)
                        }
                        withContext(Dispatchers.Main) {
                            feedbackState.value = if (launched.isSuccess) {
                                "Opened Usage Access Settings (60s Settings Guard exemption active)." to false
                            } else {
                                "Unable to open Usage Access Settings." to true
                            }
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().clip(BehaviorShape).background(TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("LOGICAL DAY ${window.logicalDayKey}", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                    Text(formatHmsCountdown(window.remainingUntilResetMs), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
                val activeLabel = if (snap.hasUsageAccess) {
                    "Active since $resetClock: ${formatDurationMinutes(snap.totalActiveTodayMs)} (${snap.topCircadianApps.size} top app(s))"
                } else {
                    "Quotas roll at $resetClock local · Grant Usage Access for live totals."
                }
                Text(activeLabel, color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelemetryPill("UNLOCKS ${decision.unlockCount}/${bingeConfig.maxShortUnlocks}", Modifier.weight(1f))
                TelemetryPill("SWITCH ${decision.switchCount}/${bingeConfig.maxRapidSwitches}", Modifier.weight(1f))
                TelemetryPill("RED ${decision.redAttemptCount}/${bingeConfig.maxRedAttempts}", Modifier.weight(1f))
            }

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_BINGE_VELOCITY,
                labelPrefix = "BINGE VELOCITY",
                isFeatureArmed = snap.isBingeArmed,
                enabled = !busyState.value,
                refreshSignal = resumeTick + localTick.intValue,
                onConfirmUnlock = {
                    val res = UsageBehaviorMonitor.setBingeVelocityArmed(appContext, false)
                    res.message to !res.success
                },
                onStateChanged = { refreshUsageSnapshot() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
internal fun BehaviorToggleRow(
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
            .clip(BehaviorShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (lockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, BehaviorShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = if (lockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}

@Composable
private fun TelemetryPill(label: String, modifier: Modifier) {
    Box(modifier.clip(BehaviorShape).background(TacticalTokens.BgCanvas).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 6.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = TacticalTokens.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
    }
}

private fun formatMinuteOfDay(minuteOfDay: Int): String =
    String.format(Locale.US, "%02d:%02d", (minuteOfDay / 60).coerceIn(0, 23), (minuteOfDay % 60).coerceIn(0, 59))

private fun formatHmsCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3_600L, (totalSec % 3_600L) / 60L, totalSec % 60L)
}

private fun formatDurationMinutes(durationMs: Long): String {
    val mins = (durationMs.coerceAtLeast(0L) / 60_000L)
    val h = mins / 60L; val m = mins % 60L
    return if (h > 0L) "${h}h ${m}m" else "${m}m"
}
