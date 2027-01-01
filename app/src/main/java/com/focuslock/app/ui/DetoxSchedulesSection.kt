package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.CooldownManager
import com.focuslock.app.DetoxScheduleMutationResult
import com.focuslock.app.DetoxScheduleReconciler
import com.focuslock.app.DetoxScheduleStore
import com.focuslock.app.WatchdogPreferences
import com.focuslock.app.domain.DetoxScheduleMath
import com.focuslock.app.domain.DetoxScheduleRule
import com.focuslock.app.ui.theme.TacticalTokens
import java.time.DayOfWeek
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Recurring weekly Digital Detox schedules subsection embedded inside [DigitalDetoxCard]. */
@Composable
internal fun DetoxSchedulesSection(
    appContext: Context,
    isDeviceOwner: Boolean,
    accent: Color,
    onSchedulesChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val storeVer = DetoxScheduleStore.stateVersion.collectAsState()
    val lockVer = CooldownManager.lockStateVersion.collectAsState()
    val expanded = remember { mutableStateOf(false) }
    val composerOpen = remember { mutableStateOf(false) }
    val rules = remember { mutableStateOf<List<DetoxScheduleRule>>(emptyList()) }
    val locked = remember { mutableStateOf(false) }
    val coreArmed = remember { mutableStateOf(false) }
    val nowMs = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val feedback = remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(appContext, storeVer.value, lockVer.value) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                DetoxScheduleStore.loadRules(appContext),
                DetoxScheduleReconciler.isSchedulesTimerLocked(appContext),
                WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            )
        }
        rules.value = loaded.first; locked.value = loaded.second; coreArmed.value = loaded.third
        nowMs.longValue = System.currentTimeMillis()
    }
    LaunchedEffect(expanded.value) {
        while (expanded.value) { nowMs.longValue = System.currentTimeMillis(); delay(30_000L) }
    }
    val mutate: (() -> DetoxScheduleMutationResult) -> Unit = { op ->
        scope.launch {
            val res = withContext(Dispatchers.IO) { op() }
            rules.value = res.rules; nowMs.longValue = System.currentTimeMillis(); feedback.value = res.message to !res.allowed
            if (res.allowed) onSchedulesChanged()
        }
    }

    val list = rules.value
    val title = "WEEKLY SCHEDULES (${list.count { it.enabled }}/${list.size})" + if (locked.value) " · LOCKED" else ""
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DetoxExpanderBar(title, if (expanded.value) "HIDE" else "EDIT", accent) { expanded.value = !expanded.value }
        if (expanded.value) {
            DetoxSchedulesExpandedBody(
                appContext, isDeviceOwner, accent, list, nowMs.longValue, locked.value, coreArmed.value,
                composerOpen.value, feedback.value,
                onOpenComposer = { composerOpen.value = it; if (it) feedback.value = null },
                onMutate = mutate, onFeedback = { feedback.value = it },
                onTimerChanged = {
                    scope.launch {
                        locked.value = withContext(Dispatchers.IO) { DetoxScheduleReconciler.isSchedulesTimerLocked(appContext) }
                        onSchedulesChanged()
                    }
                }
            )
        }
    }
}

