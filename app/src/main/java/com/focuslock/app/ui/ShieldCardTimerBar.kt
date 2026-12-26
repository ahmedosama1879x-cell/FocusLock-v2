package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.CooldownManager
import com.focuslock.app.CooldownPresetGrid
import com.focuslock.app.PendingCooldown
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.ShieldCardLockMath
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
    return ShieldCardTimerSnapshot(armed, preferred, armedMs, pending, remaining)
}

/** Arms the card's CooldownManager lock with the currently selected duration slot. */
internal fun armShieldCardLockOnIo(appContext: Context, lockKey: String): Long {
    val preferredMs = CooldownManager.getPreferredDurationMs(appContext, lockKey)
    WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
    CooldownManager.recordArmedDuration(appContext, lockKey, preferredMs)
    return preferredMs
}

/**
 * Handles flipping a shield card's main Switch OFF using the exact `LockFeatureCard` flow:
 * starts the snapshotted unlock cooldown if locked (or completes unlock if already ready/unlocked).
 */
internal fun requestShieldCardUnlockOnIo(
    appContext: Context,
    lockKey: String,
    isCoreTimerArmed: Boolean,
    label: String,
    onImmediateDisarm: () -> Pair<String, Boolean>
): Pair<String, Boolean> {
    if (isCoreTimerArmed) {
        return "$label is locked by Monotonic Core Timer." to true
    }
    val pending = CooldownManager.getPendingCooldown(appContext, lockKey)
    if (pending != null) {
        if (CooldownManager.isReadyToUnlock(appContext, lockKey)) {
            WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, false)
            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
            CooldownManager.clearArmedDuration(appContext, lockKey)
            CooldownManager.notifyLockStateChanged()
            return onImmediateDisarm()
        }
        val rem = CooldownManager.getRemainingMs(appContext, lockKey)
        return "$label cooldown running (${CooldownManager.formatRemainingTime(rem)})." to false
    }
    val cardArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, lockKey)
    if (cardArmed) {
        val armedMs = CooldownManager.getArmedDurationMs(appContext, lockKey)
        CooldownManager.startSnapshottedUnlockCooldown(appContext, lockKey, armedMs)
        return "Started ${CooldownManager.formatDurationShort(armedMs)} unlock cooldown for $label." to false
    }
    return onImmediateDisarm()
}

/**
 * Unified per-card `CooldownManager` Timer Lock grid matching `LockFeatureCard` UX in `LockControlsUi.kt`:
 * - Collects live `CooldownManager.lockStateVersion` so external enforcement (e.g., Dark-Room 1h Greyscale)
 *   immediately updates the active amber dial square, header, and green upward-only extend buttons.
 */
