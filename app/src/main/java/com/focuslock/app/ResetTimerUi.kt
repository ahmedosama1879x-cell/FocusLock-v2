package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.domain.ResetTimerMath
import com.focuslock.app.domain.ResetTimerPreset
import com.focuslock.app.domain.ResetTimerState
import com.focuslock.app.ui.components.AnthemInlayStrip
import com.focuslock.app.ui.components.PixelBoltSprite
import com.focuslock.app.ui.components.PixelCrownSprite
import com.focuslock.app.ui.components.ShieldIntegrityBar
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.components.clampShieldSegments
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val HALT_ITEMS = listOf("Hungry", "Angry", "Lonely", "Tired")
private val TacticalControlShape = RoundedCornerShape(TacticalTokens.CardRadius)

@Composable
internal fun FocusResetTimerCard(context: Context) {
    val appContext = remember(context) { context.applicationContext }
    val currentBootCount = remember(appContext) {
        WatchdogPreferences.getCurrentBootCount(appContext)
    }
    val timerStateHolder = remember(appContext) {
        mutableStateOf(WatchdogPreferences.getResetTimerStateDirectBoot(appContext))
    }
    val nowElapsedMsHolder = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val nowWallMsHolder = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val expandedHolder = rememberSaveable { mutableStateOf(true) }
    val haltSelectedHolder = remember { mutableStateOf(emptySet<String>()) }

    val timerState = timerStateHolder.value
    val nowElapsedMs = nowElapsedMsHolder.longValue
    val nowWallMs = nowWallMsHolder.longValue
    val expanded = expandedHolder.value
    val haltSelected = haltSelectedHolder.value

    LaunchedEffect(timerState?.active, timerState?.startedElapsedMs, timerState?.preset) {
        val state = timerState ?: return@LaunchedEffect
        if (!state.active) return@LaunchedEffect
        while (true) {
            val nowEl = SystemClock.elapsedRealtime()
            val nowWl = System.currentTimeMillis()
            nowElapsedMsHolder.longValue = nowEl
            nowWallMsHolder.longValue = nowWl
            if (ResetTimerMath.isFinished(state, nowEl, nowWl, currentBootCount)) {
                break
            }
            delay(250L)
        }
    }

    val state = timerState
    val isActive = state?.active == true
    val isFinished = if (isActive && state != null) {
        ResetTimerMath.isFinished(state, nowElapsedMs, nowWallMs, currentBootCount)
    } else {
        false
    }
    val elapsedMs = if (isActive && state != null) {
        ResetTimerMath.elapsedMs(state, nowElapsedMs, nowWallMs, currentBootCount)
    } else {
        0L
    }
    val remainingMs = if (isActive && state != null) {
        ResetTimerMath.remainingMs(state, nowElapsedMs, nowWallMs, currentBootCount)
    } else {
        0L
    }
    val progress = if (isActive && state != null) {
        ResetTimerMath.progressFraction(state, nowElapsedMs, nowWallMs, currentBootCount)
    } else {
        0f
    }
    val breathingCue = if (isActive && !isFinished && state?.preset == ResetTimerPreset.URGE_RESET_10M) {
        ResetTimerMath.breathingCueAt(elapsedMs)
    } else {
        null
    }

    val mood = when {
        !isActive || state == null || isFinished -> HudMood.READY
        state.preset == ResetTimerPreset.URGE_RESET_10M -> HudMood.RESET
        else -> HudMood.FOCUS
    }
    val moodAccent = TacticalTokens.accentFor(mood)

    val tagText = when {
        !isActive || state == null -> "READY"
        isFinished -> "DONE"
        state.preset == ResetTimerPreset.URGE_RESET_10M -> "RESET"
        state.preset == ResetTimerPreset.FOCUS_50M -> "FOCUS"
        else -> "BREAK"
    }

    val startPreset: (ResetTimerPreset) -> Unit = { preset ->
        val nowEl = SystemClock.elapsedRealtime()
        val nowWl = System.currentTimeMillis()
        val bootCount = WatchdogPreferences.getCurrentBootCount(appContext)
        val next = ResetTimerState(
            preset = preset,
            durationMs = preset.durationMs,
            startedElapsedMs = nowEl,
            startedWallMs = nowWl,
            startedBootCount = bootCount,
            active = true
        )
        WatchdogPreferences.saveResetTimerStateDirectBoot(appContext, next)
        nowElapsedMsHolder.longValue = nowEl
        nowWallMsHolder.longValue = nowWl
        timerStateHolder.value = next
        expandedHolder.value = true
    }

    val clearTimer: () -> Unit = {
        WatchdogPreferences.clearResetTimerStateDirectBoot(appContext)
        timerStateHolder.value = null
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = TacticalTokens.MinTouchTarget)
                    .clickable { expandedHolder.value = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                ) {
                    if (mood == HudMood.RESET) {
                        PixelBoltSprite(
                            tint = moodAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        PixelCrownSprite(
                            tint = moodAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = "FOCUS & URGE RESET",
                        color = TacticalTokens.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    TacticalStatusPill(
                        text = tagText,
                        accent = moodAccent
                    )
                }
                Text(
                    text = if (expanded) "▴" else "▾",
                    color = TacticalTokens.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = TacticalTokens.CompactGap)
                )
            }

            if (!expanded) {
                val subtitle = when {
                    isFinished && state?.preset == ResetTimerPreset.FOCUS_50M ->
                        "50m block done — take a 10m break."
                    isFinished ->
                        "Reset complete."
                    isActive && breathingCue != null ->
                        "${ResetTimerMath.formatMmSs(remainingMs)} • ${breathingCue.phase.label}"
                    isActive && state != null ->
                        "${ResetTimerMath.formatMmSs(remainingMs)} • ${state.preset.label}"
                    else ->
                        "10m urge reset • 50/10 focus blocks"
                }
                Text(
                    text = subtitle,
                    color = if (isActive) TacticalTokens.TextPrimary else TacticalTokens.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = if (isActive && !isFinished) FontFamily.Monospace else FontFamily.Default,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (!isActive || state == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TacticalPresetButton(
                        label = ResetTimerPreset.URGE_RESET_10M.label,
                        accent = TacticalTokens.AccentReset,
                        modifier = Modifier.weight(1f),
                        onClick = { startPreset(ResetTimerPreset.URGE_RESET_10M) }
                    )
                    TacticalPresetButton(
                        label = ResetTimerPreset.FOCUS_50M.label,
                        accent = TacticalTokens.AccentShield,
                        modifier = Modifier.weight(1f),
                        onClick = { startPreset(ResetTimerPreset.FOCUS_50M) }
                    )
                    TacticalPresetButton(
                        label = ResetTimerPreset.BREAK_10M.label,
                        accent = TacticalTokens.AccentReady,
                        modifier = Modifier.weight(1f),
                        onClick = { startPreset(ResetTimerPreset.BREAK_10M) }
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
                    Text(
                        text = "HALT CHECK",
                        color = TacticalTokens.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                    ) {
                        HALT_ITEMS.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                            ) {
                                pair.forEach { label ->
                                    val selected = label in haltSelected
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = TacticalTokens.MinTouchTarget)
                                            .clip(TacticalControlShape)
                                            .background(
                                                if (selected) {
                                                    TacticalTokens.AccentReset.copy(alpha = 0.14f)
                                                } else {
                                                    TacticalTokens.BgElevated
                                                }
                                            )
                                            .border(
                                                width = TacticalTokens.BorderWidth,
                                                color = if (selected) {
                                                    TacticalTokens.AccentReset
                                                } else {
                                                    TacticalTokens.BorderHairline
                                                },
                                                shape = TacticalControlShape
                                            )
                                            .clickable {
                                                haltSelectedHolder.value = if (selected) {
                                                    haltSelected - label
                                                } else {
                                                    haltSelected + label
                                                }
                                            }
                                            .padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) {
                                                TacticalTokens.AccentReset
                                            } else {
                                                TacticalTokens.TextSecondary
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                AnthemInlayStrip(mood = mood)
            } else if (isFinished) {
                val completionText = if (state.preset == ResetTimerPreset.FOCUS_50M) {
                    "50m block done — take a 10m break."
                } else {
                    "Reset complete."
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TacticalControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(
                            width = TacticalTokens.BorderWidth,
                            color = TacticalTokens.BorderHairline,
                            shape = TacticalControlShape
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                ) {
                    Text(
                        text = ResetTimerMath.formatMmSs(0L),
                        color = TacticalTokens.TextPrimary,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                    ShieldIntegrityBar(
                        activeSegments = clampShieldSegments(10, 10),
                        totalSegments = 10,
                        mood = mood
                    )
                    Text(
                        text = completionText,
                        color = TacticalTokens.AccentReady,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                ) {
                    OutlinedButton(
                        onClick = clearTimer,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TacticalTokens.MinTouchTarget),
                        shape = TacticalControlShape,
                        border = BorderStroke(TacticalTokens.BorderWidth, TacticalTokens.BorderStrong),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Dismiss",
                            color = TacticalTokens.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (state.preset == ResetTimerPreset.FOCUS_50M) {
                        Button(
                            onClick = { startPreset(ResetTimerPreset.BREAK_10M) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = TacticalTokens.MinTouchTarget),
                            shape = TacticalControlShape,
                            border = BorderStroke(
                                TacticalTokens.BorderWidth,
                                TacticalTokens.AccentShield.copy(alpha = 0.55f)
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TacticalTokens.BgElevated,
                                contentColor = TacticalTokens.AccentShield
                            )
                        ) {
                            Text(
                                text = "Start 10m Break",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                AnthemInlayStrip(mood = mood)
            } else {
                val activeSegments = clampShieldSegments((progress * 10f).roundToInt(), 10)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TacticalControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(
                            width = TacticalTokens.BorderWidth,
                            color = TacticalTokens.BorderHairline,
                            shape = TacticalControlShape
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
                ) {
                    Text(
                        text = ResetTimerMath.formatMmSs(remainingMs),
                        color = TacticalTokens.TextPrimary,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                    ShieldIntegrityBar(
                        activeSegments = activeSegments,
                        totalSegments = 10,
                        mood = mood
                    )
                    if (breathingCue != null) {
                        Text(
                            text = "${breathingCue.phase.label}  •  ${breathingCue.secondInPhase} / ${breathingCue.phaseDurationSec}",
                            color = TacticalTokens.AccentReset,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = state.preset.label,
                            color = TacticalTokens.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = clearTimer,
                        modifier = Modifier.heightIn(min = TacticalTokens.MinTouchTarget),
                        shape = TacticalControlShape,
                        border = BorderStroke(
                            TacticalTokens.BorderWidth,
                            TacticalTokens.AccentLocked.copy(alpha = 0.6f)
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Stop",
                            color = TacticalTokens.AccentLocked,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                AnthemInlayStrip(mood = mood)
            }
        }
    }
}

@Composable
private fun TacticalStatusPill(
    text: String,
    accent: Color
) {
    Text(
        text = text,
        color = accent,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(TacticalControlShape)
            .background(accent.copy(alpha = 0.14f))
            .border(
                width = TacticalTokens.BorderWidth,
                color = accent.copy(alpha = 0.45f),
                shape = TacticalControlShape
            )
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun TacticalPresetButton(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = TacticalTokens.MinTouchTarget),
        shape = TacticalControlShape,
        border = BorderStroke(TacticalTokens.BorderWidth, accent.copy(alpha = 0.5f)),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = TacticalTokens.BgElevated,
            contentColor = accent
        )
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
