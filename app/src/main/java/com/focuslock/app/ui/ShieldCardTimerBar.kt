package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.CooldownManager
import com.focuslock.app.PendingCooldown
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val TimerBarShape = RoundedCornerShape(TacticalTokens.CardRadius)

private data class ShieldCardTimerSnapshot(
    val isCardLockArmed: Boolean = false,
    val preferredMs: Long = CooldownManager.DURATION_30S_MS,
    val armedMs: Long? = null,
    val pendingCooldown: PendingCooldown? = null,
    val remainingMs: Long = 0L
)

private fun readShieldCardTimerSnapshot(appContext: Context, lockKey: String): ShieldCardTimerSnapshot {
    val armed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, lockKey)
    val preferred = CooldownManager.getPreferredDurationMs(appContext, lockKey)
    val pending = CooldownManager.getPendingCooldown(appContext, lockKey)
    val armedMs = if (armed || pending != null) CooldownManager.getArmedDurationMs(appContext, lockKey) else null
    val remaining = if (pending != null) CooldownManager.getRemainingMs(appContext, lockKey) else 0L
    return ShieldCardTimerSnapshot(
        isCardLockArmed = armed,
        preferredMs = preferred,
        armedMs = armedMs,
        pendingCooldown = pending,
        remainingMs = remaining
    )
}

/**
 * Reusable per-card bounded `CooldownManager` unlock timer section for VAULT Shield cards.
 * Matches `GuardedLockCard` lock-timer UX: 3x3 preset ladder (30s–7d), upward-only ratchet (`↑`),
 * start/cancel/complete cooldown unlock, and Direct-Boot persistence.
 */
