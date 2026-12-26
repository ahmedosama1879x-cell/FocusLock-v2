package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.BrowserDnsPolicyManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.ObservedPrivateDnsState
import com.focuslock.app.PrivateDnsManager
import com.focuslock.app.PrivateDnsPolicyState
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.PrivateDnsMode
import com.focuslock.app.domain.PrivateDnsPolicyMath
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DNS_HOST_PRESETS = listOf(
    "AdGuard" to BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY,
    "Cloudflare" to BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY,
    "CleanBrowsing" to "family-filter-dns.cleanbrowsing.org"
)
private val PrivateDnsShape = RoundedCornerShape(TacticalTokens.CardRadius)

private data class PrivateDnsCardSnapshot(
    val policy: PrivateDnsPolicyState = PrivateDnsPolicyState(PrivateDnsMode.OPPORTUNISTIC, null, null),
    val observed: ObservedPrivateDnsState = ObservedPrivateDnsState(PrivateDnsMode.OFF, null, false),
    val cardLockArmed: Boolean = false,
    val coreTimerArmed: Boolean = false,
    val selectedDurationMs: Long = CooldownManager.DURATION_30S_MS
)

private fun readPrivateDnsSnapshot(appContext: Context): PrivateDnsCardSnapshot {
    val policy = PrivateDnsManager.getDesiredPolicy(appContext)
    val observed = PrivateDnsManager.readObservedState(appContext)
    val cardArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD)
    val coreArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
    val rawDuration = if (cardArmed) {
        CooldownManager.getArmedDurationMs(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD)
    } else {
        CooldownManager.getPreferredDurationMs(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD)
    }
    return PrivateDnsCardSnapshot(
        policy = policy,
        observed = observed,
        cardLockArmed = cardArmed,
        coreTimerArmed = coreArmed,
        selectedDurationMs = rawDuration.coerceIn(1L, PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS)
    )
}

/**
 * Private DNS (DoT) Tactical HUD card unified onto `ShieldCardTimerBar` (`LockFeatureCard` UX):
 * flipping Switch ON (or tapping APPLY) enforces strict DoT and locks with the selected duration;
 * flipping Switch OFF while locked triggers the inline unlock cooldown panel.
 */
