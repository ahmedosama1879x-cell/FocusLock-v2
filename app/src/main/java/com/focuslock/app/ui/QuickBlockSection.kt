package com.focuslock.app.ui

import android.content.Context
import android.os.SystemClock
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.QuickBlockManager
import com.focuslock.app.domain.QuickBlockEngine
import com.focuslock.app.domain.QuickBlockReconcileMath
import com.focuslock.app.domain.QuickBlockSession
import com.focuslock.app.domain.QuickBlockSource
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

private data class QuickBlockDurationPreset(val label: String, val durationMs: Long)

private val QUICK_BLOCK_PRESETS = listOf(
    QuickBlockDurationPreset("15m", 15L * 60L * 1_000L),
    QuickBlockDurationPreset("30m", 30L * 60L * 1_000L),
    QuickBlockDurationPreset("1h", 60L * 60L * 1_000L),
    QuickBlockDurationPreset("2h", 120L * 60L * 1_000L)
)

private const val MANUAL_QUICK_BLOCK_PROFILE_ID = "manual_quick_block"
private val QuickBlockShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Tactical Pixel HUD card for bounded, extend-only Quick Block sessions.
 * Respects [QuickBlockEngine.MIN_DURATION_MS]..[QuickBlockEngine.MAX_DURATION_MS] (no FOREVER,
 * no early-cancel bypass) and filters target apps through [QuickBlockReconcileMath.filterAllowedPackages].
 */
