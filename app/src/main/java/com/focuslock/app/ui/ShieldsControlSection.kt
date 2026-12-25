package com.focuslock.app.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.BrowserDnsPolicyManager
import com.focuslock.app.ObservedPrivateDnsState
import com.focuslock.app.PrivateDnsManager
import com.focuslock.app.PrivateDnsPolicyState
import com.focuslock.app.ZenRuleManager
import com.focuslock.app.ZenRuleStatus
import com.focuslock.app.domain.PrivateDnsMode
import com.focuslock.app.domain.PrivateDnsPolicyMath
import com.focuslock.app.domain.ZenEffectSpec
import com.focuslock.app.domain.ZenEvaluationResult
import com.focuslock.app.domain.ZenInterruptionTier
import com.focuslock.app.domain.ZenRulePolicyMath
import com.focuslock.app.ui.components.PixelBoltSprite
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DNS_LOCK_CHIPS = listOf("15m" to 900_000L, "1h" to 3_600_000L, "24h" to 86_400_000L, "7d" to 604_800_000L)
private val DNS_HOST_PRESETS = listOf(
    "AdGuard" to BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY,
    "Cloudflare" to BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY,
    "CleanBrowsing" to "family-filter-dns.cleanbrowsing.org"
)
private val ShieldShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Tactical Pixel HUD Shields stack: Private DNS DoT (bounded <= 30d, zero FOREVER),
 * Chrome History Accountability Lock, and API 35 Zen & Grayscale controls.
 */
@Composable
fun ShieldsControlSection(context: Context, isDeviceOwner: Boolean, onPrivateDnsHostApplied: (String) -> Unit = {}, modifier: Modifier = Modifier) {
    val appContext = remember(context) { context.applicationContext }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PrivateDnsDotCard(appContext = appContext, isDeviceOwner = isDeviceOwner, onPrivateDnsHostApplied = onPrivateDnsHostApplied)
        HistoryAccountabilityCard(appContext = appContext, isDeviceOwner = isDeviceOwner)
        ZenGrayscaleCard(appContext = appContext)
    }
}