@Composable
private fun DetoxSchedulesExpandedBody(
    appContext: Context,
    isDeviceOwner: Boolean,
    accent: Color,
    rules: List<DetoxScheduleRule>,
    nowMs: Long,
    isLocked: Boolean,
    isCoreTimerArmed: Boolean,
    composerOpen: Boolean,
    feedback: Pair<String, Boolean>?,
    onOpenComposer: (Boolean) -> Unit,
    onMutate: (() -> DetoxScheduleMutationResult) -> Unit,
    onFeedback: (Pair<String, Boolean>) -> Unit,
    onTimerChanged: () -> Unit
) {
    if (rules.isEmpty()) {
        Text("No recurring weekly Detox schedules yet.", color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    } else {
        rules.forEach { rule ->
            DetoxScheduleRow(
                rule, nowMs, isLocked, accent,
                onToggle = { next -> onMutate { DetoxScheduleReconciler.toggleSchedule(appContext, rule.id, next) } },
                onDelete = { onMutate { DetoxScheduleReconciler.deleteSchedule(appContext, rule.id) } }
            )
        }
    }
    if (composerOpen) {
        DetoxScheduleComposer(accent, onCancel = { onOpenComposer(false) }) { newRule ->
            onOpenComposer(false)
            onMutate { DetoxScheduleReconciler.addSchedule(appContext, newRule) }
        }
    } else {
        DetoxPresetChip("+ ADD SCHEDULE", accent, Modifier.fillMaxWidth().heightIn(min = 38.dp)) { onOpenComposer(true) }
    }
    DetoxSchedulesTimerLockBlock(appContext, isDeviceOwner, isLocked, isCoreTimerArmed, onFeedback, onTimerChanged)
    ShieldFeedbackLine(feedback)
}

@Composable
private fun DetoxScheduleRow(
    rule: DetoxScheduleRule,
    nowMs: Long,
    isLocked: Boolean,
    accent: Color,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val zone = remember { ZoneId.systemDefault() }
    val activeEndMs = remember(rule, nowMs) { DetoxScheduleMath.activeEndMsForRule(rule, nowMs, zone) }
    val nextStart = remember(rule, nowMs) { if (activeEndMs == null) DetoxScheduleMath.nextStartForRule(rule, nowMs, zone) else null }
    val statusText = when {
        !rule.enabled -> "PAUSED"
        activeEndMs != null -> "ACTIVE NOW · ends ${DetoxScheduleMath.formatEpochHhMm(activeEndMs, zone)}"
        nextStart != null -> DetoxScheduleMath.formatNextStartBadge(nextStart)
        else -> "IDLE"
    }
    val statusColor = when { activeEndMs != null -> TacticalTokens.AccentLocked; rule.enabled -> accent; else -> TacticalTokens.TextMuted }
    Column(
        modifier = Modifier.fillMaxWidth().clip(DetoxCardShape).background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, if (activeEndMs != null) TacticalTokens.AccentLocked.copy(alpha = 0.6f) else TacticalTokens.BorderHairline, DetoxCardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(rule.label, color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(DetoxScheduleMath.formatTimeRange(rule), color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Switch(checked = rule.enabled, onCheckedChange = onToggle, enabled = !(isLocked && rule.enabled))
        }
        DetoxWeekdayChipsRow(rule.daysMask, if (rule.enabled) accent else TacticalTokens.TextMuted, null)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            DetoxCardBadge(statusText, statusColor)
            Text(
                text = if (isLocked) "LOCKED" else "DELETE",
                color = if (isLocked) TacticalTokens.TextMuted else TacticalTokens.AccentLocked,
                fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                modifier = Modifier.clickable(enabled = !isLocked, onClick = onDelete).padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun DetoxScheduleComposer(accent: Color, onCancel: () -> Unit, onSave: (DetoxScheduleRule) -> Unit) {
    val label = remember { mutableStateOf("Bedtime Detox") }
    val daysMask = remember { mutableIntStateOf(DetoxScheduleMath.SUN_TO_THU_MASK) }
    val startMin = remember { mutableIntStateOf(22 * 60 + 30) }
    val endMin = remember { mutableIntStateOf(6 * 60 + 30) }
    Column(
        modifier = Modifier.fillMaxWidth().clip(DetoxCardShape).background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), DetoxCardShape).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("NEW WEEKLY DETOX SCHEDULE", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DetoxPresetChip("Bedtime 22:30–06:30", accent, Modifier.weight(1f)) {
                label.value = "Bedtime Detox"; daysMask.intValue = DetoxScheduleMath.SUN_TO_THU_MASK
                startMin.intValue = 22 * 60 + 30; endMin.intValue = 6 * 60 + 30
            }
            DetoxPresetChip("Deep Study 14:00–17:00", accent, Modifier.weight(1f)) {
                label.value = "Deep Study"; daysMask.intValue = DetoxScheduleMath.MON_WED_MASK
                startMin.intValue = 14 * 60; endMin.intValue = 17 * 60
            }
        }
        OutlinedTextField(
            value = label.value, onValueChange = { label.value = it.take(DetoxScheduleMath.MAX_LABEL_LENGTH) },
            singleLine = true, label = { Text("Schedule Label", fontSize = 10.sp) }, modifier = Modifier.fillMaxWidth()
        )
        DetoxWeekdayChipsRow(daysMask.intValue, accent) { day -> daysMask.intValue = DetoxScheduleMath.toggleDayBit(daysMask.intValue, day) }
        DetoxTimeStepperRow("START", startMin.intValue) { startMin.intValue = it }
        DetoxTimeStepperRow("END" + if (startMin.intValue > endMin.intValue) " (+1d)" else "", endMin.intValue) { endMin.intValue = it }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DetoxPresetChip("CANCEL", TacticalTokens.TextSecondary, Modifier.weight(1f), onCancel)
            DetoxPresetChip("SAVE SCHEDULE", accent, Modifier.weight(1f)) {
                onSave(DetoxScheduleRule("ds_${System.currentTimeMillis()}", label.value.trim().ifEmpty { "Detox Schedule" }, daysMask.intValue, startMin.intValue, endMin.intValue, true))
            }
        }
    }
}

@Composable
private fun DetoxWeekdayChipsRow(daysMask: Int, accent: Color, onToggleDay: ((DayOfWeek) -> Unit)?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DetoxScheduleMath.UI_DAYS_ORDER.forEach { day ->
            val active = DetoxScheduleMath.matchesDay(daysMask, day)
            Box(
                modifier = Modifier.weight(1f).heightIn(min = 28.dp).clip(DetoxCardShape)
                    .background(if (active) accent.copy(alpha = 0.20f) else TacticalTokens.BgSurface)
                    .border(TacticalTokens.BorderWidth, if (active) accent else TacticalTokens.BorderHairline, DetoxCardShape)
                    .let { base -> if (onToggleDay != null) base.clickable { onToggleDay(day) } else base },
                contentAlignment = Alignment.Center
            ) {
                Text(DetoxScheduleMath.dayShortLabel(day), color = if (active) accent else TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun DetoxTimeStepperRow(label: String, minuteOfDay: Int, onChange: (Int) -> Unit) {
    fun shift(delta: Int) = onChange(((minuteOfDay + delta) % 1440 + 1440) % 1440)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            DetoxPresetChip("-1h", TacticalTokens.TextSecondary) { shift(-60) }
            DetoxPresetChip("-15m", TacticalTokens.TextSecondary) { shift(-15) }
            Text(DetoxScheduleMath.formatMinuteOfDay(minuteOfDay), color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 4.dp))
            DetoxPresetChip("+15m", TacticalTokens.TextSecondary) { shift(15) }
            DetoxPresetChip("+1h", TacticalTokens.TextSecondary) { shift(60) }
        }
    }
}

@Composable
private fun DetoxPresetChip(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.heightIn(min = 30.dp).clip(DetoxCardShape).background(color.copy(alpha = 0.12f))
            .border(TacticalTokens.BorderWidth, color.copy(alpha = 0.55f), DetoxCardShape)
            .clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DetoxSchedulesTimerLockBlock(
    appContext: Context,
    isDeviceOwner: Boolean,
    isLocked: Boolean,
    isCoreTimerArmed: Boolean,
    onFeedback: (Pair<String, Boolean>) -> Unit,
    onStateChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    Row(
        modifier = Modifier.fillMaxWidth().clip(DetoxCardShape).background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, DetoxCardShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("SCHEDULE TIMER LOCK", color = TacticalTokens.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text("Blocks disabling or deleting schedules; adding & extending stay allowed.", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        }
        Switch(checked = isLocked, enabled = isDeviceOwner, onCheckedChange = { wantLocked ->
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    if (wantLocked) {
                        val dur = armShieldCardLockOnIo(appContext, CooldownManager.LOCK_KEY_DETOX_SCHEDULES)
                        "Detox Schedules Timer Lock armed (${CooldownManager.formatDurationShort(dur)})." to false
                    } else {
                        requestShieldCardUnlockOnIo(appContext, CooldownManager.LOCK_KEY_DETOX_SCHEDULES, isCoreTimerArmed, "Detox Schedules") {
                            "Detox Schedules Timer Lock unlocked." to false
                        }
                    }
                }
                onFeedback(msg); onStateChanged()
            }
        })
    }
    ShieldCardTimerBar(
        appContext, CooldownManager.LOCK_KEY_DETOX_SCHEDULES, "DETOX SCHEDULES",
        isFeatureArmed = isLocked, enabled = isDeviceOwner,
        onConfirmUnlock = { "Detox Schedules Timer Lock unlocked." to false }, onStateChanged = onStateChanged
    )
}
