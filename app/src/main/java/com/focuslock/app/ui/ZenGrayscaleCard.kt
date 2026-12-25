package com.focuslock.app.ui

import android.content.Context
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
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.ZenRuleManager
import com.focuslock.app.ZenRuleStatus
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

private data class ZenGrayscaleUiSnapshot(
    val hasDndPerm: Boolean = false,
    val zenActive: Boolean = false,
    val grayscaleOn: Boolean = false,
    val coreTimerArmed: Boolean = false
)

private fun readZenGrayscaleSnapshot(appContext: Context): ZenGrayscaleUiSnapshot = ZenGrayscaleUiSnapshot(
    hasDndPerm = ZenRuleManager.hasNotificationPolicyAccess(appContext),
    zenActive = ZenRuleManager.isZenActive(appContext),
    grayscaleOn = ZenRuleManager.isGrayscaleObservedOn(appContext) ||
        WatchdogPreferences.isGrayscaleEnabledDirectBoot(appContext),
    coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
)

/**
 * Zen & Grayscale Tactical HUD card:
 * - Drives Grayscale directly via Samsung One UI Colour correction (`Settings.Secure`).
 * - Syncs API 35 Zen DND (`allowAlarms = true`) safely on `Dispatchers.IO` with inline status
 *   (zero crashes and zero Settings intent redirects).
 * - Enforces upward-only Monotonic Core Timer lock gating on both toggles.
 */
@Composable
internal fun ZenGrayscaleCard(appContext: Context) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val apiSupported = remember { ZenRuleManager.isApiSupported() }
    val deviceEffectsSupported = remember { ZenRuleManager.isZenDeviceEffectsSupported() }
    val snapState = remember { mutableStateOf(ZenGrayscaleUiSnapshot()) }
    val dimWallState = remember { mutableStateOf(true) }
    val nightState = remember { mutableStateOf(false) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext) {
        snapState.value = withContext(Dispatchers.IO) { readZenGrayscaleSnapshot(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch(Dispatchers.IO) {
                    val refreshed = runCatching { readZenGrayscaleSnapshot(appContext) }.getOrNull()
                    if (refreshed != null) withContext(Dispatchers.Main) { snapState.value = refreshed }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(snapState.value.coreTimerArmed) {
        if (!snapState.value.coreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            val stillArmed = withContext(Dispatchers.IO) { WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext) }
            if (!stillArmed) {
                val refreshed = withContext(Dispatchers.IO) { readZenGrayscaleSnapshot(appContext) }
                snapState.value = refreshed
                break
            }
        }
    }

    val snap = snapState.value
    val grayscaleLockedOn = snap.grayscaleOn && snap.coreTimerArmed
    val zenLockedOn = snap.zenActive && snap.coreTimerArmed
    val anyLockedOn = grayscaleLockedOn || zenLockedOn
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

            // Toggle 1: Samsung Colour Correction Greyscale (Settings.Secure)
            ZenToggleRow(
                title = "GREYSCALE (Colour Correction)",
                subtitle = when {
                    grayscaleLockedOn -> "LOCKED ON · Colour correction guarded until Core Timer expires."
                    snap.grayscaleOn -> "Active via Settings.Secure daltonizer (mode 0)."
                    snap.coreTimerArmed -> "Core Timer active · toggle ON to lock Greyscale."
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
                            val res = ZenRuleManager.setGrayscaleEnabled(appContext, nextEnabled)
                            res to readZenGrayscaleSnapshot(appContext)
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

            // Toggle 2: Managed Zen DND Shield (alarms always allowed)
            ZenToggleRow(
                title = "ZEN DND SHIELD",
                subtitle = when {
                    !apiSupported -> "Requires Android 10 (API 29)+ for managed Zen rules."
                    zenLockedOn -> "LOCKED ON · Alarms allowed until Core Timer expires."
                    !snap.hasDndPerm -> ZenRuleManager.DND_ACCESS_NEEDED_MESSAGE
                    snap.zenActive -> "Active (alarms & emergency calls always allowed)."
                    else -> "Managed Zen rule with alarms always allowed."
                },
                checked = snap.zenActive,
                lockedOn = zenLockedOn,
                enabled = !busyState.value && apiSupported && !zenLockedOn,
                onToggle = { nextEnabled ->
                    busyState.value = true
                    feedbackState.value = null
                    val effects = ZenRulePolicyMath.resolveFallbackEffects(
                        spec = ZenEffectSpec(
                            grayscale = snap.grayscaleOn,
                            dimWallpaper = deviceEffectsSupported && dimWallState.value,
                            nightMode = deviceEffectsSupported && nightState.value
                        ),
                        deviceEffectsSupported = deviceEffectsSupported
                    )
                    val eval = ZenEvaluationResult(true, listOf("manual_zen_shield"), effects, ZenInterruptionTier.ALARMS_ONLY, null)
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val res = if (nextEnabled) {
                                ZenRuleManager.applyEvaluation(appContext, eval)
                            } else {
                                ZenRuleManager.clearManagedRule(appContext)
                            }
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

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (deviceEffectsSupported) {
                    ShieldChip("DIM WALL", dimWallState.value, accent, !busyState.value, Modifier.weight(1f)) { dimWallState.value = !dimWallState.value }
                    ShieldChip("NIGHT", nightState.value, accent, !busyState.value, Modifier.weight(1f)) { nightState.value = !nightState.value }
                }
                ShieldActionButton(if (busyState.value) "SYNCING..." else "SYNC", accent, !busyState.value, Modifier.weight(1.1f)) {
                    busyState.value = true
                    feedbackState.value = null
                    val effects = ZenRulePolicyMath.resolveFallbackEffects(
                        spec = ZenEffectSpec(
                            grayscale = snap.grayscaleOn,
                            dimWallpaper = deviceEffectsSupported && dimWallState.value,
                            nightMode = deviceEffectsSupported && nightState.value
                        ),
                        deviceEffectsSupported = deviceEffectsSupported
                    )
                    val eval = ZenEvaluationResult(true, listOf("manual_zen_shield"), effects, ZenInterruptionTier.ALARMS_ONLY, null)
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            val gsMsg = if (snap.grayscaleOn) {
                                val gs = ZenRuleManager.setGrayscaleEnabled(appContext, true)
                                if (!gs.success) gs.message else "Greyscale verified"
                            } else {
                                null
                            }
                            val zenRes = if (apiSupported) ZenRuleManager.applyEvaluation(appContext, eval) else null
                            val refreshed = readZenGrayscaleSnapshot(appContext)
                            val msg = when {
                                zenRes == null -> gsMsg ?: "Synced (Zen requires Android 10+)."
                                zenRes.success -> if (gsMsg != null) "$gsMsg · ${zenRes.message}" else zenRes.message
                                zenRes.status == ZenRuleStatus.PERMISSION_REQUIRED ->
                                    if (gsMsg != null) "$gsMsg · DND policy access needed." else zenRes.message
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
                    Box(
                        Modifier
                            .clip(ZenRowShape)
                            .background(TacticalTokens.AccentLocked.copy(alpha = 0.16f))
                            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), ZenRowShape)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text("LOCKED ON", color = TacticalTokens.AccentLocked, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                    }
                }
            }
            Text(subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}
