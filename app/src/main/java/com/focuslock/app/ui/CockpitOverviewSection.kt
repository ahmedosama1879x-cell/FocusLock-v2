package com.focuslock.app.ui

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.QuickBlockManager
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.QuickBlockSource
import com.focuslock.app.domain.ResetTimerMath
import com.focuslock.app.domain.ResetTimerPreset
import com.focuslock.app.domain.ResetTimerState
import com.focuslock.app.domain.ScheduleMath
import com.focuslock.app.domain.ScheduleRule
import com.focuslock.app.ui.components.PixelBoltSprite
import com.focuslock.app.ui.components.PixelCrownSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalThemeId
import com.focuslock.app.ui.theme.TacticalTokens
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CockpitShape = RoundedCornerShape(TacticalTokens.CardRadius)
private val THEME_ORDER = listOf(TacticalThemeId.CROWN, TacticalThemeId.FAINT, TacticalThemeId.NUMB)
private val HALT_CHIPS = listOf("Hungry", "Angry", "Lonely", "Tired")
private const val STUDY_LOADOUT_PROFILE_ID = "study_50_10_loadout"
private const val STUDY_LOADOUT_DURATION_MS = 50L * 60L * 1_000L

/**
 * Top Cockpit HUD stack: live 3-theme switcher, 01 One-Tap Loadouts,
 * 02 Monotonic Core Timer (Canvas progress ring + HALT + 10m Reset),
 * and 03 Active Shields 2x2 status grid.
 */