@Composable
fun QuickBlockSection(
    context: Context,
    isDeviceOwner: Boolean,
    installedApps: List<InstalledAppItem>,
    isBrowserLockArmed: Boolean,
    onQuickBlockReconciled: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = remember(context) { context.applicationContext }
    val scope = rememberCoroutineScope()

    val activeSessionsState = remember { mutableStateOf<List<QuickBlockSession>>(emptyList()) }
    val nowElapsedMsState = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val selectedDurationMsState = remember { mutableLongStateOf(clampQuickBlockDuration(30L * 60L * 1_000L)) }
    val selectedPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val pickerExpandedState = remember { mutableStateOf(false) }
    val isApplyingState = remember { mutableStateOf(false) }
    val feedbackMessageState = remember { mutableStateOf<String?>(null) }
    val feedbackIsErrorState = remember { mutableStateOf(false) }

    val activeSessions = activeSessionsState.value
    val nowElapsedMs = nowElapsedMsState.longValue
    val selectedDurationMs = selectedDurationMsState.longValue
    val selectedPackages = selectedPackagesState.value
    val pickerExpanded = pickerExpandedState.value
    val isApplying = isApplyingState.value
    val feedbackMessage = feedbackMessageState.value
    val feedbackIsError = feedbackIsErrorState.value

    val blockableApps = remember(installedApps, isBrowserLockArmed, appContext.packageName) {
        val candidates = installedApps.filter { !it.isSystemApp && !it.isProtectedFromFreeze }
        val allowed = QuickBlockReconcileMath.filterAllowedPackages(
            requestedPackages = candidates.mapTo(LinkedHashSet()) { it.packageName },
            extraProtectedPackages = setOf(appContext.packageName),
            browserLockArmed = isBrowserLockArmed
        ).first
        candidates.filter { it.packageName in allowed }.sortedBy { it.label.lowercase(Locale.ROOT) }
    }

    LaunchedEffect(blockableApps) {
        val allowedNow = blockableApps.mapTo(HashSet()) { it.packageName }
        if (selectedPackagesState.value.any { it !in allowedNow }) {
            selectedPackagesState.value = selectedPackagesState.value.filterTo(LinkedHashSet()) { it in allowedNow }
        }
    }

    LaunchedEffect(appContext) {
        activeSessionsState.value = withContext(Dispatchers.IO) { QuickBlockManager.getActiveSessions(appContext) }
        nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
    }

    LaunchedEffect(activeSessions) {
        if (activeSessions.isEmpty()) return@LaunchedEffect
        while (true) {
            val now = SystemClock.elapsedRealtime()
            nowElapsedMsState.longValue = now
            val rem = activeSessions.maxOfOrNull { QuickBlockEngine.remainingMs(it, now) } ?: 0L
            if (rem <= 0L) {
                activeSessionsState.value = withContext(Dispatchers.IO) {
                    QuickBlockManager.reconcileActiveQuickBlocks(appContext)
                    QuickBlockManager.getActiveSessions(appContext)
                }
                nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
                onQuickBlockReconciled()
                break
            }
            delay(1_000L)
        }
    }

    val activePackages = remember(activeSessions, nowElapsedMs) {
        QuickBlockEngine.activePackages(activeSessions, nowElapsedMs)
    }
    val remainingMs = remember(activeSessions, nowElapsedMs) {
        activeSessions.maxOfOrNull { QuickBlockEngine.remainingMs(it, nowElapsedMs) } ?: 0L
    }
    val isActive = activePackages.isNotEmpty() && remainingMs > 0L
    val mood = if (isActive) HudMood.LOCKED else HudMood.FOCUS
    val accent = com.focuslock.app.ui.theme.LocalTacticalPalette.current.accentFor(mood)

    val triggerActivate: () -> Unit = {
        when {
            !isDeviceOwner -> {
                feedbackIsErrorState.value = true
                feedbackMessageState.value = "Device Owner is inactive — cannot apply Quick Block."
            }
            selectedPackagesState.value.isEmpty() -> {
                feedbackIsErrorState.value = true
                feedbackMessageState.value = "Select at least 1 app before activating Quick Block."
                pickerExpandedState.value = true
            }
            else -> {
                val targetPkgs = selectedPackagesState.value.toSet()
                val targetMs = clampQuickBlockDuration(selectedDurationMsState.longValue)
                isApplyingState.value = true
                feedbackMessageState.value = null
                scope.launch {
                    val outcome = runCatching {
                        withContext(Dispatchers.IO) {
                            val res = QuickBlockManager.startOrExtendQuickBlock(
                                context = appContext,
                                profileId = MANUAL_QUICK_BLOCK_PROFILE_ID,
                                packages = targetPkgs,
                                durationMs = targetMs,
                                source = QuickBlockSource.MANUAL
                            )
                            res to QuickBlockManager.getActiveSessions(appContext)
                        }
                    }
                    isApplyingState.value = false
                    outcome.onSuccess { (res, refreshed) ->
                        nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
                        activeSessionsState.value = refreshed
                        feedbackIsErrorState.value = !res.applied
                        feedbackMessageState.value = if (res.applied) {
                            val skipped = if (res.rejectedPackages.isNotEmpty()) " (${res.rejectedPackages.size} protected skipped)" else ""
                            "${res.message}: ${res.allowedPackages.size} app(s)$skipped."
                        } else res.message
                        if (res.applied) {
                            pickerExpandedState.value = false
                            onQuickBlockReconciled()
                        }
                    }.onFailure { err ->
                        feedbackIsErrorState.value = true
                        feedbackMessageState.value = err.localizedMessage ?: "Quick Block failed."
                    }
                }
            }
        }
    }

    TacticalCard(
        modifier = modifier,
        mood = mood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isActive) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(TacticalTokens.CompactGap), Alignment.CenterVertically) {
                    if (isActive) PixelLockSprite(accent, Modifier.size(16.dp))
                    else PixelShieldSprite(accent, Modifier.size(16.dp))
                    Text("QUICK BLOCK", color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                QuickBlockBadge(if (isActive) "ACTIVE · BOUNDED" else "READY", accent)
            }

            if (isActive) {
                Column(
                    modifier = Modifier.fillMaxWidth().clip(QuickBlockShape)
                        .background(TacticalTokens.AccentLocked.copy(alpha = 0.12f))
                        .border(TacticalTokens.BorderWidth, TacticalTokens.AccentLocked.copy(alpha = 0.5f), QuickBlockShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(formatQuickBlockCountdown(remainingMs), color = TacticalTokens.AccentLocked, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                        Text("${activePackages.size} ${if (activePackages.size == 1) "APP" else "APPS"} LOCKED", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                    }
                    Text("Extend-only until timer expires (max 24h). No early cancel.", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QUICK_BLOCK_PRESETS.forEach { preset ->
                    val validatedMs = clampQuickBlockDuration(preset.durationMs)
                    val selected = selectedDurationMs == validatedMs
                    Box(
                        modifier = Modifier.weight(1f).heightIn(min = TacticalTokens.MinTouchTarget).clip(QuickBlockShape)
                            .background(if (selected) accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated)
                            .border(TacticalTokens.BorderWidth, if (selected) accent else TacticalTokens.BorderHairline, QuickBlockShape)
                            .clickable(enabled = !isApplying) { selectedDurationMsState.longValue = validatedMs; feedbackMessageState.value = null }
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(preset.label, color = if (selected) accent else TacticalTokens.TextSecondary, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(QuickBlockShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, QuickBlockShape)
                    .clickable { pickerExpandedState.value = !pickerExpanded }.padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TARGET APPS (${selectedPackages.size} SELECTED / ${blockableApps.size})", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (pickerExpanded) "HIDE" else "PICK", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            }

            if (pickerExpanded) {
                if (blockableApps.isEmpty()) {
                    Text("No eligible user apps loaded yet.", color = TacticalTokens.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())
                            .clip(QuickBlockShape).background(TacticalTokens.BgCanvas)
                            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, QuickBlockShape).padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        blockableApps.forEach { app ->
                            val isSelected = app.packageName in selectedPackages
                            val alreadyLocked = app.packageName in activePackages
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(QuickBlockShape)
                                    .background(if (isSelected) accent.copy(alpha = 0.14f) else TacticalTokens.BgElevated)
                                    .border(TacticalTokens.BorderWidth, if (isSelected) accent else TacticalTokens.BorderHairline, QuickBlockShape)
                                    .clickable(enabled = !isApplying) {
                                        selectedPackagesState.value = if (isSelected) selectedPackages - app.packageName else selectedPackages + app.packageName
                                        feedbackMessageState.value = null
                                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    text = when { alreadyLocked -> "LOCKED"; isSelected -> "[X]"; else -> "[ ]" },
                                    color = if (isSelected || alreadyLocked) accent else TacticalTokens.TextMuted,
                                    fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(QuickBlockShape)
                    .background(if (isApplying) TacticalTokens.BgElevated else accent.copy(alpha = 0.18f))
                    .border(TacticalTokens.BorderWidth, if (isApplying) TacticalTokens.BorderHairline else accent, QuickBlockShape)
                    .clickable(enabled = !isApplying, onClick = triggerActivate).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = when { isApplying -> "APPLYING QUICK BLOCK..."; isActive -> "EXTEND QUICK BLOCK"; else -> "ACTIVATE QUICK BLOCK" },
                    color = if (isApplying) TacticalTokens.TextMuted else accent,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1
                )
            }

            feedbackMessage?.let { msg ->
                Text(msg, color = if (feedbackIsError) TacticalTokens.AccentLocked else TacticalTokens.AccentReady, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun QuickBlockBadge(text: String, accent: Color) {
    Box(
        modifier = Modifier.clip(QuickBlockShape).background(accent.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.6f), QuickBlockShape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}

private fun clampQuickBlockDuration(durationMs: Long): Long =
    durationMs.coerceIn(QuickBlockEngine.MIN_DURATION_MS, QuickBlockEngine.MAX_DURATION_MS)

private fun formatQuickBlockCountdown(remainingMs: Long): String {
    val clampedSeconds = (remainingMs.coerceIn(0L, QuickBlockEngine.MAX_DURATION_MS) + 999L) / 1_000L
    val hours = clampedSeconds / 3_600L
    val minutes = (clampedSeconds % 3_600L) / 60L
    val seconds = clampedSeconds % 60L
    return if (hours > 0L) String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