@Composable
internal fun ShieldCardTimerBar(
    appContext: Context,
    lockKey: String,
    labelPrefix: String,
    isFeatureArmed: Boolean,
    enabled: Boolean,
    refreshSignal: Int = 0,
    onRatchetExtended: ((Long) -> Unit)? = null,
    onConfirmUnlock: () -> Pair<String, Boolean>,
    onStateChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val lockStateVersion = CooldownManager.lockStateVersion.collectAsState()
    val snapState = remember { mutableStateOf(ShieldCardTimerSnapshot()) }
    val remainingState = remember { mutableLongStateOf(0L) }
    val busyState = remember { mutableStateOf(false) }
    val noteState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, lockKey, refreshSignal, isFeatureArmed, lockStateVersion.value) {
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
    val isTimerLocked = isFeatureArmed || snap.isCardLockArmed || snap.pendingCooldown != null
    val presets = remember(lockKey) { CooldownManager.presetsForLockKey(lockKey) }
    val presetDurations = remember(presets) { presets.map { it.durationMs } }
    val dialSync = remember(isTimerLocked, snap.armedMs, snap.preferredMs, snap.pendingCooldown, presetDurations) {
        ShieldCardLockMath.resolveTimerDialSyncState(
            isLocked = isTimerLocked,
            armedDurationMs = snap.armedMs,
            preferredDurationMs = snap.preferredMs,
            pendingCooldownDurationMs = snap.pendingCooldown?.durationMs,
            availableSlotDurationsMs = presetDurations
        )
    }
    val effectiveMs = dialSync.activeSlotDurationMs
    val hasLongerSlot = dialSync.hasLongerSlot
    val controlsEnabled = enabled && !busyState.value

    fun runTimerMutation(block: () -> Pair<String, Boolean>) {
        busyState.value = true
        noteState.value = null
        scope.launch(Dispatchers.IO) {
            val result = runCatching { block() }.getOrElse { err ->
                (err.localizedMessage ?: "Timer Lock update failed.") to true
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

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(TimerBarShape)
                .background(TacticalTokens.BgElevated)
                .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, TimerBarShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isTimerLocked) {
                    Text(
                        text = "Timer Lock · ${CooldownManager.formatDurationShort(effectiveMs)}",
                        color = TacticalTokens.AccentReset,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = if (snap.pendingCooldown != null) "COOLING DOWN" else "UPWARD ONLY",
                        color = if (hasLongerSlot) TacticalTokens.AccentReady else TacticalTokens.TextMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                } else {
                    Text(
                        text = "Timer Lock",
                        color = TacticalTokens.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "Selected: ${CooldownManager.formatDurationShort(snap.preferredMs)}",
                        color = TacticalTokens.AccentShield,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            CooldownPresetGrid(
                presets = presets,
                selectedDurationMs = effectiveMs,
                enabled = controlsEnabled,
                lockedFloorDurationMs = if (isTimerLocked) effectiveMs else null,
                onSelectDuration = { nextMs ->
                    runTimerMutation {
                        if (isTimerLocked) {
                            if (!WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, lockKey)) {
                                WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, true)
                                CooldownManager.recordArmedDuration(appContext, lockKey, effectiveMs)
                            }
                            val r = CooldownManager.ratchetArmedDurationUp(appContext, lockKey, nextMs)
                            if (r.success) {
                                onRatchetExtended?.invoke(r.newDurationMs)
                                "Timer Lock extended to ${CooldownManager.formatDurationShort(r.newDurationMs)} (upward only)." to false
                            } else {
                                (r.errorMessage ?: "Ratchet rejected.") to true
                            }
                        } else {
                            CooldownManager.setPreferredDurationMs(appContext, lockKey, nextMs)
                            "Selected ${CooldownManager.formatDurationShort(nextMs)} Timer Lock." to false
                        }
                    }
                }
            )

            if (isTimerLocked && hasLongerSlot) {
                Text(
                    text = "Tap a longer slot to extend Timer Lock immediately (upward only).",
                    color = TacticalTokens.AccentReady,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (snap.pendingCooldown != null) {
            val isReady = remainingState.longValue <= 0L
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TimerBarShape)
                    .background(TacticalTokens.BgElevated)
                    .border(
                        TacticalTokens.BorderWidth,
                        if (isReady) TacticalTokens.AccentReady.copy(alpha = 0.45f) else TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                        TimerBarShape
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isReady) {
                        "$labelPrefix UNLOCK READY (00:00)"
                    } else {
                        "$labelPrefix UNLOCK COOLDOWN: ${CooldownManager.formatRemainingTime(remainingState.longValue)}"
                    },
                    color = if (isReady) TacticalTokens.AccentReady else TacticalTokens.AccentReset,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
                Button(
                    onClick = {
                        runTimerMutation {
                            if (!CooldownManager.isReadyToUnlock(appContext, lockKey)) {
                                "Cooldown not yet complete." to true
                            } else {
                                WatchdogPreferences.setShieldCardLockArmedDirectBoot(appContext, lockKey, false)
                                CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                CooldownManager.clearArmedDuration(appContext, lockKey)
                                CooldownManager.notifyLockStateChanged()
                                onConfirmUnlock()
                            }
                        }
                    },
                    enabled = controlsEnabled && isReady,
                    shape = TimerBarShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("Confirm Unlock Now")
                }
                OutlinedButton(
                    onClick = {
                        runTimerMutation {
                            CooldownManager.cancelCooldown(appContext, lockKey)
                            "Unlock cancelled; $labelPrefix remains locked." to false
                        }
                    },
                    enabled = controlsEnabled,
                    shape = TimerBarShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget)
                ) {
                    Text("Cancel Unlock (Keep Locked)")
                }
            }
        }

        ShieldFeedbackLine(noteState.value)
    }
}