@Composable
fun CockpitOverviewSection(
    context: Context,
    activeThemeId: TacticalThemeId,
    onSelectTheme: (TacticalThemeId) -> Unit,
    isDeviceOwner: Boolean,
    isSettingsGuardEnabled: Boolean,
    suspendedAppCount: Int,
    privateDnsHost: String?,
    isDnsLockArmed: Boolean,
    onQuickBlockReconciled: () -> Unit,
    onNavigateToShields: (expandOvernight: Boolean) -> Unit,
    onNavigateToVault: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = remember(context) { context.applicationContext }
    val palette = LocalTacticalPalette.current
    val scope = rememberCoroutineScope()
    val currentBootCount = remember(appContext) { WatchdogPreferences.getCurrentBootCount(appContext) }
    val timerStateHolder = remember(appContext) { mutableStateOf(WatchdogPreferences.getResetTimerStateDirectBoot(appContext)) }
    val nowElapsedHolder = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val nowWallHolder = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val haltSelectedHolder = remember { mutableStateOf(emptySet<String>()) }
    val scheduleRulesHolder = remember { mutableStateOf<List<ScheduleRule>>(emptyList()) }
    val scheduleTargetsHolder = remember { mutableStateOf<Set<String>>(emptySet()) }
    val loadoutNoticeHolder = remember { mutableStateOf<String?>(null) }

    LaunchedEffect(appContext) {
        val (rules, targets) = withContext(Dispatchers.IO) {
            WatchdogPreferences.getScheduleRulesDirectBoot(appContext) to WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
        }
        scheduleRulesHolder.value = rules
        scheduleTargetsHolder.value = targets
    }

    val timerState = timerStateHolder.value
    LaunchedEffect(timerState?.active, timerState?.startedElapsedMs, timerState?.preset) {
        val st = timerState ?: return@LaunchedEffect
        if (!st.active) return@LaunchedEffect
        while (true) {
            val nowEl = SystemClock.elapsedRealtime()
            val nowWl = System.currentTimeMillis()
            nowElapsedHolder.longValue = nowEl
            nowWallHolder.longValue = nowWl
            if (ResetTimerMath.isFinished(st, nowEl, nowWl, currentBootCount)) break
            delay(250L)
        }
    }

    val isTimerActive = timerState?.active == true
    val isFinished = isTimerActive && timerState != null && ResetTimerMath.isFinished(timerState, nowElapsedHolder.longValue, nowWallHolder.longValue, currentBootCount)
    val elapsedMs = if (isTimerActive && timerState != null) ResetTimerMath.elapsedMs(timerState, nowElapsedHolder.longValue, nowWallHolder.longValue, currentBootCount) else 0L
    val remainingMs = if (isTimerActive && timerState != null) ResetTimerMath.remainingMs(timerState, nowElapsedHolder.longValue, nowWallHolder.longValue, currentBootCount) else 0L
    val progress = if (isTimerActive && timerState != null) ResetTimerMath.progressFraction(timerState, nowElapsedHolder.longValue, nowWallHolder.longValue, currentBootCount) else 0f
    val breathingCue = if (isTimerActive && !isFinished && timerState?.preset == ResetTimerPreset.URGE_RESET_10M) ResetTimerMath.breathingCueAt(elapsedMs) else null

    val startResetPreset: (ResetTimerPreset) -> Unit = { preset ->
        val nowEl = SystemClock.elapsedRealtime()
        val nowWl = System.currentTimeMillis()
        val next = ResetTimerState(preset, preset.durationMs, nowEl, nowWl, WatchdogPreferences.getCurrentBootCount(appContext), active = true)
        WatchdogPreferences.saveResetTimerStateDirectBoot(appContext, next)
        nowElapsedHolder.longValue = nowEl
        nowWallHolder.longValue = nowWl
        timerStateHolder.value = next
    }
    val clearResetTimer: () -> Unit = {
        WatchdogPreferences.clearResetTimerStateDirectBoot(appContext)
        timerStateHolder.value = null
    }

    val primarySchedule = scheduleRulesHolder.value.firstOrNull { it.id == "overnight_primary" } ?: scheduleRulesHolder.value.firstOrNull()
    val overnightEnabled = primarySchedule?.enabled == true
    val overnightActiveNow = remember(scheduleRulesHolder.value) { ScheduleMath.isAnyRuleActiveAt(scheduleRulesHolder.value, ZonedDateTime.now()) }
    val overnightWindow = primarySchedule?.let { "${fmtMin(it.startMinuteOfDay)}–${fmtMin(it.endMinuteOfDay)}" } ?: "23:00–06:00"
    val dnsActive = isDnsLockArmed || !privateDnsHost.isNullOrBlank()
    val apiGuardActive = isDeviceOwner && isSettingsGuardEnabled
    val activeShieldCount = listOf(overnightEnabled, suspendedAppCount > 0, dnsActive, apiGuardActive).count { it }
    val ringColor = if (isFinished) TacticalTokens.AccentReady else palette.accent

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Theme Switcher Card
        TacticalCard(accentOverride = palette.accent, borderColor = palette.accent.copy(alpha = 0.45f)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                        when (activeThemeId) {
                            TacticalThemeId.CROWN -> PixelCrownSprite(palette.accent, Modifier.size(14.dp))
                            TacticalThemeId.FAINT -> PixelShieldSprite(palette.accent, Modifier.size(14.dp))
                            TacticalThemeId.NUMB -> PixelBoltSprite(palette.accent, Modifier.size(14.dp))
                        }
                        Text(palette.tagline, color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    CockpitBadge("HUD THEME", palette.accent)
                }
                Text(palette.subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    THEME_ORDER.forEach { theme ->
                        val selected = theme == activeThemeId
                        Box(
                            modifier = Modifier.weight(1f).heightIn(min = 38.dp).clip(CockpitShape)
                                .background(if (selected) theme.accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated)
                                .border(TacticalTokens.BorderWidth, if (selected) theme.accent else TacticalTokens.BorderHairline, CockpitShape)
                                .clickable { onSelectTheme(theme) }.padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(theme.displayName, color = if (selected) theme.accent else TacticalTokens.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // 01 // ONE-TAP LOADOUTS
        CockpitSectionHeader("01 // ONE-TAP LOADOUTS", if (isTimerActive && !isFinished) "ACTIVE" else "READY", palette.accent)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LoadoutSquareCard("MODE 01", "STUDY 50/10", "50m focus", palette.accent, isTimerActive && !isFinished && timerState?.preset == ResetTimerPreset.FOCUS_50M, Modifier.weight(1f)) {
                startResetPreset(ResetTimerPreset.FOCUS_50M)
                val targets = scheduleTargetsHolder.value
                if (isDeviceOwner && targets.isNotEmpty()) {
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            QuickBlockManager.startOrExtendQuickBlock(appContext, STUDY_LOADOUT_PROFILE_ID, targets, STUDY_LOADOUT_DURATION_MS, QuickBlockSource.MANUAL)
                        }
                        if (res.applied) {
                            loadoutNoticeHolder.value = "50m Focus + Quick Block active (${res.allowedPackages.size} apps)."
                            onQuickBlockReconciled()
                        } else loadoutNoticeHolder.value = "50m Focus timer armed."
                    }
                } else loadoutNoticeHolder.value = "50m Focus timer armed. Use Quick Block below to suspend apps."
            }
            LoadoutSquareCard("MODE 02", "10M RESET", "4-4-4-4 breath", palette.secondary, isTimerActive && !isFinished && timerState?.preset == ResetTimerPreset.URGE_RESET_10M, Modifier.weight(1f)) {
                startResetPreset(ResetTimerPreset.URGE_RESET_10M)
                loadoutNoticeHolder.value = "10m Reset armed — follow 4-4-4-4 box breathing."
            }
            LoadoutSquareCard("MODE 03", "NIGHT LOCK", overnightWindow, if (overnightEnabled) TacticalTokens.AccentReady else palette.accent, overnightEnabled, Modifier.weight(1f)) {
                onNavigateToShields(true)
            }
        }
        loadoutNoticeHolder.value?.let { notice ->
            Text(notice, color = palette.secondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }

        // 02 // MONOTONIC CORE TIMER
        val timerBadge = when { isFinished -> "DONE"; isTimerActive -> "ACTIVE"; else -> "IDLE" }
        CockpitSectionHeader("02 // MONOTONIC CORE TIMER", timerBadge, ringColor)
        TacticalCard(accentOverride = ringColor, borderColor = if (isTimerActive) ringColor.copy(alpha = 0.5f) else TacticalTokens.BorderHairline) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(106.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
                        val stroke = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Butt)
                        drawArc(TacticalTokens.BorderHairline, 0f, 360f, false, style = stroke)
                        val sweep = when { isFinished -> 360f; isTimerActive -> (progress * 360f).coerceIn(6f, 360f); else -> 24f }
                        drawArc(if (isTimerActive) ringColor else ringColor.copy(alpha = 0.35f), -90f, sweep, false, style = stroke)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (isTimerActive) ResetTimerMath.formatMmSs(remainingMs) else "10:00", color = TacticalTokens.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                        Text(when { isFinished -> "DONE"; isTimerActive -> "ACTIVE"; else -> "STANDBY" }, color = if (isTimerActive) ringColor else TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val headline = when {
                        isFinished -> "${timerState?.preset?.label ?: "Block"} complete"
                        breathingCue != null -> "${breathingCue.phase.label} · ${breathingCue.secondInPhase}/${breathingCue.phaseDurationSec}s"
                        isTimerActive -> timerState?.preset?.label ?: "Active block"
                        else -> "Ready for a block"
                    }
                    Text(headline, color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HALT_CHIPS.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pair.forEach { label ->
                                val checked = label in haltSelectedHolder.value
                                Box(
                                    modifier = Modifier.weight(1f).heightIn(min = 32.dp).clip(CockpitShape)
                                        .background(if (checked) palette.accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated)
                                        .border(TacticalTokens.BorderWidth, if (checked) palette.accent else TacticalTokens.BorderHairline, CockpitShape)
                                        .clickable { haltSelectedHolder.value = if (checked) haltSelectedHolder.value - label else haltSelectedHolder.value + label }
                                        .padding(horizontal = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(label, color = if (checked) palette.accent else TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                    if (!isTimerActive) {
                        CockpitPrimaryButton("START 10M RESET", palette.accent, Modifier.fillMaxWidth()) { startResetPreset(ResetTimerPreset.URGE_RESET_10M) }
                    } else if (isFinished && timerState?.preset == ResetTimerPreset.FOCUS_50M) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CockpitPrimaryButton("10M BREAK", palette.secondary, Modifier.weight(1f)) { startResetPreset(ResetTimerPreset.BREAK_10M) }
                            CockpitPrimaryButton("CLEAR", TacticalTokens.TextSecondary, Modifier.weight(0.7f), clearResetTimer)
                        }
                    } else {
                        CockpitPrimaryButton(if (isFinished) "CLEAR TIMER" else "STOP RESET", if (isFinished) TacticalTokens.AccentReady else TacticalTokens.AccentLocked, Modifier.fillMaxWidth(), clearResetTimer)
                    }
                }
            }
        }

        // 03 // ACTIVE SHIELDS
        CockpitSectionHeader("03 // ACTIVE SHIELDS", if (activeShieldCount == 4) "ZERO LEAKS" else "$activeShieldCount/4 ACTIVE", if (activeShieldCount == 4) TacticalTokens.AccentReady else palette.accent)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShieldStatusPill("Overnight", when { overnightActiveNow -> "ACTIVE"; overnightEnabled -> overnightWindow; else -> "OFF" }, overnightEnabled, palette.accent, Modifier.weight(1f)) { onNavigateToShields(true) }
                ShieldStatusPill("Suspended", "$suspendedAppCount ${if (suspendedAppCount == 1) "APP" else "APPS"}", suspendedAppCount > 0, palette.accent, Modifier.weight(1f)) { onNavigateToShields(false) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShieldStatusPill("Private DNS", when { isDnsLockArmed -> "LOCKED DoT"; !privateDnsHost.isNullOrBlank() -> "STRICT DoT"; else -> "AUTO" }, dnsActive, palette.accent, Modifier.weight(1f), onNavigateToVault)
                ShieldStatusPill("API ${Build.VERSION.SDK_INT} Guard", when { apiGuardActive -> "ACTIVE"; isDeviceOwner -> "DO ONLY"; else -> "CHECK" }, apiGuardActive, TacticalTokens.AccentReady, Modifier.weight(1f), onNavigateToVault)
            }
        }
    }
}

@Composable
private fun CockpitSectionHeader(title: String, badge: String, accent: Color) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(title, color = TacticalTokens.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        CockpitBadge(badge, accent)
    }
}

@Composable
private fun CockpitBadge(text: String, accent: Color) {
    Box(Modifier.padding(start = 6.dp).clip(CockpitShape).background(accent.copy(alpha = 0.14f)).border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), CockpitShape).padding(horizontal = 6.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun LoadoutSquareCard(modeLabel: String, title: String, subtitle: String, accent: Color, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier.heightIn(min = 86.dp).clip(CockpitShape)
            .background(if (active) accent.copy(alpha = 0.14f) else TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, if (active) accent else TacticalTokens.BorderHairline, CockpitShape)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(modeLabel, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
        Text(title, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CockpitPrimaryButton(label: String, accent: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier = modifier.heightIn(min = 42.dp).clip(CockpitShape).background(accent.copy(alpha = 0.18f)).border(TacticalTokens.BorderWidth, accent, CockpitShape).clickable(onClick = onClick).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ShieldStatusPill(label: String, value: String, active: Boolean, activeAccent: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier = modifier.heightIn(min = 44.dp).clip(CockpitShape).background(TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, if (active) activeAccent.copy(alpha = 0.45f) else TacticalTokens.BorderHairline, CockpitShape)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(value, color = if (active) activeAccent else TacticalTokens.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 6.dp))
    }
}

private fun fmtMin(minuteOfDay: Int): String {
    val norm = ((minuteOfDay % 1440) + 1440) % 1440
    return String.format(Locale.US, "%02d:%02d", norm / 60, norm % 60)
}
