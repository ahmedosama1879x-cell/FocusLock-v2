package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.AppGroupStore
import com.focuslock.app.CooldownManager
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.QuickBlockManager
import com.focuslock.app.domain.AppGroup
import com.focuslock.app.domain.AppGroupMath
import com.focuslock.app.domain.QuickBlockSource
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val GroupShape = RoundedCornerShape(TacticalTokens.CardRadius)
private val GROUP_QB_PRESETS: List<Pair<String, Long>> = listOf(
    "30s" to CooldownManager.DURATION_30S_MS,
    "15m" to 15L * 60L * 1_000L,
    "1h" to CooldownManager.DURATION_1H_MS,
    "6h" to CooldownManager.DURATION_6H_MS,
    "24h" to CooldownManager.DURATION_24H_MS,
    "7d" to CooldownManager.DURATION_7D_MS
)

/** Collapsible reusable App Groups manager embedded in the SHIELDS tab. */
@Composable
internal fun AppGroupsSection(
    apps: List<InstalledAppItem>,
    isDeviceOwner: Boolean,
    isBusy: Boolean,
    defaultAppLockDurationMs: Long,
    onShieldGroupApps: (Set<String>, Long) -> Unit,
    onQuickBlockReconciled: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current.applicationContext
    val palette = LocalTacticalPalette.current
    val storeVer = AppGroupStore.stateVersion.collectAsState()
    val expanded = remember { mutableStateOf(false) }
    val groups = remember { mutableStateOf<List<AppGroup>>(emptyList()) }
    LaunchedEffect(appContext, storeVer.value) {
        groups.value = withContext(Dispatchers.IO) { AppGroupStore.loadGroups(appContext) }
    }
    TacticalCard(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget)
                .clickable { expanded.value = !expanded.value },
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            Text("APP GROUPS (${groups.value.size})", color = palette.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(if (expanded.value) "[HIDE]" else "[OPEN]", color = palette.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        if (expanded.value) {
            AppGroupsExpandedBody(
                appContext, apps, groups.value, isDeviceOwner, isBusy, defaultAppLockDurationMs, palette.accent,
                onGroupsUpdated = { groups.value = it },
                onShieldGroupApps = onShieldGroupApps, onQuickBlockReconciled = onQuickBlockReconciled
            )
        }
    }
}

@Composable
private fun AppGroupsExpandedBody(
    appContext: Context,
    apps: List<InstalledAppItem>,
    groups: List<AppGroup>,
    isDeviceOwner: Boolean,
    isBusy: Boolean,
    defaultAppLockDurationMs: Long,
    accent: Color,
    onGroupsUpdated: (List<AppGroup>) -> Unit,
    onShieldGroupApps: (Set<String>, Long) -> Unit,
    onQuickBlockReconciled: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val editingGroup = remember { mutableStateOf<AppGroup?>(null) }
    val creatingNew = remember { mutableStateOf(false) }
    val selectedQbMs = remember { mutableLongStateOf(CooldownManager.DURATION_1H_MS) }
    val qbApplying = remember { mutableStateOf(false) }
    val feedback = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val labelMap = remember(apps) { apps.associate { it.packageName to it.label } }
    val selectableApps = remember(apps, appContext.packageName) {
        val allowed = AppGroupMath.sanitizePackages(apps.filter { !it.isProtectedFromFreeze }.map { it.packageName }, appContext.packageName)
        apps.filter { it.packageName in allowed }.sortedBy { it.label.lowercase(Locale.ROOT) }
    }
    val copyableSuspended = remember(selectableApps) { selectableApps.filter { it.isSuspended }.mapTo(LinkedHashSet()) { it.packageName } }

    AppGroupQbDurationRow(selectedQbMs.longValue, accent) { selectedQbMs.longValue = it }
    if (groups.isEmpty() && !creatingNew.value && editingGroup.value == null) {
        Text("No saved App Groups yet. Create Social, Games, or Study lists for 1-tap blocking.", color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
    groups.forEach { group ->
        AppGroupRow(
            group, labelMap, accent, enabled = isDeviceOwner && !isBusy && !qbApplying.value,
            qbLabel = CooldownManager.formatDurationShort(selectedQbMs.longValue),
            onEdit = { editingGroup.value = group; creatingNew.value = false; feedback.value = null },
            onDelete = { scope.launch { onGroupsUpdated(withContext(Dispatchers.IO) { AppGroupStore.deleteGroup(appContext, group.id) }); feedback.value = "Deleted ${group.name}." to false } },
            onShieldAll = {
                val sanitized = AppGroupMath.sanitizePackages(group.packages, appContext.packageName)
                if (sanitized.isEmpty()) feedback.value = "${group.name} has no blockable apps." to true
                else { onShieldGroupApps(sanitized, defaultAppLockDurationMs); feedback.value = "Shielding ${sanitized.size} app(s) from ${group.name}." to false }
            },
            onQuickBlock = {
                val sanitized = AppGroupMath.sanitizePackages(group.packages, appContext.packageName)
                if (sanitized.isEmpty()) { feedback.value = "${group.name} has no eligible apps." to true; return@AppGroupRow }
                qbApplying.value = true
                scope.launch {
                    val applied = applyGroupQuickBlockOnIo(appContext, sanitized, selectedQbMs.longValue)
                    qbApplying.value = false
                    feedback.value = if (applied > 0) "QuickBlocked $applied app(s) from ${group.name}." to false else "No eligible apps QuickBlocked." to true
                    if (applied > 0) onQuickBlockReconciled()
                }
            }
        )
    }
    val draft = editingGroup.value ?: if (creatingNew.value) AppGroup("ag_${System.currentTimeMillis()}", "", emptySet()) else null
    if (draft != null) {
        AppGroupEditorCard(draft, editingGroup.value != null, selectableApps, copyableSuspended, accent,
            onCancel = { editingGroup.value = null; creatingNew.value = false },
            onSave = { saved ->
                scope.launch {
                    onGroupsUpdated(withContext(Dispatchers.IO) { AppGroupStore.upsertGroup(appContext, saved) })
                    editingGroup.value = null; creatingNew.value = false
                    feedback.value = "Saved '${saved.name}' (${saved.packages.size} apps)." to false
                }
            }
        )
    } else {
        AppGroupChip("+ NEW GROUP", accent, true, Modifier.fillMaxWidth().heightIn(min = 38.dp)) { creatingNew.value = true; editingGroup.value = null; feedback.value = null }
    }
    ShieldFeedbackLine(feedback.value)
}

/** Compact 1-tap row of saved App Group chips for Schedules and Digital Detox pickers. */
@Composable
internal fun AppGroupQuickApplyRow(enabled: Boolean, accent: Color, modifier: Modifier = Modifier, onApplyGroup: (AppGroup) -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val storeVer = AppGroupStore.stateVersion.collectAsState()
    val groups = remember { mutableStateOf<List<AppGroup>>(emptyList()) }
    LaunchedEffect(appContext, storeVer.value) { groups.value = withContext(Dispatchers.IO) { AppGroupStore.loadGroups(appContext) } }
    if (groups.value.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("APP GROUPS (1-TAP ADD)", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            groups.value.forEach { group ->
                AppGroupChip("+ ${group.name} (${group.packages.size})", accent, enabled && group.packages.isNotEmpty()) { onApplyGroup(group) }
            }
        }
    }
}

private suspend fun applyGroupQuickBlockOnIo(appContext: Context, packages: Set<String>, durationMs: Long): Int =
    withContext(Dispatchers.IO) {
        var appliedCount = 0
        for (pkg in packages) {
            if (QuickBlockManager.extendPackageQuickBlock(appContext, pkg, durationMs, QuickBlockSource.MANUAL).applied) appliedCount++
        }
        appliedCount
    }

@Composable
private fun AppGroupQbDurationRow(selectedMs: Long, accent: Color, onSelect: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("QB:", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        GROUP_QB_PRESETS.forEach { (label, ms) ->
            AppGroupChip(label, if (selectedMs == ms) accent else TacticalTokens.TextSecondary, true) { onSelect(ms) }
        }
    }
}

@Composable
private fun AppGroupRow(
    group: AppGroup, labelMap: Map<String, String>, accent: Color, enabled: Boolean, qbLabel: String,
    onEdit: () -> Unit, onDelete: () -> Unit, onShieldAll: () -> Unit, onQuickBlock: () -> Unit
) {
    val labels = remember(group.packages, labelMap) { group.packages.map { labelMap[it] ?: it } }
    val preview = if (labels.isEmpty()) "No apps selected" else labels.take(3).joinToString(", ") + if (labels.size > 3) " +${labels.size - 3}" else ""
    Column(
        Modifier.fillMaxWidth().clip(GroupShape).background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, GroupShape).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("${group.name} (${group.packages.size})", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("EDIT", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable(onClick = onEdit).padding(2.dp))
                Text("DELETE", color = TacticalTokens.AccentLocked, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable(onClick = onDelete).padding(2.dp))
            }
        }
        Text(preview, color = TacticalTokens.TextSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppGroupChip("SHIELD ALL", accent, enabled && group.packages.isNotEmpty(), Modifier.weight(1f), onShieldAll)
            AppGroupChip("QUICKBLOCK ($qbLabel)", TacticalTokens.AccentReset, enabled && group.packages.isNotEmpty(), Modifier.weight(1f), onQuickBlock)
        }
    }
}

@Composable
private fun AppGroupEditorCard(
    initial: AppGroup, isEdit: Boolean, selectableApps: List<InstalledAppItem>, copyableSuspended: Set<String>,
    accent: Color, onCancel: () -> Unit, onSave: (AppGroup) -> Unit
) {
    val name = remember(initial.id) { mutableStateOf(initial.name) }
    val selected = remember(initial.id) { mutableStateOf(initial.packages) }
    val query = remember(initial.id) { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().clip(GroupShape).background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), GroupShape).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(if (isEdit) "EDIT APP GROUP" else "NEW APP GROUP", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppGroupMath.QUICK_NAME_PRESETS.forEach { preset -> AppGroupChip(preset, accent, true, Modifier.weight(1f)) { name.value = preset } }
        }
        OutlinedTextField(value = name.value, onValueChange = { name.value = it.take(AppGroupMath.MAX_NAME_LENGTH) }, singleLine = true, label = { Text("Group Name", fontSize = 10.sp) }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("APPS (${selected.value.size})", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            AppGroupChip("Copy current suspended", accent, copyableSuspended.isNotEmpty()) { selected.value = selected.value + copyableSuspended }
        }
        AppGroupChecklistBox(selectableApps, selected.value, query.value, accent, { query.value = it }) { pkg ->
            selected.value = if (pkg in selected.value) selected.value - pkg else selected.value + pkg
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppGroupChip("CANCEL", TacticalTokens.TextSecondary, true, Modifier.weight(1f), onCancel)
            AppGroupChip("SAVE GROUP", accent, name.value.trim().isNotEmpty(), Modifier.weight(1f)) { onSave(AppGroup(initial.id, name.value.trim(), selected.value)) }
        }
    }
}

