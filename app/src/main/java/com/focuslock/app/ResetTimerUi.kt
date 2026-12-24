package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import kotlinx.coroutines.delay

private val HALT_ITEMS = listOf("Hungry", "Angry", "Lonely", "Tired")
private val AccentBreakBlue = Color(0xFF64B5F6)
private val BgBreakBlue = Color(0xFF182433)
private val BgActiveAmber = Color(0xFF2B2418)
private val BgActiveGreen = Color(0xFF1A2B22)
private val ChipShape = RoundedCornerShape(6.dp)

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
    val expandedHolder = rememberSaveable { mutableStateOf(timerStateHolder.value?.active == true) }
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

    val (tagText, tagColor, tagBg) = when {
        !isActive || state == null -> Triple("READY", TextSecondary, BgSurfaceAlt)
        isFinished -> Triple("DONE", AccentGreen, BgActiveGreen)
        state.preset == ResetTimerPreset.URGE_RESET_10M -> Triple("RESET", AccentAmber, BgActiveAmber)
        state.preset == ResetTimerPreset.FOCUS_50M -> Triple("FOCUS", AccentGreen, BgActiveGreen)
        else -> Triple("BREAK", AccentBreakBlue, BgBreakBlue)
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expandedHolder.value = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Focus & Urge Reset",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                LockSmallTag(
                    text = tagText,
                    textColor = tagColor,
                    bgColor = tagBg
                )
            }
            Text(
                text = if (expanded) "▴" else "▾",
                color = TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 8.dp)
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
                color = if (isActive) TextPrimary else TextSecondary,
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
                Button(
                    onClick = { startPreset(ResetTimerPreset.URGE_RESET_10M) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BgActiveAmber,
                        contentColor = AccentAmber
                    )
                ) {
                    Text(
                        text = ResetTimerPreset.URGE_RESET_10M.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Button(
                    onClick = { startPreset(ResetTimerPreset.FOCUS_50M) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BgActiveGreen,
                        contentColor = AccentGreen
                    )
                ) {
                    Text(
                        text = ResetTimerPreset.FOCUS_50M.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Button(
                    onClick = { startPreset(ResetTimerPreset.BREAK_10M) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BgBreakBlue,
                        contentColor = AccentBreakBlue
                    )
                ) {
                    Text(
                        text = ResetTimerPreset.BREAK_10M.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "HALT check",
                    color = TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HALT_ITEMS.forEach { label ->
                        val selected = label in haltSelected
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(ChipShape)
                                .background(if (selected) BgActiveAmber else BgSurfaceAlt)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) AccentAmber else Color(0xFF282C3D),
                                    shape = ChipShape
                                )
                                .clickable {
                                    haltSelectedHolder.value = if (selected) {
                                        haltSelected - label
                                    } else {
                                        haltSelected + label
                                    }
                                }
                                .padding(vertical = 5.dp, horizontal = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (selected) AccentAmber else TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        } else if (isFinished) {
            val completionText = if (state.preset == ResetTimerPreset.FOCUS_50M) {
                "50m block done — take a 10m break."
            } else {
                "Reset complete."
            }
            Text(
                text = completionText,
                color = AccentGreen,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = clearTimer,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Dismiss",
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (state.preset == ResetTimerPreset.FOCUS_50M) {
                    Button(
                        onClick = { startPreset(ResetTimerPreset.BREAK_10M) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BgBreakBlue,
                            contentColor = AccentBreakBlue
                        )
                    ) {
                        Text(
                            text = "Start 10m Break",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        } else {
            val accentColor = when (state.preset) {
                ResetTimerPreset.URGE_RESET_10M -> AccentAmber
                ResetTimerPreset.FOCUS_50M -> AccentGreen
                ResetTimerPreset.BREAK_10M -> AccentBreakBlue
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BgSurfaceAlt)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = ResetTimerMath.formatMmSs(remainingMs),
                    color = TextPrimary,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false
                )
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = accentColor,
                    trackColor = BgSurface
                )
                if (breathingCue != null) {
                    Text(
                        text = "${breathingCue.phase.label}  •  ${breathingCue.secondInPhase} / ${breathingCue.phaseDurationSec}",
                        color = AccentAmber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                } else {
                    Text(
                        text = state.preset.label,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = clearTimer,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Stop",
                        color = AccentRed,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