@Composable
internal fun PrivateDnsDotCard(
    appContext: Context,
    isDeviceOwner: Boolean,
    onPrivateDnsHostApplied: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val snapState = remember { mutableStateOf(PrivateDnsCardSnapshot()) }
    val hostInputState = remember { mutableStateOf(BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY) }
    val nowMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val refreshTick = remember { mutableStateOf(0) }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshSnapshot() {
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching { readPrivateDnsSnapshot(appContext) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                val now = System.currentTimeMillis()
                snapState.value = loaded
                nowMsState.longValue = now
                if (loaded.cardLockArmed || (loaded.policy.lockUntilMillis != null && loaded.policy.lockUntilMillis > now)) {
                    (loaded.policy.desiredHost ?: loaded.observed.host)?.let { hostInputState.value = it }
                }
            }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner) {
        val loaded = withContext(Dispatchers.IO) { readPrivateDnsSnapshot(appContext) }
        snapState.value = loaded
        nowMsState.longValue = System.currentTimeMillis()
        (loaded.policy.desiredHost ?: loaded.observed.host)?.let { hostInputState.value = it }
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

    val lockUntil = snapState.value.policy.lockUntilMillis
    LaunchedEffect(lockUntil) {
        if (lockUntil == null) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            nowMsState.longValue = now
            if (now >= lockUntil) {
                snapState.value = withContext(Dispatchers.IO) { readPrivateDnsSnapshot(appContext) }
                break
            }
            delay(1_000L)
        }
    }

    val snap = snapState.value
    val effectiveDo = isDeviceOwner && snap.observed.isDeviceOwner
    val remainingMs = lockUntil?.let { (it - nowMsState.longValue).coerceAtLeast(0L) } ?: 0L
    val isStrict = snap.policy.desiredMode == PrivateDnsMode.STRICT_HOST || snap.observed.mode == PrivateDnsMode.STRICT_HOST
    val isCardOrCoreLocked = ShieldCardLockMath.isEffectivelyLocked(snap.cardLockArmed, snap.coreTimerArmed)
    val isLockedBounded = effectiveDo && ((remainingMs > 0L && isStrict) || snap.cardLockArmed || (isStrict && isCardOrCoreLocked))
    val mood = when {
        !effectiveDo -> HudMood.RESET
        isLockedBounded -> HudMood.LOCKED
        isStrict -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !effectiveDo -> "NOT DEVICE OWNER"
        isLockedBounded -> "LOCKED · BOUNDED"
        isStrict -> "STRICT"
        else -> "OPPORTUNISTIC"
    }

    fun applyStrictAndArm() {
        val host = hostInputState.value.trim()
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                val dur = CooldownManager.getPreferredDurationMs(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD)
                    .coerceIn(1L, PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS)
                val res = PrivateDnsManager.applyStrictHost(appContext, host, dur)
                if (res.success) {
                    armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD)
                }
                res to readPrivateDnsSnapshot(appContext)
            }
            withContext(Dispatchers.Main) {
                busyState.value = false
                refreshTick.value += 1
                outcome.onSuccess { (r, refreshed) ->
                    snapState.value = refreshed
                    nowMsState.longValue = System.currentTimeMillis()
                    feedbackState.value = r.message to !r.success
                    if (r.success) (refreshed.policy.desiredHost ?: host).takeIf { it.isNotBlank() }?.let(onPrivateDnsHostApplied)
                }.onFailure { err ->
                    feedbackState.value = (err.localizedMessage ?: "Private DNS apply failed.") to true
                }
            }
        }
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isLockedBounded) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("PRIVATE DNS (DoT)", badge, accent, lockedIcon = isLockedBounded, badgeColor = if (isLockedBounded) TacticalTokens.AccentLocked else accent)
            Row(
                Modifier.fillMaxWidth().clip(PrivateDnsShape).background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PrivateDnsShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        snap.observed.host ?: if (effectiveDo) "Opportunistic / Auto" else "Device Owner inactive",
                        color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (isLockedBounded) "Toggle OFF to start unlock cooldown (upward-only, max 30d)."
                        else "Strict DoT host with bounded lock (30s–7d, upward-only).",
                        color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2
                    )
                }
                Switch(
                    checked = isStrict || snap.cardLockArmed,
                    enabled = effectiveDo && !busyState.value,
                    onCheckedChange = { nextEnabled ->
                        if (nextEnabled) {
                            applyStrictAndArm()
                        } else {
                            busyState.value = true
                            feedbackState.value = null
                            scope.launch(Dispatchers.IO) {
                                val outcome = runCatching {
                                    val msgPair = requestShieldCardUnlockOnIo(
                                        appContext = appContext,
                                        lockKey = CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD,
                                        isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
                                        label = "Private DNS"
                                    ) {
                                        val res = PrivateDnsManager.clearToOpportunistic(appContext, forceEmergencyClear = true)
                                        res.message to !res.success
                                    }
                                    msgPair to readPrivateDnsSnapshot(appContext)
                                }
                                withContext(Dispatchers.Main) {
                                    busyState.value = false
                                    refreshTick.value += 1
                                    outcome.onSuccess { (msgPair, refreshed) ->
                                        snapState.value = refreshed
                                        nowMsState.longValue = System.currentTimeMillis()
                                        feedbackState.value = msgPair
                                    }.onFailure { err ->
                                        feedbackState.value = (err.localizedMessage ?: "Private DNS unlock failed.") to true
                                    }
                                }
                            }
                        }
                    }
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DNS_HOST_PRESETS.forEach { (label, host) ->
                    ShieldChip(
                        label = label,
                        selected = hostInputState.value.trim().equals(host, ignoreCase = true),
                        accent = accent,
                        enabled = !busyState.value && !isLockedBounded,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (!isLockedBounded) { hostInputState.value = host; feedbackState.value = null }
                    }
                }
            }

            OutlinedTextField(
                value = hostInputState.value,
                onValueChange = { if (!isLockedBounded) { hostInputState.value = it; feedbackState.value = null } },
                singleLine = true,
                readOnly = isLockedBounded,
                enabled = !busyState.value && !isLockedBounded,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TacticalTokens.TextPrimary),
                placeholder = { Text("family.adguard-dns.com", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShieldActionButton(if (busyState.value) "WORKING..." else "APPLY", accent, !busyState.value && effectiveDo && !isLockedBounded, Modifier.weight(1f)) {
                    if (!isLockedBounded) applyStrictAndArm()
                }
                ShieldActionButton(if (busyState.value) "WORKING..." else "RECONCILE", LocalTacticalPalette.current.accent, !busyState.value && effectiveDo, Modifier.weight(1f)) {
                    busyState.value = true
                    feedbackState.value = null
                    scope.launch(Dispatchers.IO) {
                        val outcome = runCatching {
                            PrivateDnsManager.reconcile(appContext) to readPrivateDnsSnapshot(appContext)
                        }
                        withContext(Dispatchers.Main) {
                            busyState.value = false
                            outcome.onSuccess { (r, refreshed) ->
                                snapState.value = refreshed
                                nowMsState.longValue = System.currentTimeMillis()
                                feedbackState.value = (if (r.tamperDetected) "TAMPER DRIFT REAPPLIED: ${r.message}" else r.message) to (!r.success || r.tamperDetected)
                                if (r.success) (refreshed.policy.desiredHost ?: refreshed.observed.host)?.takeIf { it.isNotBlank() }?.let(onPrivateDnsHostApplied)
                            }.onFailure { err ->
                                feedbackState.value = (err.localizedMessage ?: "Private DNS reconcile failed.") to true
                            }
                        }
                    }
                }
            }

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_PRIVATE_DNS_CARD,
                labelPrefix = "PRIVATE DNS",
                isFeatureArmed = isStrict,
                enabled = effectiveDo && !busyState.value,
                refreshSignal = refreshTick.value,
                onRatchetExtended = { extendedMs ->
                    val host = (snap.policy.desiredHost ?: snap.observed.host ?: hostInputState.value).trim()
                    if (host.isNotBlank()) {
                        runCatching { PrivateDnsManager.extendStrictHostLock(appContext, host, extendedMs.coerceIn(1L, PrivateDnsPolicyMath.MAX_LOCK_DURATION_MILLIS)) }
                    }
                },
                onConfirmUnlock = {
                    val res = PrivateDnsManager.clearToOpportunistic(appContext, forceEmergencyClear = true)
                    res.message to !res.success
                },
                onStateChanged = { refreshSnapshot() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}