@Composable
private fun AppGroupChecklistBox(
    apps: List<InstalledAppItem>, selected: Set<String>, query: String, accent: Color,
    onQueryChange: (String) -> Unit, onToggle: (String) -> Unit
) {
    val q = query.trim().lowercase(Locale.ROOT)
    val filtered = remember(apps, q) {
        if (q.isEmpty()) apps else apps.filter { it.label.lowercase(Locale.ROOT).contains(q) || it.packageName.lowercase(Locale.ROOT).contains(q) }
    }
    OutlinedTextField(value = query, onValueChange = onQueryChange, singleLine = true, placeholder = { Text("Filter installed apps...", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }, modifier = Modifier.fillMaxWidth())
    Column(Modifier.fillMaxWidth().heightIn(max = 170.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        filtered.forEach { app ->
            val checked = app.packageName in selected
            Row(
                Modifier.fillMaxWidth().clip(GroupShape).background(if (checked) accent.copy(alpha = 0.14f) else TacticalTokens.BgCanvas)
                    .border(TacticalTokens.BorderWidth, if (checked) accent else TacticalTokens.BorderHairline, GroupShape)
                    .clickable { onToggle(app.packageName) }.padding(horizontal = 8.dp, vertical = 6.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically
            ) {
                Text(app.label, color = TacticalTokens.TextPrimary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (checked) "[ON]" else "[  ]", color = if (checked) accent else TacticalTokens.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun AppGroupChip(text: String, color: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.heightIn(min = 32.dp).clip(GroupShape)
            .background(if (enabled) color.copy(alpha = 0.12f) else TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, if (enabled) color.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, GroupShape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (enabled) color else TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
