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
import com.focuslock.app.BrowserSearchPosture
import com.focuslock.app.BrowserSearchPuzzleManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.UrlBlocklistMath
import com.focuslock.app.domain.shield.ShieldPresetPacks
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SiteRowShape = RoundedCornerShape(TacticalTokens.CardRadius)

/** Piece 2 — Website Blocks Lock (`LOCK_KEY_WEBSITE_BLOCKS`): Permanent blocks + Preset Packs + Temporary Site QuickBlock. */
@Composable
internal fun WebsiteBlocksLockCard(
    appContext: Context,
    isDeviceOwner: Boolean,
    posture: BrowserSearchPosture,
    refreshTick: Int,
    onMutated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val inputState = remember { mutableStateOf("") }
    val busy = remember { mutableStateOf(false) }
    val feedback = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val cardLocked = remember(refreshTick, posture) {
        WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
    }
    val anyActive = isDeviceOwner && (posture.permanentBlocksEnabled || posture.activeQuickBlocks.isNotEmpty())
    val anyLocked = isDeviceOwner && (cardLocked || posture.activeQuickBlocks.isNotEmpty())
    val mood = when { !isDeviceOwner -> HudMood.RESET; anyLocked -> HudMood.LOCKED; anyActive -> HudMood.FOCUS; else -> HudMood.READY }
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val badge = when { !isDeviceOwner -> "NOT DEVICE OWNER"; anyLocked -> "LOCKED · ${posture.activeSiteRuleCount}"; anyActive -> "${posture.activeSiteRuleCount} RULES"; else -> "READY" }

    fun runIo(fallback: String, clearInput: Boolean = false, block: () -> Pair<String, Boolean>) {
        busy.value = true; feedback.value = null
        scope.launch(Dispatchers.IO) {
            val res = runCatching { block() }.getOrElse { (it.localizedMessage ?: fallback) to true }
            withContext(Dispatchers.Main) {
                busy.value = false
                if (clearInput && !res.second) inputState.value = ""
                feedback.value = res
                onMutated()
            }
        }
    }

    TacticalCard(
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (anyLocked) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            ShieldCardHeader("WEBSITE BLOCKS LOCK", badge, accent, lockedIcon = anyLocked, badgeColor = if (anyLocked) TacticalTokens.AccentLocked else accent)
            PermanentBlocksSection(
                appContext, posture, cardLocked, inputState.value, accent, isDeviceOwner && !busy.value,
                { inputState.value = it; feedback.value = null }, { feedback.value = it to true }, ::runIo
            )
            ShieldCardTimerBar(
                appContext = appContext,
                lockKey = CooldownManager.LOCK_KEY_WEBSITE_BLOCKS,
                labelPrefix = "WEBSITE BLOCKS",
                isFeatureArmed = posture.permanentBlocksEnabled,
                enabled = isDeviceOwner && !busy.value,
                refreshSignal = refreshTick,
                onConfirmUnlock = { BrowserSearchPuzzleManager.setPermanentBlocksEnabled(appContext, false, forceEmergencyClear = true) },
                onStateChanged = onMutated
            )
            SiteQuickBlockSubSection(appContext, isDeviceOwner, posture.activeQuickBlocks, accent, onMutated)
            ShieldFeedbackLine(feedback.value)
        }
    }
}

