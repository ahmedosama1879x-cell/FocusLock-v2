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
import com.focuslock.app.BrowserDnsMutationResult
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
 * Per-card CooldownManager + Core Timer OR-gated Custom URL Blocklist card:
 * - Turning OFF preset or removing entries is blocked while EITHER card timer OR Core Timer is armed.
 * - Adding new rules or turning ON preset is always allowed (upward-only tighten).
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

    fun runPolicyWrite(fallbackErr: String, clearInputOnSuccess: Boolean = false, action: () -> BrowserDnsMutationResult) {
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching { action() to BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }
            withContext(Dispatchers.Main) {
                busyState.value = false
                outcome.onSuccess { (res, refreshed) ->
                    state.value = refreshed
                    if (clearInputOnSuccess && res.success) inputState.value = ""
                    feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Updated.") to !res.success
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
            ShieldCardHeader(
                title = "CHROME URL BLOCKLIST",
                badge = badge,
                accent = accent,
                lockedIcon = anyLocked,
                badgeColor = if (anyLocked) TacticalTokens.AccentLocked else accent
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(UrlRowShape)
                    .background(TacticalTokens.BgElevated)
                    .border(
                        TacticalTokens.BorderWidth,
                        if (isPresetLockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
                        UrlRowShape
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "ADULT-GAME HUBS PRESET",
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
                        text = if (isPresetLockedOn) {
                            "LOCKED ON (${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} domains) · $lockReason."
                        } else {
                            "Blocks ${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} hubs (itch.io, f95zone, nutaku, vndb, etc.)."
                        },
                        color = TacticalTokens.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = current.adultGameHubsEnabled,
                    enabled = isDeviceOwner && !busyState.value && !isPresetLockedOn,
                    onCheckedChange = { nextEnabled ->
                        runPolicyWrite("Preset update failed.") {
                            BrowserDnsPolicyManager.setAdultGameHubsPreset(appContext, nextEnabled)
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
                ShieldActionButton(
                    label = if (busyState.value) "..." else "ADD",
                    accent = accent,
                    enabled = isDeviceOwner && !busyState.value && inputState.value.isNotBlank(),
                    modifier = Modifier
                ) {
                    val raw = inputState.value
                    val check = UrlBlocklistMath.normalizeAndValidateEntry(raw)
                    if (!check.valid) {
                        feedbackState.value = (check.errorMessage ?: "Invalid URL pattern.") to true
                        return@ShieldActionButton
                    }
                    runPolicyWrite("Failed to add URL rule.", clearInputOnSuccess = true) {
                        BrowserDnsPolicyManager.addCustomUrlBlocklistEntry(appContext, raw)
                    }
                }
            }

            if (current.customEntries.isEmpty()) {
                Text(
                    text = if (isLocked) {
                        "No custom rules yet. Adding rules is always allowed; removals lock ($lockReason)."
                    } else {
                        "No custom rules yet. Merges safely with History Accountability URL rules."
                    },
                    color = TacticalTokens.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    current.customEntries.forEach { entry ->
                        CustomUrlEntryRow(
                            entry = entry,
                            locked = isLocked,
                            enabled = isDeviceOwner && !busyState.value && !isLocked,
                            onRemove = {
                                if (!ShieldCardLockMath.canRemoveUrlRule(current.isCardLockArmed, current.isCoreTimerArmed)) {
                                    feedbackState.value = "Removals are LOCKED ($lockReason)." to true
                                    return@CustomUrlEntryRow
                                }
                                runPolicyWrite("Failed to remove URL rule.") {
                                    BrowserDnsPolicyManager.removeCustomUrlBlocklistEntry(appContext, entry)
                                }
                            }
                        )
                    }
                }
            }

            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_URL_BLOCKLIST,
                accent = accent,
                enabled = isDeviceOwner && !busyState.value,
                refreshSignal = refreshTick.value,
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
        Text(
            text = entry,
            color = TacticalTokens.TextPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        if (locked) {
            UrlLockTag("LOCKED")
        } else {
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
                Text("×", color = if (enabled) TacticalTokens.AccentLocked else TacticalTokens.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun UrlLockTag(label: String) {
    Box(
        modifier = Modifier
            .clip(UrlRowShape)
            .background(TacticalTokens.AccentLocked.copy(alpha = 0.16f))
            .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), UrlRowShape)
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(label, color = TacticalTokens.AccentLocked, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}
