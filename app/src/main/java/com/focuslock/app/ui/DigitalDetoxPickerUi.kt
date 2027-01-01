package com.focuslock.app.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.DetoxLockSources
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.domain.WhitelistPickerStatus
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale

private val PickerShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Whitelist App Picker for Digital Detox Mode.
 * Enforces strict Union-of-Locks visibility by clearly badging and disabling any app
 * locked by Shields (`LOCKED BY SHIELDS`), QuickBlock (`LOCKED BY QUICKBLOCK`), or Schedules.
 */
@Composable
internal fun DigitalDetoxWhitelistPicker(
    apps: List<InstalledAppItem>,
    selectedPackages: Set<String>,
    lockSources: DetoxLockSources,
    accent: Color,
    isApplying: Boolean,
    onTogglePackage: (String) -> Unit,
    onAddPackages: (Set<String>) -> Unit = {}
) {
    val searchState = remember { mutableStateOf("") }
    val query = searchState.value.trim().lowercase(Locale.ROOT)
    val installedPkgSet = remember(apps) { apps.mapTo(HashSet()) { it.packageName } }
    val filtered = remember(apps, query) {
        if (query.isEmpty()) apps
        else apps.filter { it.label.lowercase(Locale.ROOT).contains(query) || it.packageName.lowercase(Locale.ROOT).contains(query) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PickerShape)
            .background(TacticalTokens.BgCanvas)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PickerShape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "Phone / Dialer, Alarms & FocusLock stay available automatically.",
            color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace
        )
        AppGroupQuickApplyRow(enabled = !isApplying, accent = accent) { group ->
            val allowed = group.packages.filterTo(LinkedHashSet()) { pkg ->
                pkg in installedPkgSet && DigitalDetoxMath.computeWhitelistPickerStatus(
                    pkg, lockSources.manualSuspendedPackages,
                    lockSources.quickBlockActivePackages, lockSources.scheduleActivePackages
                ) == WhitelistPickerStatus.AVAILABLE
            }
            if (allowed.isNotEmpty()) onAddPackages(allowed)
        }
        OutlinedTextField(
            value = searchState.value,
            onValueChange = { searchState.value = it },
            singleLine = true,
            placeholder = { Text("Filter apps...", fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
            modifier = Modifier.fillMaxWidth()
        )
        if (filtered.isEmpty()) {
            Text("No matching apps found.", color = TacticalTokens.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 210.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                filtered.forEach { app ->
                    val status = DigitalDetoxMath.computeWhitelistPickerStatus(
                        app.packageName, lockSources.manualSuspendedPackages,
                        lockSources.quickBlockActivePackages, lockSources.scheduleActivePackages
                    )
                    val locked = status != WhitelistPickerStatus.AVAILABLE
                    val isSelected = !locked && app.packageName in selectedPackages
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = TacticalTokens.MinTouchTarget)
                            .clip(PickerShape)
                            .background(when { locked -> TacticalTokens.BgSurface; isSelected -> accent.copy(alpha = 0.14f); else -> TacticalTokens.BgElevated })
                            .border(TacticalTokens.BorderWidth, if (isSelected) accent else TacticalTokens.BorderHairline, PickerShape)
                            .clickable(enabled = !isApplying && !locked) { onTogglePackage(app.packageName) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(app.label, color = if (locked) TacticalTokens.TextMuted else TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(app.packageName, color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        when (status) {
                            WhitelistPickerStatus.LOCKED_BY_SHIELDS -> PickerStatusBadge("LOCKED BY SHIELDS", TacticalTokens.AccentLocked)
                            WhitelistPickerStatus.LOCKED_BY_QUICKBLOCK -> PickerStatusBadge("LOCKED BY QUICKBLOCK", TacticalTokens.AccentShield)
                            WhitelistPickerStatus.LOCKED_BY_SCHEDULE -> PickerStatusBadge("LOCKED BY SCHEDULE", TacticalTokens.AccentReset)
                            WhitelistPickerStatus.AVAILABLE -> Text(
                                text = if (isSelected) "[ALLOW]" else "[  ]",
                                color = if (isSelected) accent else TacticalTokens.TextMuted,
                                fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Custom Allowed Notifications picker for Digital Detox Mode (editable before starting). */
@Composable
internal fun DigitalDetoxNotificationPicker(
    apps: List<InstalledAppItem>,
    allowedPackages: Set<String>,
    accent: Color,
    isApplying: Boolean,
    onResetToWhitelist: () -> Unit,
    onTogglePackage: (String) -> Unit,
    onAddPackages: (Set<String>) -> Unit = {}
) {
    val searchState = remember { mutableStateOf("") }
    val query = searchState.value.trim().lowercase(Locale.ROOT)
    val installedPkgSet = remember(apps) { apps.mapTo(HashSet()) { it.packageName } }
    val filtered = remember(apps, query) {
        if (query.isEmpty()) apps
        else apps.filter { it.label.lowercase(Locale.ROOT).contains(query) || it.packageName.lowercase(Locale.ROOT).contains(query) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PickerShape)
            .background(TacticalTokens.BgCanvas)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PickerShape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("Calls, Alarms & FocusLock are always exempt.", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            Text(
                text = "SYNC WHITELIST",
                color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                modifier = Modifier.clickable(enabled = !isApplying, onClick = onResetToWhitelist).padding(start = 8.dp, top = 4.dp, bottom = 4.dp)
            )
        }
        AppGroupQuickApplyRow(enabled = !isApplying, accent = accent) { group ->
            val matched = group.packages.filterTo(LinkedHashSet()) { it in installedPkgSet }
            if (matched.isNotEmpty()) onAddPackages(matched)
        }
        OutlinedTextField(
            value = searchState.value,
            onValueChange = { searchState.value = it },
            singleLine = true,
            placeholder = { Text("Filter notification apps...", fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
            modifier = Modifier.fillMaxWidth()
        )
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            filtered.forEach { app ->
                val allowed = app.packageName in allowedPackages
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(PickerShape)
                        .background(if (allowed) accent.copy(alpha = 0.14f) else TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, if (allowed) accent else TacticalTokens.BorderHairline, PickerShape)
                        .clickable(enabled = !isApplying) { onTogglePackage(app.packageName) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(app.label, color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = if (allowed) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(if (allowed) "[NOTIFY]" else "[MUTE]", color = if (allowed) accent else TacticalTokens.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun PickerStatusBadge(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .clip(PickerShape)
            .background(accent.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), PickerShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = accent, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
}