@Composable
private fun PermanentBlocksSection(
    appContext: Context,
    posture: BrowserSearchPosture,
    cardLocked: Boolean,
    inputValue: String,
    accent: Color,
    enabled: Boolean,
    onInputChange: (String) -> Unit,
    onError: (String) -> Unit,
    runIo: (String, Boolean, () -> Pair<String, Boolean>) -> Unit
) {
    val isPermLocked = ShieldCardLockMath.isEffectivelyLocked(cardLocked, posture.isCoreTimerArmed)
    val lockReason = ShieldCardLockMath.lockReasonLabel(cardLocked, posture.isCoreTimerArmed)
    PermanentToggleRow(
        title = "PERMANENT WEBSITE BLOCKS",
        subtitle = if (posture.permanentBlocksEnabled && isPermLocked) "Toggle OFF to start unlock cooldown ($lockReason)." else "Enforces preset packs & custom permanent domains in Chrome.",
        checked = posture.permanentBlocksEnabled,
        locked = posture.permanentBlocksEnabled && isPermLocked,
        enabled = enabled
    ) { next -> runIo("Permanent Website Blocks update failed.", false) { togglePermanentOnIo(appContext, next) } }

    PermanentToggleRow(
        title = "ADULT-GAME HUBS PRESET",
        subtitle = "Blocks ${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} hubs (itch.io, f95zone, nutaku, vndb, etc.).",
        checked = posture.adultGameHubsEnabled,
        locked = posture.adultGameHubsEnabled && isPermLocked,
        enabled = enabled
    ) { next ->
        runIo("Preset update failed.", false) {
            togglePresetOnIo(appContext, next, "Adult-Game Hubs") { BrowserSearchPuzzleManager.setAdultGameHubsPreset(appContext, next) }
        }
    }

    PermanentToggleRow(
        title = "PROXY & TRANSLATE BYPASS",
        subtitle = "Blocks ${ShieldPresetPacks.PROXY_TRANSLATE_BYPASS_DOMAINS.size} web proxies + translate.goog (dev & Translate safe).",
        checked = posture.proxyTranslateBypassEnabled,
        locked = posture.proxyTranslateBypassEnabled && isPermLocked,
        enabled = enabled
    ) { next ->
        runIo("Preset update failed.", false) {
            togglePresetOnIo(appContext, next, "Proxy & Translate Bypass") { BrowserSearchPuzzleManager.setProxyTranslateBypassPreset(appContext, next) }
        }
    }

    PermanentToggleRow(
        title = "AI ADULT HUBS PRESET",
        subtitle = "Blocks ${ShieldPresetPacks.AI_ADULT_HUB_DOMAINS.size} NSFW AI-adult & undress hubs (Gemini/ChatGPT/Claude safe).",
        checked = posture.aiAdultHubsEnabled,
        locked = posture.aiAdultHubsEnabled && isPermLocked,
        enabled = enabled
    ) { next ->
        runIo("Preset update failed.", false) {
            togglePresetOnIo(appContext, next, "AI Adult Hubs") { BrowserSearchPuzzleManager.setAiAdultHubsPreset(appContext, next) }
        }
    }

    PermanentDomainInputRow(inputValue, accent, enabled, onInputChange) {
        val check = UrlBlocklistMath.normalizeAndValidateEntry(inputValue)
        if (!check.valid) onError(check.errorMessage ?: "Invalid URL pattern.")
        else runIo("Failed adding domain.", true) { addPermanentDomainOnIo(appContext, inputValue) }
    }

    PermanentDomainsList(posture.permanentDomains, isPermLocked, enabled) { entry ->
        runIo("Failed removing domain.", false) { removePermanentDomainOnIo(appContext, entry, cardLocked, posture.isCoreTimerArmed) }
    }
}

private fun togglePermanentOnIo(appContext: Context, next: Boolean): Pair<String, Boolean> {
    if (next) {
        val res = BrowserSearchPuzzleManager.setPermanentBlocksEnabled(appContext, true)
        if (res.second) return res
        val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
        return "Permanent Website Blocks locked (${CooldownManager.formatDurationShort(dur)})." to false
    }
    return requestShieldCardUnlockOnIo(
        appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS,
        WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext), "Website Blocks"
    ) { BrowserSearchPuzzleManager.setPermanentBlocksEnabled(appContext, false) }
}

private fun togglePresetOnIo(
    appContext: Context,
    next: Boolean,
    label: String,
    applyPreset: () -> Pair<String, Boolean>
): Pair<String, Boolean> {
    if (next) {
        val res = applyPreset()
        if (res.second) return res
        val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
        return "$label locked (${CooldownManager.formatDurationShort(dur)})." to false
    }
    return requestShieldCardUnlockOnIo(
        appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS,
        WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext), "Website Blocks"
    ) { applyPreset() }
}

private fun addPermanentDomainOnIo(appContext: Context, raw: String): Pair<String, Boolean> {
    val res = BrowserSearchPuzzleManager.addPermanentDomain(appContext, raw)
    if (!res.second && !WatchdogPreferences.isShieldCardLockArmedDirectBoot(appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)) {
        armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
    }
    return res
}

private fun removePermanentDomainOnIo(appContext: Context, entry: String, cardLocked: Boolean, coreArmed: Boolean): Pair<String, Boolean> =
    if (!ShieldCardLockMath.canRemoveUrlRule(cardLocked, coreArmed)) {
        requestShieldCardUnlockOnIo(
            appContext, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS,
            WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext), "Website Blocks"
        ) { BrowserSearchPuzzleManager.removePermanentDomain(appContext, entry) }
    } else {
        BrowserSearchPuzzleManager.removePermanentDomain(appContext, entry)
    }

@Composable
private fun PermanentToggleRow(title: String, subtitle: String, checked: Boolean, locked: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SiteRowShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (locked) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, SiteRowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = if (locked) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}

@Composable
private fun PermanentDomainInputRow(value: String, accent: Color, enabled: Boolean, onValueChange: (String) -> Unit, onAdd: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TacticalTokens.TextPrimary),
            placeholder = { Text("domain.com (permanent)", fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1) }
        )
        ShieldActionButton("ADD", accent, enabled && value.isNotBlank(), Modifier, onAdd)
    }
}

@Composable
private fun PermanentDomainsList(domains: List<String>, locked: Boolean, enabled: Boolean, onRemove: (String) -> Unit) {
    if (domains.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        domains.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(SiteRowShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SiteRowShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(entry, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(SiteRowShape)
                        .background(TacticalTokens.AccentLocked.copy(alpha = 0.14f))
                        .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.6f), SiteRowShape)
                        .clickable(enabled = enabled) { onRemove(entry) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (locked) "LOCKED" else "×", color = if (enabled) TacticalTokens.AccentLocked else TacticalTokens.TextMuted, fontSize = if (locked) 8.sp else 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
