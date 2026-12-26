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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.CooldownManager
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.ZenRuleManager
import com.focuslock.app.ZenRuleStatus
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ZenEffectSpec
import com.focuslock.app.domain.ZenEvaluationResult
import com.focuslock.app.domain.ZenInterruptionTier
import com.focuslock.app.domain.ZenRulePolicyMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ZenRowShape = RoundedCornerShape(TacticalTokens.CardRadius)
private const val DND_SETTINGS_EXEMPT_WINDOW_MS = 60_000L

private data class ZenGrayscaleUiSnapshot(
    val hasDndPerm: Boolean = false,
    val zenActive: Boolean = false,
    val grayscaleOn: Boolean = false,
    val coreTimerArmed: Boolean = false,
    val cardLockArmed: Boolean = false
)

private fun readZenGrayscaleSnapshot(appContext: Context): ZenGrayscaleUiSnapshot = ZenGrayscaleUiSnapshot(
    hasDndPerm = ZenRuleManager.hasNotificationPolicyAccess(appContext),
    zenActive = ZenRuleManager.isZenActive(appContext),
    grayscaleOn = ZenRuleManager.isGrayscaleObservedOn(appContext) ||
        WatchdogPreferences.isGrayscaleEnabledDirectBoot(appContext),
    coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
    cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_ZEN_GRAYSCALE)
)

/**
 * Zen & Grayscale Tactical HUD card with per-card CooldownManager timer + Core Timer OR-gating
 * and an explicit user-triggered GRANT DND ACCESS button (never auto-launched on SYNC).
 */
