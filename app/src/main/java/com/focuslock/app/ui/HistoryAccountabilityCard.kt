package com.focuslock.app.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.BrowserDnsPolicyManager
import com.focuslock.app.HistoryAccountabilityLockState
import com.focuslock.app.domain.CooldownMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HISTORY_LOCK_CHIPS = listOf(
    "1h" to 3_600_000L,
    "24h" to 86_400_000L,
    "3d" to 259_200_000L,
    "7d" to 604_800_000L
)
private val HistoryCardShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Bounded History Accountability Lock card: enforces Chrome history retention + activity-page
 * blocks + Gemini-safe Google App guard with a Direct-Boot monotonic + wall-clock timer
 * (max 30d, zero FOREVER locks, upward-only extend, no early cancel while locked).
 */
@Composable
internal fun HistoryAccountabilityCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lockState = remember { mutableStateOf(HistoryAccountabilityLockState()) }
    val snapshotElapsedState = remember { mutableLongStateOf(0L) }
    val liveRemainingState = remember { mutableLongStateOf(0L) }
    val selectedDurationState = remember { mutableLongStateOf(clampHistoryDuration(3_600_000L)) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, isDeviceOwner) {
        val loaded = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext) }
        lockState.value = loaded
        snapshotElapsedState.longValue = SystemClock.elapsedRealtime()
        liveRemainingState.longValue = loaded.remainingMs
    }

    val snapshotRemaining = lockState.value.remainingMs
    val snapshotElapsed = snapshotElapsedState.longValue
    LaunchedEffect(lockState.value.isPolicyArmed, snapshotRemaining, snapshotElapsed) {
        if (!lockState.value.isPolicyArmed || snapshotRemaining <= 0L) {
            liveRemainingState.longValue = 0L
            return@LaunchedEffect
        }
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - snapshotElapsed).coerceAtLeast(0L)
            val left = (snapshotRemaining - elapsed).coerceAtLeast(0L)
            liveRemainingState.longValue = left
            if (left <= 0L) {
                val refreshed = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext) }
                lockState.value = refreshed
                snapshotElapsedState.longValue = SystemClock.elapsedRealtime()
                liveRemainingState.longValue = refreshed.remainingMs
                break
            }
            delay(1_000L)
        }
    }

    val isPolicyArmed = isDeviceOwner && lockState.value.isPolicyArmed
    val liveRemainingMs = if (isPolicyArmed) liveRemainingState.longValue else 0L
    val isLockedBounded = isPolicyArmed && liveRemainingMs > 0L
    val selectedDur = clampHistoryDuration(selectedDurationState.longValue)
    val canExtendUpward = isLockedBounded && CooldownMath.isUpwardRatchet(selectedDur, liveRemainingMs)
    val mood = when {
        !isDeviceOwner -> HudMood.RESET
        isLockedBounded -> HudMood.LOCKED
        isPolicyArmed -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !isDeviceOwner -> "NOT DEVICE OWNER"
        isLockedBounded -> "LOCKED · BOUNDED"
        isPolicyArmed -> "ARMED · EXPIRED"
        else -> "UNLOCKED"
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedBounded) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("HISTORY ACCOUNTABILITY", badge, accent, lockedIcon = isLockedBounded || isPolicyArmed)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(HistoryCardShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, HistoryCardShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(
                        text = when {
                            !isDeviceOwner -> "Device Owner inactive"
                            isLockedBounded -> "HISTORY & GOOGLE GUARD ACTIVE"
                            isPolicyArmed -> "Policy active · timer expired"
                            else -> "Bounded history + Gemini-safe guard"
                        },
                        color = TacticalTokens.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isLockedBounded) {
                        Text(
                            text = formatBoundedRemaining(liveRemainingMs),
                            color = TacticalTokens.AccentLocked,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
                Text(
                    text = if (isLockedBounded) {
                        "Bounded lock active (max 30d). Upward-only extend; no early cancel."
                    } else {
                        "Chrome Save ON · Delete/Incognito/Guest OFF · Blocks myactivity & Google App history (Gemini safe)."
                    },
                    color = TacticalTokens.TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 3
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HISTORY_LOCK_CHIPS.forEach { (label, ms) ->
                    val clamped = clampHistoryDuration(ms)
                    val chipEnabled = !busyState.value && (!isLockedBounded || CooldownMath.isUpwardRatchet(clamped, liveRemainingMs))
                    ShieldChip(
                        label = label,
                        selected = selectedDur == clamped && chipEnabled,
                        accent = accent,
                        enabled = chipEnabled,
                        modifier = Modifier.weight(1f)
                    ) {
                        selectedDurationState.longValue = clamped
                        feedbackState.value = null
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val primaryLabel = when {
                    busyState.value -> "APPLYING..."
                    isLockedBounded && canExtendUpward -> "EXTEND LOCK"
                    isLockedBounded -> "RE-VERIFY LOCK"
                    isPolicyArmed -> "LOCK WITH TIMER"
                    else -> "APPLY HISTORY LOCK"
                }
                ShieldActionButton(primaryLabel, accent, !busyState.value && isDeviceOwner, Modifier.weight(1f)) {
                    val dur = clampHistoryDuration(selectedDurationState.longValue)
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val res = BrowserDnsPolicyManager.applyHistoryAccountabilityLock(appContext, dur)
                            res to BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (res, refreshed) ->
                                lockState.value = refreshed
                                snapshotElapsedState.longValue = SystemClock.elapsedRealtime()
                                liveRemainingState.longValue = refreshed.remainingMs
                                feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Updated.") to !res.success
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "History lock update failed.") to true
                            }
                        }
                    }
                }
                if (isPolicyArmed && !isLockedBounded) {
                    ShieldActionButton("CLEAR", TacticalTokens.TextSecondary, !busyState.value && isDeviceOwner, Modifier.weight(0.55f)) {
                        busyState.value = true
                        feedbackState.value = null
                        scope.launch(Dispatchers.IO) {
                            val outcome = runCatching {
                                val res = BrowserDnsPolicyManager.setHistoryAccountabilityLock(appContext, enabled = false)
                                res to BrowserDnsPolicyManager.getHistoryAccountabilityLockState(appContext)
                            }
                            withContext(Dispatchers.Main) {
                                busyState.value = false
                                outcome.onSuccess { (res, refreshed) ->
                                    lockState.value = refreshed
                                    snapshotElapsedState.longValue = SystemClock.elapsedRealtime()
                                    liveRemainingState.longValue = refreshed.remainingMs
                                    feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Cleared.") to !res.success
                                }.onFailure { err ->
                                    feedbackState.value = (err.localizedMessage ?: "Failed to clear history lock.") to true
                                }
                            }
                        }
                    }
                }
            }
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

private fun clampHistoryDuration(durationMs: Long): Long =
    durationMs.coerceIn(1L, BrowserDnsPolicyManager.HISTORY_LOCK_MAX_DURATION_MS)
