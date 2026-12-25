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
import androidx.compose.ui.graphics.Color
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
import com.focuslock.app.CustomUrlBlocklistState
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.UrlBlocklistMath
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val UrlBlocklistShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Core-Timer-locked Custom URL Blocklist + Adult-Game Hubs Preset card for Chrome managed
 * `URLBlocklist` (upward-only tighten while Monotonic Core Timer is armed).
 */
@Composable
internal fun CustomUrlBlocklistCard(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val stateHolder = remember { mutableStateOf(CustomUrlBlocklistState()) }
    val inputState = remember { mutableStateOf("") }
    val busyState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun dispatchMutation(
        fallbackError: String,
        clearInputOnSuccess: Boolean = false,
        action: () -> BrowserDnsMutationResult
    ) {
        busyState.value = true
        feedbackState.value = null
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                action() to BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext)
            }
            withContext(Dispatchers.Main) {
                busyState.value = false
                outcome.onSuccess { (res, refreshed) ->
                    stateHolder.value = refreshed
                    if (clearInputOnSuccess && res.success) inputState.value = ""
                    feedbackState.value = (res.errorMessage ?: res.noticeMessage ?: "Updated.") to !res.success
                }.onFailure { err ->
                    feedbackState.value = (err.localizedMessage ?: fallbackError) to true
                }
            }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner) {
        stateHolder.value = withContext(Dispatchers.IO) {
            BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext)
        }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch(Dispatchers.IO) {
                    val refreshed = runCatching { BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext) }.getOrNull()
                    if (refreshed != null) withContext(Dispatchers.Main) { stateHolder.value = refreshed }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(stateHolder.value.isCoreTimerArmed) {
        if (!stateHolder.value.isCoreTimerArmed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            val stillArmed = withContext(Dispatchers.IO) { WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext) }
            if (!stillArmed) {
                stateHolder.value = withContext(Dispatchers.IO) {
                    BrowserDnsPolicyManager.getCustomUrlBlocklistState(appContext)
                }
                break
            }
        }
    }

    val state = stateHolder.value
    val isCoreTimerArmed = state.isCoreTimerArmed
    val presetLockedOn = isDeviceOwner && state.adultGameHubsEnabled && isCoreTimerArmed
    val anyLocked = presetLockedOn || (isDeviceOwner && state.customEntries.isNotEmpty() && isCoreTimerArmed)
    val anyActive = isDeviceOwner && state.isActive
    val mood = when {
        !isDeviceOwner -> HudMood.RESET
        anyLocked -> HudMood.LOCKED
        anyActive -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when {
        !isDeviceOwner -> "NOT DEVICE OWNER"
        anyLocked -> "LOCKED ON"
        anyActive -> "ACTIVE · ${state.effectiveBlocklistCount}"
        else -> "OFF"
    }
    val hubCount = UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (anyLocked) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader(
                title = "URL BLOCKLIST & HUBS",
                badge = badge,
                accent = accent,
                lockedIcon = anyLocked || anyActive,
                badgeColor = if (anyLocked) TacticalTokens.AccentLocked else accent
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(UrlBlocklistShape)
                    .background(TacticalTokens.BgElevated)
                    .border(
                        TacticalTokens.BorderWidth,
                        if (presetLockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
                        UrlBlocklistShape
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "ADULT-GAME HUBS PRESET",
                            color = if (presetLockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (presetLockedOn) UrlLockPill("LOCKED ON", TacticalTokens.AccentLocked)
                    }
                    Text(
                        text = when {
                            !isDeviceOwner -> "Device Owner inactive"
                            presetLockedOn -> "LOCKED ON · $hubCount hubs blocked until Core Timer expires."
                            state.adultGameHubsEnabled -> "$hubCount hubs active (itch.io, f95zone, nutaku, vndb...)."
                            isCoreTimerArmed -> "Core Timer active · toggle ON to lock $hubCount hubs."
                            else -> "Blocks $hubCount adult-game hubs in Chrome URLBlocklist."
                        },
                        color = TacticalTokens.TextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = isDeviceOwner && state.adultGameHubsEnabled,
                    enabled = isDeviceOwner && !busyState.value && !presetLockedOn,
                    onCheckedChange = { nextEnabled ->
                        dispatchMutation("Preset update failed.") {
                            BrowserDnsPolicyManager.setAdultGameHubsPreset(appContext, nextEnabled)
                        }
                    }
                )
            }

            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                OutlinedTextField(
                    value = inputState.value,
                    onValueChange = { inputState.value = it; feedbackState.value = null },
                    singleLine = true,
                    enabled = isDeviceOwner && !busyState.value,
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TacticalTokens.TextPrimary),
                    placeholder = {
                        Text("itch.io or google.com/search*...", fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                )
                ShieldActionButton(if (busyState.value) "..." else "ADD", accent, isDeviceOwner && !busyState.value, Modifier) {
                    val raw = inputState.value
                    val validated = UrlBlocklistMath.normalizeAndValidateEntry(raw)
                    if (!validated.isValid) {
                        feedbackState.value = (validated.errorMessage ?: "Invalid domain or pattern.") to true
                        return@ShieldActionButton
                    }
                    dispatchMutation("Failed to add URL entry.", clearInputOnSuccess = true) {
                        BrowserDnsPolicyManager.addCustomUrlBlocklistEntry(appContext, raw)
                    }
                }
            }

            if (state.customEntries.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(
                        text = "CUSTOM BLOCKLIST (${state.customEntries.size})",
                        color = TacticalTokens.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (isCoreTimerArmed) UrlLockPill("LOCKED", TacticalTokens.AccentLocked)
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.customEntries.forEach { entry ->
                        CustomUrlEntryRow(
                            entry = entry,
                            locked = isCoreTimerArmed,
                            enabled = isDeviceOwner && !busyState.value && !isCoreTimerArmed,
                            onRemove = {
                                if (!UrlBlocklistMath.canRemoveEntry(isCoreTimerArmed)) {
                                    feedbackState.value = "Entries are LOCKED until Core Timer expires." to true
                                } else {
                                    dispatchMutation("Remove failed.") {
                                        BrowserDnsPolicyManager.removeCustomUrlBlocklistEntry(appContext, entry)
                                    }
                                }
                            }
                        )
                    }
                }
            }

            ShieldFeedbackLine(feedbackState.value)
        }
    }
}

@Composable
private fun CustomUrlEntryRow(entry: String, locked: Boolean, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UrlBlocklistShape)
            .background(TacticalTokens.BgElevated)
            .border(
                TacticalTokens.BorderWidth,
                if (locked) TacticalTokens.AccentLocked.copy(alpha = 0.45f) else TacticalTokens.BorderHairline,
                UrlBlocklistShape
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry,
            color = TacticalTokens.TextPrimary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        if (locked) {
            UrlLockPill("LOCKED", TacticalTokens.AccentLocked)
        } else {
            Box(
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clip(UrlBlocklistShape)
                    .background(TacticalTokens.AccentLocked.copy(alpha = 0.14f))
                    .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.55f), UrlBlocklistShape)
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
private fun UrlLockPill(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(UrlBlocklistShape)
            .background(color.copy(alpha = 0.16f))
            .border(TacticalTokens.BorderWidth, color.copy(alpha = 0.6f), UrlBlocklistShape)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = color, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}