@Composable
private fun PrivateDnsDotCard(appContext: Context, isDeviceOwner: Boolean, onPrivateDnsHostApplied: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val policyState = remember { mutableStateOf(PrivateDnsPolicyState(PrivateDnsMode.OPPORTUNISTIC, null, null)) }
    val observedState = remember { mutableStateOf(ObservedPrivateDnsState(PrivateDnsMode.OFF, null, isDeviceOwner)) }
    val hostInputState = remember { mutableStateOf(BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY) }
    val selectedDurationState = remember { mutableLongStateOf(clampDnsDuration(3_600_000L)) }
    val nowMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, isDeviceOwner) {
        val (p, o) = withContext(Dispatchers.IO) { PrivateDnsManager.getDesiredPolicy(appContext) to PrivateDnsManager.readObservedState(appContext) }
        policyState.value = p; observedState.value = o; nowMsState.longValue = System.currentTimeMillis()
        (p.desiredHost ?: o.host)?.let { hostInputState.value = it }
    }
    val lockUntil = policyState.value.lockUntilMillis
    LaunchedEffect(lockUntil) {
        if (lockUntil == null) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis(); nowMsState.longValue = now
            if (now >= lockUntil) {
                val (p, o) = withContext(Dispatchers.IO) { PrivateDnsManager.getDesiredPolicy(appContext) to PrivateDnsManager.readObservedState(appContext) }
                policyState.value = p; observedState.value = o; break
            }
            delay(1_000L)
        }
    }

    val effectiveDo = isDeviceOwner && observedState.value.isDeviceOwner
    val remainingMs = lockUntil?.let { (it - nowMsState.longValue).coerceAtLeast(0L) } ?: 0L
    val isLockedBounded = effectiveDo && remainingMs > 0L && (policyState.value.desiredMode == PrivateDnsMode.STRICT_HOST || observedState.value.mode == PrivateDnsMode.STRICT_HOST)
    val mood = when { !effectiveDo -> HudMood.RESET; isLockedBounded -> HudMood.LOCKED; observedState.value.mode == PrivateDnsMode.STRICT_HOST -> HudMood.FOCUS; else -> HudMood.READY }
    val accent = com.focuslock.app.ui.theme.LocalTacticalPalette.current.accentFor(mood)
    val badge = when { !effectiveDo -> "NOT DEVICE OWNER"; isLockedBounded -> "LOCKED · BOUNDED"; observedState.value.mode == PrivateDnsMode.STRICT_HOST -> "STRICT"; else -> "OPPORTUNISTIC" }

    TacticalCard(mood = mood, containerColor = TacticalTokens.BgSurface, borderColor = if (isLockedBounded) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, contentPadding = PaddingValues(TacticalTokens.CardPadding)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("PRIVATE DNS (DoT)", badge, accent, lockedIcon = isLockedBounded)
            Column(Modifier.fillMaxWidth().clip(ShieldShape).background(TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, ShieldShape).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(observedState.value.host ?: if (effectiveDo) "Opportunistic / Auto" else "Device Owner inactive", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (isLockedBounded) Text(formatBoundedRemaining(remainingMs), color = TacticalTokens.AccentLocked, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                }
                Text(if (isLockedBounded) "Bounded lock active (max 30d). No early cancel." else "Strict DoT host with bounded lock (max 30d, no forever lock).", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DNS_HOST_PRESETS.forEach { (label, host) -> ShieldChip(label, hostInputState.value.trim().equals(host, true), accent, !busyState.value, Modifier.weight(1f)) { hostInputState.value = host; feedbackState.value = null } }
            }
            OutlinedTextField(
                value = hostInputState.value, onValueChange = { hostInputState.value = it; feedbackState.value = null },
                singleLine = true, enabled = !busyState.value, modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TacticalTokens.TextPrimary),
                placeholder = { Text("dns.adguard-dns.com", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DNS_LOCK_CHIPS.forEach { (label, ms) ->
                    val clamped = clampDnsDuration(ms)
                    ShieldChip(label, selectedDurationState.longValue == clamped, accent, !busyState.value, Modifier.weight(1f)) { selectedDurationState.longValue = clamped; feedbackState.value = null }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShieldActionButton(if (busyState.value) "WORKING..." else "APPLY", accent, !busyState.value && effectiveDo, Modifier.weight(1f)) {
                    val host = hostInputState.value.trim(); val dur = clampDnsDuration(selectedDurationState.longValue)
                    busyState.value = true; feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching { Triple(PrivateDnsManager.applyStrictHost(appContext, host, dur), PrivateDnsManager.getDesiredPolicy(appContext), PrivateDnsManager.readObservedState(appContext)) }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (r, p, o) ->
                                policyState.value = p; observedState.value = o; nowMsState.longValue = System.currentTimeMillis(); feedbackState.value = r.message to !r.success
                                if (r.success) (p.desiredHost ?: host).takeIf { it.isNotBlank() }?.let(onPrivateDnsHostApplied)
                            }.onFailure { err -> feedbackState.value = (err.localizedMessage ?: "Private DNS apply failed.") to true }
                        }
                    }
                }
                ShieldActionButton(if (busyState.value) "WORKING..." else "RECONCILE", com.focuslock.app.ui.theme.LocalTacticalPalette.current.accent, !busyState.value && effectiveDo, Modifier.weight(1f)) {
                    busyState.value = true; feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching { Triple(PrivateDnsManager.reconcile(appContext), PrivateDnsManager.getDesiredPolicy(appContext), PrivateDnsManager.readObservedState(appContext)) }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (r, p, o) ->
                                policyState.value = p; observedState.value = o; nowMsState.longValue = System.currentTimeMillis()
                                feedbackState.value = (if (r.tamperDetected) "TAMPER DRIFT REAPPLIED: ${r.message}" else r.message) to (!r.success || r.tamperDetected)
                                if (r.success) (p.desiredHost ?: o.host)?.takeIf { it.isNotBlank() }?.let(onPrivateDnsHostApplied)
                            }.onFailure { err -> feedbackState.value = (err.localizedMessage ?: "Private DNS reconcile failed.") to true }
                        }
                    }
                }
            }
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun HistoryAccountabilityCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lockedState = remember { mutableStateOf(false) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, isDeviceOwner) {
        lockedState.value = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.isHistoryAccountabilityLockActive(appContext) }
    }

    val isLocked = isDeviceOwner && lockedState.value
    val mood = when { !isDeviceOwner -> HudMood.RESET; isLocked -> HudMood.LOCKED; else -> HudMood.FOCUS }
    val accent = com.focuslock.app.ui.theme.LocalTacticalPalette.current.accentFor(mood)

    TacticalCard(mood = mood, containerColor = TacticalTokens.BgSurface, borderColor = if (isLocked) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, contentPadding = PaddingValues(TacticalTokens.CardPadding)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("HISTORY ACCOUNTABILITY", when { !isDeviceOwner -> "NOT DEVICE OWNER"; isLocked -> "LOCKED"; else -> "UNLOCKED" }, accent, lockedIcon = isLocked)
            if (isLocked) {
                Box(Modifier.fillMaxWidth().clip(ShieldShape).background(accent.copy(alpha = 0.14f)).border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), ShieldShape).padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Text("HISTORY LOCKED · ACTIVITY PAGES BLOCKED", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2)
                }
            }
            Text("Chrome: Save ON · Delete/Incognito/Guest OFF · Blocks myactivity (accounts safe).", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 3)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShieldActionButton(when { busyState.value -> "APPLYING..."; isLocked -> "RE-VERIFY LOCK"; else -> "APPLY HISTORY LOCK" }, accent, !busyState.value && isDeviceOwner, Modifier.weight(1f)) {
                    busyState.value = true; feedbackState.value = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.applyHistoryAccountabilityLock(appContext) }
                        busyState.value = false; lockedState.value = res.isArmed
                        feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Updated.") to !res.success
                    }
                }
                if (isLocked) {
                    ShieldActionButton("CLEAR", TacticalTokens.TextSecondary, !busyState.value && isDeviceOwner, Modifier.weight(0.55f)) {
                        busyState.value = true; feedbackState.value = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.setHistoryAccountabilityLock(appContext, false) }
                            busyState.value = false; lockedState.value = res.isArmed
                            feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Cleared.") to !res.success
                        }
                    }
                }
            }
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun ZenGrayscaleCard(appContext: Context) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val apiSupported = remember { ZenRuleManager.isApiSupported() }
    val hasPermState = remember { mutableStateOf(ZenRuleManager.hasNotificationPolicyAccess(appContext)) }
    val activeState = remember { mutableStateOf(false) }
    val grayscaleState = remember { mutableStateOf(true) }
    val dimWallState = remember { mutableStateOf(true) }
    val nightState = remember { mutableStateOf(false) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext) {
        val (perm, id) = withContext(Dispatchers.IO) { ZenRuleManager.hasNotificationPolicyAccess(appContext) to ZenRuleManager.getManagedRuleId(appContext) }
        hasPermState.value = perm; activeState.value = id != null
    }
    DisposableEffect(lifecycleOwner, appContext) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) hasPermState.value = ZenRuleManager.hasNotificationPolicyAccess(appContext) }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val hasPerm = hasPermState.value
    val mood = when { !apiSupported || !hasPerm -> HudMood.RESET; activeState.value -> HudMood.LOCKED; else -> HudMood.READY }
    val accent = TacticalTokens.accentFor(mood)

    TacticalCard(mood = mood, containerColor = TacticalTokens.BgSurface, borderColor = if (activeState.value) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, contentPadding = PaddingValues(TacticalTokens.CardPadding)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("ZEN & GRAYSCALE", "ALARMS ALLOWED", accent, boltIcon = true, badgeColor = TacticalTokens.AccentReady)
            if (!apiSupported) {
                Text("Requires Android 15 (API 35)+ for ZenDeviceEffects.", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            } else if (!hasPerm) {
                Text("Notification Policy (DND) access is required to sync grayscale and Zen effects.", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                ShieldActionButton("GRANT DND POLICY ACCESS", TacticalTokens.AccentReset, true, Modifier.fillMaxWidth()) {
                    runCatching { appContext.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { err -> feedbackState.value = (err.localizedMessage ?: "Unable to open DND settings.") to true }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShieldChip("GRAYSCALE", grayscaleState.value, accent, !busyState.value, Modifier.weight(1f)) { grayscaleState.value = !grayscaleState.value }
                    ShieldChip("DIM WALL", dimWallState.value, accent, !busyState.value, Modifier.weight(1f)) { dimWallState.value = !dimWallState.value }
                    ShieldChip("NIGHT", nightState.value, accent, !busyState.value, Modifier.weight(1f)) { nightState.value = !nightState.value }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShieldActionButton(if (busyState.value) "SYNCING..." else "SYNC", accent, !busyState.value, Modifier.weight(1f)) {
                        val effects = ZenRulePolicyMath.normalizeEffects(ZenEffectSpec(grayscale = grayscaleState.value, dimWallpaper = dimWallState.value, nightMode = nightState.value))
                        val eval = ZenEvaluationResult(true, listOf("manual_zen_shield"), effects, ZenInterruptionTier.ALARMS_ONLY, null)
                        busyState.value = true; feedbackState.value = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { ZenRuleManager.applyEvaluation(appContext, eval) }
                            busyState.value = false
                            if (res.status == ZenRuleStatus.PERMISSION_REQUIRED) hasPermState.value = false
                            activeState.value = res.success && res.isActive; feedbackState.value = res.message to !res.success
                        }
                    }
                    ShieldActionButton("CLEAR", TacticalTokens.TextSecondary, !busyState.value, Modifier.weight(1f)) {
                        busyState.value = true; feedbackState.value = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { ZenRuleManager.clearManagedRule(appContext) }
                            busyState.value = false
                            if (res.status == ZenRuleStatus.PERMISSION_REQUIRED) hasPermState.value = false
                            if (res.success) activeState.value = false; feedbackState.value = res.message to !res.success
                        }
                    }
                }
            }
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun ShieldCardHeader(title: String, badge: String, accent: Color, lockedIcon: Boolean = false, boltIcon: Boolean = false, badgeColor: Color = accent) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(TacticalTokens.CompactGap), Alignment.CenterVertically) {
            when { boltIcon -> PixelBoltSprite(accent, Modifier.size(16.dp)); lockedIcon -> PixelLockSprite(accent, Modifier.size(16.dp)); else -> PixelShieldSprite(accent, Modifier.size(16.dp)) }
            Text(title, color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.padding(start = 6.dp).clip(ShieldShape).background(badgeColor.copy(alpha = 0.14f)).border(TacticalTokens.BorderWidth, badgeColor.copy(alpha = 0.6f), ShieldShape).padding(horizontal = 6.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
            Text(badge, color = badgeColor, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun ShieldChip(label: String, selected: Boolean, accent: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = TacticalTokens.MinTouchTarget).clip(ShieldShape).background(if (selected) accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, if (selected) accent else TacticalTokens.BorderHairline, ShieldShape).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) accent else TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ShieldActionButton(label: String, accent: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = TacticalTokens.MinTouchTarget).clip(ShieldShape).background(if (enabled) accent.copy(alpha = 0.18f) else TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, if (enabled) accent else TacticalTokens.BorderHairline, ShieldShape).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (enabled) accent else TacticalTokens.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ShieldFeedbackLine(feedback: Pair<String, Boolean>?) {
    feedback?.let { (msg, isErr) -> Text(msg, color = if (isErr) TacticalTokens.AccentLocked else TacticalTokens.AccentReady, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

private fun clampDnsDuration(durationMs: Long): Long = durationMs.coerceIn(1L, PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS)

private fun formatBoundedRemaining(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    val days = totalSec / 86_400L; val hours = (totalSec % 86_400L) / 3_600L; val mins = (totalSec % 3_600L) / 60L; val secs = totalSec % 60L
    return when {
        days > 0L -> String.format(Locale.US, "%dd %02dh %02dm", days, hours, mins)
        hours > 0L -> String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)
        else -> String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
