package com.focuslock.app.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.BrowserSearchPuzzleManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.domain.shield.ChromeRestrictionsComposer
import com.focuslock.app.domain.shield.SiteQuickBlockMath
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val QuickBlockShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Temporary Website Blocks (`Site QuickBlock`) sub-section inside Piece 2 (`WebsiteBlocksLockCard`):
 * domain input + 1-tap clipboard Paste URL, 30s–7d chips, live countdowns, and additive +Extend.
 */
@Composable
internal fun SiteQuickBlockSubSection(
    appContext: Context,
    isDeviceOwner: Boolean,
    activeQuickBlocks: Map<String, Long>,
    accent: Color,
    onMutated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val domainInput = remember { mutableStateOf("") }
    val selectedDurMs = remember { mutableLongStateOf(SiteQuickBlockMath.DURATION_PRESETS_MS.first()) }
    val nowMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val busy = remember { mutableStateOf(false) }
    val note = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(activeQuickBlocks) {
        if (activeQuickBlocks.isEmpty()) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            nowMsState.longValue = now
            if (activeQuickBlocks.values.any { it <= now }) {
                withContext(Dispatchers.IO) { BrowserSearchPuzzleManager.onSiteQuickBlockExpireAlarm(appContext) }
                onMutated()
                break
            }
            delay(1_000L)
        }
    }

    fun applyQuickBlock(rawTarget: String, clearInput: Boolean) {
        busy.value = true; note.value = null
        val addMs = selectedDurMs.longValue
        scope.launch(Dispatchers.IO) {
            val res = runCatching { BrowserSearchPuzzleManager.addOrExtendSiteQuickBlock(appContext, rawTarget, addMs) }
                .getOrElse { (it.localizedMessage ?: "Site QuickBlock failed.") to true }
            withContext(Dispatchers.Main) {
                busy.value = false
                if (clearInput && !res.second) domainInput.value = ""
                note.value = res
                onMutated()
            }
        }
    }

    val activeOrdered = remember(activeQuickBlocks, nowMsState.longValue) {
        SiteQuickBlockMath.activeDomains(activeQuickBlocks, nowMsState.longValue)
    }
    val durShort = CooldownManager.formatDurationShort(selectedDurMs.longValue)
    val enabled = isDeviceOwner && !busy.value

    SiteQuickBlockBody(
        appContext, domainInput.value, selectedDurMs.longValue, durShort, busy.value, enabled, accent,
        activeOrdered, activeQuickBlocks, nowMsState.longValue, note.value,
        { domainInput.value = it; note.value = null }, { note.value = it },
        { selectedDurMs.longValue = it }, { target, clear -> applyQuickBlock(target, clear) }
    )
}

@Composable
private fun SiteQuickBlockBody(
    appContext: Context,
    domainInput: String,
    selectedDurMs: Long,
    durShort: String,
    busy: Boolean,
    enabled: Boolean,
    accent: Color,
    activeOrdered: List<String>,
    activeQuickBlocks: Map<String, Long>,
    nowMs: Long,
    note: Pair<String, Boolean>?,
    onInputChange: (String) -> Unit,
    onNote: (Pair<String, Boolean>) -> Unit,
    onSelectDur: (Long) -> Unit,
    onQuickBlock: (String, Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(QuickBlockShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, QuickBlockShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("TEMPORARY SITE QUICKBLOCK", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(
                if (activeOrdered.isEmpty()) "IDLE" else "${activeOrdered.size} ACTIVE",
                color = if (activeOrdered.isEmpty()) TacticalTokens.TextMuted else TacticalTokens.AccentLocked,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
        QuickBlockInputRow(appContext, domainInput, enabled, onInputChange, onNote)
        QuickBlockDurationGrid(selectedDurMs, accent, enabled, onSelectDur)
        ShieldActionButton(
            label = if (busy) "BLOCKING..." else "QUICKBLOCK SITE (+$durShort)",
            accent = TacticalTokens.AccentLocked,
            enabled = enabled && domainInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { onQuickBlock(domainInput, true) }
        ActiveQuickBlocksList(activeOrdered, activeQuickBlocks, nowMs, "+$durShort", enabled) { domain ->
            onQuickBlock(domain, false)
        }
        ShieldFeedbackLine(note)
    }
}

@Composable
private fun QuickBlockInputRow(
    appContext: Context,
    domainInput: String,
    enabled: Boolean,
    onInputChange: (String) -> Unit,
    onNote: (Pair<String, Boolean>) -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = domainInput,
            onValueChange = onInputChange,
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TacticalTokens.TextPrimary),
            placeholder = { Text("Paste URL or domain.com", fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1) }
        )
        ShieldActionButton("PASTE URL", TacticalTokens.AccentShield, enabled, Modifier) {
            val pasted = readClipboardRootDomain(appContext)
            if (pasted != null) {
                onInputChange(pasted)
                onNote("Extracted $pasted from clipboard." to false)
            } else {
                onNote("Clipboard has no valid website URL or domain." to true)
            }
        }
    }
}

@Composable
private fun QuickBlockDurationGrid(selectedMs: Long, accent: Color, enabled: Boolean, onSelect: (Long) -> Unit) {
    val rows = remember { SiteQuickBlockMath.DURATION_PRESETS_MS.chunked(3) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                rowItems.forEach { durMs ->
                    ShieldChip(
                        label = CooldownManager.formatDurationShort(durMs),
                        selected = durMs == selectedMs,
                        accent = accent,
                        enabled = enabled,
                        modifier = Modifier.weight(1f)
                    ) { onSelect(durMs) }
                }
            }
        }
    }
}

@Composable
private fun ActiveQuickBlocksList(
    activeOrdered: List<String>,
    activeQuickBlocks: Map<String, Long>,
    nowMs: Long,
    extendLabel: String,
    enabled: Boolean,
    onExtend: (String) -> Unit
) {
    if (activeOrdered.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        activeOrdered.forEach { domain ->
            val remMs = ((activeQuickBlocks[domain] ?: 0L) - nowMs).coerceAtLeast(0L)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(QuickBlockShape)
                    .background(TacticalTokens.BgSurface)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.45f), QuickBlockShape)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 6.dp)) {
                    Text(domain, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("BLOCKED · ${formatBoundedRemaining(remMs)}", color = TacticalTokens.AccentLocked, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
                ShieldActionButton(extendLabel, TacticalTokens.AccentReady, enabled, Modifier) { onExtend(domain) }
            }
        }
    }
}

private fun readClipboardRootDomain(appContext: Context): String? {
    val cm = appContext.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    val raw = clip.getItemAt(0)?.coerceToText(appContext)?.toString() ?: return null
    return ChromeRestrictionsComposer.extractRootDomain(raw)
}