@Composable
internal fun ZenGrayscaleCard(appContext: Context) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val apiSupported = remember { ZenRuleManager.isApiSupported() }
    val deviceEffectsSupported = remember { ZenRuleManager.isZenDeviceEffectsSupported() }
    val snapState = remember { mutableStateOf(ZenGrayscaleUiSnapshot()) }
    val refreshTick = remember { mutableStateOf(0) }
    val dimWallState = remember { mutableStateOf(true) }
    val nightState = remember { mutableStateOf(false) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshSnapshot() {
        scope.launch(Dispatchers.IO) {
            val refreshed = runCatching { readZenGrayscaleSnapshot(appContext) }.getOrNull()
            if (refreshed != null) withContext(Dispatchers.Main) { snapState.value = refreshed }
        }
    }

    LaunchedEffect(appContext) {
        snapState.value = withContext(Dispatchers.IO) { readZenGrayscaleSnapshot(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick.value += 1
                refreshSnapshot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(snapState.value.coreTimerArmed) {
        if (!snapState.value.coreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            if (!withContext(Dispatchers.IO) { WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext) }) {
                snapState.value = withContext(Dispatchers.IO) { readZenGrayscaleSnapshot(appContext) }
                break
            }
        }
    }

    val snap = snapState.value
    val effectivelyLocked = ShieldCardLockMath.isEffectivelyLocked(snap.cardLockArmed, snap.coreTimerArmed)
    val lockReason = ShieldCardLockMath.lockReasonLabel(snap.cardLockArmed, snap.coreTimerArmed)
    val grayscaleLockedOn = snap.grayscaleOn && effectivelyLocked
    val zenLockedOn = snap.zenActive && effectivelyLocked
    val anyLockedOn = grayscaleLockedOn || zenLockedOn || snap.cardLockArmed
    val anyActive = snap.grayscaleOn || snap.zenActive
    val mood = when {
        anyLockedOn -> HudMood.LOCKED
        anyActive -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val headerBadge = if (anyLockedOn) "LOCKED ON" else "ALARMS ALLOWED"
    val headerBadgeColor = if (anyLockedOn) TacticalTokens.AccentLocked else TacticalTokens.AccentReady

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (anyLockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("ZEN & GRAYSCALE", headerBadge, accent, boltIcon = !anyLockedOn, lockedIcon = anyLockedOn, badgeColor = headerBadgeColor)

            ZenToggleRow(
                title = "GREYSCALE (Colour Correction)",
                subtitle = when {
                    grayscaleLockedOn -> "LOCKED ON · Colour correction guarded ($lockReason)."
                    snap.grayscaleOn -> "Active via Settings.Secure daltonizer (mode 0)."
                    effectivelyLocked -> "$lockReason active · toggle ON to lock Greyscale."
                    else -> "Direct Samsung Colour correction Greyscale (no DND perm needed)."
                },
                checked = snap.grayscaleOn,
                lockedOn = grayscaleLockedOn,
                enabled = !busyState.value && !grayscaleLockedOn,
                onToggle = { nextEnabled ->
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            ZenRuleManager.setGrayscaleEnabled(appContext, nextEnabled) to readZenGrayscaleSnapshot(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (res, refreshed) ->
                                snapState.value = refreshed
                                feedbackState.value = res.message to !res.success
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Greyscale update failed.") to true
                            }
                        }
                    }
                }
            )

            ZenToggleRow(
                title = "ZEN DND SHIELD",
                subtitle = when {
                    !apiSupported -> "Requires Android 10 (API 29)+ for managed Zen rules."
                    zenLockedOn -> "LOCKED ON · Alarms allowed ($lockReason)."
                    !snap.hasDndPerm -> "DND policy access needed — tap GRANT DND ACCESS below."
                    snap.zenActive -> "Active (alarms & emergency calls always allowed)."
                    else -> "Managed Zen DND rule with alarms always allowed."
                },
                checked = snap.zenActive,
                lockedOn = zenLockedOn,
                enabled = !busyState.value && apiSupported && !zenLockedOn,
                onToggle = { nextEnabled ->
                    busyState.value = true
                    feedbackState.value = null
                    val effects = ZenRulePolicyMath.normalizeEffects(
                        ZenEffectSpec(
                            grayscale = snap.grayscaleOn,
                            dimWallpaper = deviceEffectsSupported && dimWallState.value,
                            nightMode = deviceEffectsSupported && nightState.value
                        )
                    )
                    val eval = ZenEvaluationResult(true, listOf("manual_zen_shield"), effects, ZenInterruptionTier.ALARMS_ONLY, null)
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val res = if (nextEnabled) ZenRuleManager.applyEvaluation(appContext, eval) else ZenRuleManager.clearManagedRule(appContext)
                            res to readZenGrayscaleSnapshot(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (res, refreshed) ->
                                snapState.value = refreshed
                                feedbackState.value = res.message to !res.success
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Zen update failed.") to true
                            }
                        }
                    }
                }
            )

            if (apiSupported && !snap.hasDndPerm) {
                ShieldActionButton(
                    label = "GRANT DND ACCESS",
                    accent = LocalTacticalPalette.current.accent,
                    enabled = !busyState.value,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    scope.launch(Dispatchers.IO) {
                        WatchdogPreferences.setDndAccessExemptUntilElapsedMsDirectBoot(
                            appContext,
                            SystemClock.elapsedRealtime() + DND_SETTINGS_EXEMPT_WINDOW_MS
                        )
                        val launched = runCatching {
                            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            appContext.startActivity(intent)
                        }
                        withContext(Dispatchers.Main) {
                            feedbackState.value = if (launched.isSuccess) {
                                "Opened DND Access Settings (60s Settings Guard exemption active)." to false
                            } else {
                                "Unable to open DND Access Settings." to true
                            }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (deviceEffectsSupported) {
                    ShieldChip("DIM WALL", dimWallState.value, accent, !busyState.value, Modifier.weight(1f)) { dimWallState.value = !dimWallState.value }
                    ShieldChip("NIGHT", nightState.value, accent, !busyState.value, Modifier.weight(1f)) { nightState.value = !nightState.value }
                }
                ShieldActionButton(if (busyState.value) "SYNCING..." else "SYNC", accent, !busyState.value, Modifier.weight(1.1f)) {
                    busyState.value = true
                    feedbackState.value = null
                    val effects = ZenRulePolicyMath.normalizeEffects(
                        ZenEffectSpec(
                            grayscale = snap.grayscaleOn,
                            dimWallpaper = deviceEffectsSupported && dimWallState.value,
                            nightMode = deviceEffectsSupported && nightState.value
                        )
                    )
                    val eval = ZenEvaluationResult(true, listOf("manual_zen_shield"), effects, ZenInterruptionTier.ALARMS_ONLY, null)
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val gsMsg = if (snap.grayscaleOn) {
                                val gs = ZenRuleManager.setGrayscaleEnabled(appContext, true)
                                if (!gs.success) gs.message else "Greyscale verified"
                            } else null
                            val zenRes = if (apiSupported) ZenRuleManager.applyEvaluation(appContext, eval) else null
                            val refreshed = readZenGrayscaleSnapshot(appContext)
                            val msg = when {
                                zenRes == null -> gsMsg ?: "Synced (Zen requires Android 10+)."
                                zenRes.success -> if (gsMsg != null) "$gsMsg · ${zenRes.message}" else zenRes.message
                                zenRes.status == ZenRuleStatus.PERMISSION_REQUIRED ->
                                    if (gsMsg != null) "$gsMsg · Tap GRANT DND ACCESS." else zenRes.message
                                else -> zenRes.message
                            }
                            val isErr = (zenRes != null && !zenRes.success && gsMsg == null) ||
                                (gsMsg != null && gsMsg != "Greyscale verified")
                            Triple(refreshed, msg, isErr)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (refreshed, msg, isErr) ->
                                snapState.value = refreshed
                                feedbackState.value = msg to isErr
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Zen & Greyscale sync failed.") to true
                            }
                        }
                    }
                }
            }

            ShieldCardTimerBar(appContext, CooldownManager.LOCK_KEY_ZEN_GRAYSCALE, accent, !busyState.value, refreshTick.value) {
                refreshSnapshot()
            }
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun ZenToggleRow(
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
            .clip(ZenRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (lockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, ZenRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = title,
                    color = if (lockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (lockedOn) {
                    Box(Modifier.clip(ZenRowShape).background(TacticalTokens.AccentLocked.copy(alpha = 0.16f)).border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), ZenRowShape).padding(horizontal = 5.dp, vertical = 2.dp)) {
                        Text("LOCKED ON", color = TacticalTokens.AccentLocked, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                    }
                }
            }
            Text(subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}
