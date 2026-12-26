package com.focuslock.app.ui

import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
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
import com.focuslock.app.CustomUrlBlocklistState
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.UrlBlocklistMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val UrlRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Custom URL Blocklist card matching `LockFeatureCard` UX:
 * turning Adult-Game Hubs ON (or adding a rule) arms the selected timer immediately;
 * flipping Switch OFF while locked triggers the inline unlock cooldown flow.
 */
@Composable
internal fun CustomUrlBlocklistCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(CustomUrlBlocklistState()) }
    val refreshTick = remember { mutableStateOf(0) }
    val inputState = remember { mutableStateOf("") }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun refreshState() {
        scope.launch(Dispatchers.IO) {
            val refreshed = runCatching { BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }.getOrNull()
            if (refreshed != null) withContext(Dispatchers.Main) { state.value = refreshed }
        }
    }

    fun runAction(fallbackErr: String, clearInputOnSuccess: Boolean = false, block: () -> Pair<String, Boolean>) {
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching { block() to BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }
            withContext(Dispatchers.Main) {
                busyState.value = false
                refreshTick.value += 1
                outcome.onSuccess { (msgPair, refreshed) ->
                    state.value = refreshed
                    if (clearInputOnSuccess && !msgPair.second) inputState.value = ""
                    feedbackState.value = msgPair
                }.onFailure { err ->
                    feedbackState.value = (err.localizedMessage ?: fallbackErr) to true
                }
            }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner) {
        state.value = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick.value += 1
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.value.isCoreTimerArmed) {
        if (!state.value.isCoreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            if (!withContext(Dispatchers.IO) { WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext) }) {
                state.value = withContext(Dispatchers.IO) { BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }
                break
            }
        }
    }

    val current = state.value
    val isLocked = current.isEffectivelyLocked
    val lockReason = ShieldCardLockMath.lockReasonLabel(current.isCardLockArmed, current.isCoreTimerArmed)
    val isPresetLockedOn = isDeviceOwner && current.isPresetLockedOn
    val anyActive = isDeviceOwner && (current.adultGameHubsEnabled || current.customEntries.isNotEmpty())
    val anyLocked = (anyActive && isLocked) || current.isCardLockArmed
    val mood = when {
        !isDeviceOwner -> HudMood.RESET
        anyLocked -> HudMood.LOCKED
        anyActive -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !isDeviceOwner -> "NOT DEVICE OWNER"
        anyLocked -> "LOCKED · ${current.effectiveRuleCount}"
        anyActive -> "${current.effectiveRuleCount} RULES"
        else -> "READY"
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (anyLocked) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("CHROME URL BLOCKLIST", badge, accent, lockedIcon = anyLocked, badgeColor = if (anyLocked) TacticalTokens.AccentLocked else accent)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(UrlRowShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, if (isPresetLockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, UrlRowShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "ADULT-GAME HUBS PRESET",
                            color = if (isPresetLockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isPresetLockedOn) UrlLockTag("LOCKED ON")
                    }
                    Text(
                        if (isPresetLockedOn) "Toggle OFF to start unlock cooldown ($lockReason)."
                        else "Blocks ${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} hubs (itch.io, f95zone, nutaku, vndb, etc.).",
                        color = TacticalTokens.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = current.adultGameHubsEnabled,
                    enabled = isDeviceOwner && !busyState.value,
                    onCheckedChange = { nextEnabled ->
                        runAction("Preset update failed.") {
                            if (nextEnabled) {
                                val res = BrowserDnsPolicyManager.setAdultGameHubsPreset(appContext, true)
                                if (res.success) {
                                    val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_URL_BLOCKLIST)
                                    "Adult-Game Hubs locked (${CooldownManager.formatDurationShort(dur)})." to false
                                } else (res.errorMessage ?: "Preset update failed.") to true
                            } else {
                                requestShieldCardUnlockOnIo(
                                    appContext, CooldownManager.LOCK_KEY_URL_BLOCKLIST,
                                    WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext), "URL Blocklist"
                                ) {
                                    val res = BrowserDnsPolicyManager.setAdultGameHubsPreset(appContext, false)
                                    (res.errorMessage ?: res.noticeMessage ?: "Adult-Game Hubs disabled.") to !res.success
                                }
                            }
                        }
                    }
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = inputState.value,
                    onValueChange = { inputState.value = it; feedbackState.value = null },
                    singleLine = true,
                    enabled = isDeviceOwner && !busyState.value,
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TacticalTokens.TextPrimary),
                    placeholder = { Text("domain.com or google.com/search*term*", fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
                ShieldActionButton(if (busyState.value) "..." else "ADD", accent, isDeviceOwner && !busyState.value && inputState.value.isNotBlank(), Modifier) {
                    val raw = inputState.value
                    val check = UrlBlocklistMath.normalizeAndValidateEntry(raw)
                    if (!check.valid) { feedbackState.value = (check.errorMessage ?: "Invalid URL pattern.") to true; return@ShieldActionButton }
                    runAction("Failed to add URL rule.", clearInputOnSuccess = true) {
                        val res = BrowserDnsPolicyManager.addCustomUrlBlocklistEntry(appContext, raw)
                        if (res.success && !WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_URL_BLOCKLIST)) {
                            armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_URL_BLOCKLIST)
                        }
                        (res.errorMessage ?: res.noticeMessage ?: "URL rule added.") to !res.success
                    }
                }
            }

            if (current.customEntries.isEmpty()) {
                Text(
                    if (isLocked) "No custom rules yet. Adding rules is always allowed; removals lock ($lockReason)."
                    else "No custom rules yet. Merges safely with History Accountability URL rules.",
                    color = TacticalTokens.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    current.customEntries.forEach { entry ->
                        CustomUrlEntryRow(entry, isLocked, isDeviceOwner && !busyState.value) {
                            if (!ShieldCardLockMath.canRemoveUrlRule(current.isCardLockArmed, current.isCoreTimerArmed)) {
                                runAction("Failed to start unlock cooldown.") {
                                    requestShieldCardUnlockOnIo(
                                        appContext, CooldownManager.LOCK_KEY_URL_BLOCKLIST,
                                        WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext), "URL Blocklist"
                                    ) {
                                        val res = BrowserDnsPolicyManager.removeCustomUrlBlocklistEntry(appContext, entry)
                                        (res.errorMessage ?: res.noticeMessage ?: "Rule removed.") to !res.success
                                    }
                                }
                            } else {
                                runAction("Failed to remove URL rule.") {
                                    val res = BrowserDnsPolicyManager.removeCustomUrlBlocklistEntry(appContext, entry)
                                    (res.errorMessage ?: res.noticeMessage ?: "Rule removed.") to !res.success
                                }
                            }
                        }
                    }
                }
            }

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_URL_BLOCKLIST,
                labelPrefix = "URL BLOCKLIST",
                isFeatureArmed = anyActive,
                enabled = isDeviceOwner && !busyState.value,
                refreshSignal = refreshTick.value,
                onConfirmUnlock = {
                    val res = if (current.adultGameHubsEnabled) BrowserDnsPolicyManager.setAdultGameHubsPreset(appContext, false) else null
                    (res?.let { it.errorMessage ?: it.noticeMessage } ?: "URL Blocklist timer unlocked.") to (res != null && !res.success)
                },
                onStateChanged = { refreshState() }
            )
            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun CustomUrlEntryRow(entry: String, locked: Boolean, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UrlRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, UrlRowShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(entry, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Box(
            modifier = Modifier
                .heightIn(min = 28.dp)
                .clip(UrlRowShape)
                .background(TacticalTokens.AccentLocked.copy(alpha = 0.14f))
                .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), UrlRowShape)
                .clickable(enabled = enabled, onClick = onRemove)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(if (locked) "LOCKED" else "×", color = if (enabled) TacticalTokens.AccentLocked else TacticalTokens.TextMuted, fontSize = if (locked) 8.sp else 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun UrlLockTag(label: String) {
    Box(Modifier.clip(UrlRowShape).background(TacticalTokens.AccentLocked.copy(alpha = 0.16f)).border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), UrlRowShape).padding(horizontal = 5.dp, vertical = 2.dp)) {
        Text(label, color = TacticalTokens.AccentLocked, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}