@Composable
internal fun ShieldCardTimerBar(
    appContext: Context,
    lockKey: String,
    accent: Color,
    enabled: Boolean,
    refreshSignal: Int = 0,
    onStateChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snapState = remember { mutableStateOf(ShieldCardTimerSnapshot()) }
    val remainingState = remember { mutableLongStateOf(0L) }
    val busyState = remember { mutableStateOf(false) }
    val noteState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, lockKey, refreshSignal) {
        val loaded = withContext(Dispatchers.IO) { readShieldCardTimerSnapshot(appContext, lockKey) }
        snapState.value = loaded
        remainingState.longValue = loaded.remainingMs
    }

    val pending = snapState.value.pendingCooldown
    LaunchedEffect(pending) {
        if (pending == null) {
            remainingState.longValue = 0L
            return@LaunchedEffect
        }
        while (true) {
            val rem = withContext(Dispatchers.IO) { CooldownManager.getRemainingMs(appContext, lockKey) }
            remainingState.longValue = rem
            if (rem <= 0L) break
            delay(1_000L)
        }
    }

    val snap = snapState.value
    val isLocked = snap.isCardLockArmed || snap.pendingCooldown != null
    val effectiveMs = snap.pendingCooldown?.durationMs ?: snap.armedMs ?: snap.preferredMs
    val presets = remember(lockKey) { CooldownManager.presetsForLockKey(lockKey) }
    val controlsEnabled = enabled && !busyState.value

    fun runTimerMutation(block: () -> Pair<String, Boolean>) {
        busyState.value = true
        noteState.value = null
        scope.launch(Dispatchers.IO) {
            val result = runCatching { block() }.getOrElse { err ->
                (err.localizedMessage ?: "Timer update failed.") to true
            }
            val refreshed = readShieldCardTimerSnapshot(appContext, lockKey)
            withContext(Dispatchers.Main) {
                busyState.value = false
                snapState.value = refreshed
                remainingState.longValue = refreshed.remainingMs
                noteState.value = result
                onStateChanged()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TimerBarShape)
            .background(TacticalTokens.BgElevated)
            .border(
                TacticalTokens.BorderWidth,
                if (isLocked) TacticalTokens.AccentLocked.copy(alpha = 0.5f) else TacticalTokens.BorderHairline,
                TimerBarShape
            )
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = when {
                    snap.pendingCooldown != null && remainingState.longValue > 0L ->
                        "CARD COOLDOWN · ${CooldownManager.formatRemainingTime(remainingState.longValue)}"
                    snap.pendingCooldown != null -> "CARD COOLDOWN READY"
                    snap.isCardLockArmed -> "CARD TIMER LOCKED · ${CooldownManager.formatDurationShort(effectiveMs)}"
                    else -> "CARD UNLOCK TIMER · OFF"
                },
                color = if (isLocked) TacticalTokens.AccentLocked else TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = if (isLocked) "↑ EXTEND ONLY" else "BOUNDED ≤7D",
                color = TacticalTokens.TextMuted,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            presets.chunked(3).forEach { rowPresets ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    rowPresets.forEach { preset ->
                        val isCurrent = preset.durationMs == effectiveMs
                        val isUpwardOption = isLocked && preset.durationMs > effectiveMs
                        val chipEnabled = controlsEnabled && (!isLocked || isUpwardOption)
                        val label = if (isUpwardOption) "↑ ${preset.label}" else preset.label
                        ShieldChip(
                            label = label,
                            selected = isCurrent,
                            accent = if (isLocked) TacticalTokens.AccentLocked else accent,
                            enabled = chipEnabled,
                            modifier = Modifier.weight(1f)
                        ) {
                            runTimerMutation {
                                if (isLocked) {
                                    val r = CooldownManager.ratchetArmedDurationUp(appContext, lockKey, preset.durationMs)
                                    if (r.success) {
                                        "Card timer extended to ${CooldownManager.formatDurationShort(r.newDurationMs)}." to false
                                    } else {
                                        (r.errorMessage ?: "Ratchet rejected.") to true
                                    }
                                } else {
                                    CooldownManager.setPreferredDurationMs(appContext, lockKey, preset.durationMs)
                                    "Selected ${preset.label} unlock timer." to false
                                }
                            }
                        }
                    }
                }
            }
        }

        when {
            snap.pendingCooldown != null && remainingState.longValue > 0L -> {
                ShieldActionButton(
                    label = "CANCEL COOLDOWN",
                    accent = TacticalTokens.AccentLocked,
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    runTimerMutation {
                        CooldownManager.cancelCooldown(appContext, lockKey)
                        "Unlock cooldown cancelled; card remains locked." to false
                    }
                }
            }

            snap.pendingCooldown != null -> {
                ShieldActionButton(
                    label = "COMPLETE CARD UNLOCK",
                    accent = TacticalTokens.AccentReady,
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    runTimerMutation {
                        if (!CooldownManager.isReadyToUnlock(appContext, lockKey)) {
                            "Cooldown not yet complete." to true
                        } else {
                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                            CooldownManager.clearArmedDuration(appContext, lockKey)
                            WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, false)
                            "Card unlock timer cleared." to false
                        }
                    }
                }
            }

            snap.isCardLockArmed -> {
                ShieldActionButton(
                    label = "START UNLOCK COOLDOWN (${CooldownManager.formatDurationShort(effectiveMs)})",
                    accent = TacticalTokens.AccentLocked,
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    runTimerMutation {
                        CooldownManager.startSnapshottedUnlockCooldown(appContext, lockKey, effectiveMs)
                        "Started ${CooldownManager.formatDurationShort(effectiveMs)} unlock cooldown." to false
                    }
                }
            }

            else -> {
                ShieldActionButton(
                    label = "ARM CARD LOCK (${CooldownManager.formatDurationShort(snap.preferredMs)})",
                    accent = accent,
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    runTimerMutation {
                        CooldownManager.recordArmedDuration(appContext, lockKey, snap.preferredMs)
                        WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
                        "Card lock armed (${CooldownManager.formatDurationShort(snap.preferredMs)})." to false
                    }
                }
            }
        }

        ShieldFeedbackLine(noteState.value)
    }
}
