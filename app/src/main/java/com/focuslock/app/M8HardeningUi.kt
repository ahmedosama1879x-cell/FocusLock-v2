package com.focuslock.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun WebViewShieldConfigPanel(
    status: WebViewShieldStatus,
    isLocked: Boolean,
    isBusy: Boolean,
    syncNotice: String?,
    onResyncNow: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isLocked) Color(0xFF1D1318) else BgSurfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "Targets eligible installed user & updated apps via non-destructive restriction merge (skips Play Store, GMS, Gemini, Chrome, Settings & core system apps).",
            color = TextSecondary,
            fontSize = 10.sp
        )
        Text(
            text = "Rules pushed: ${status.effectiveBlockRuleCount} block / ${status.effectiveAllowRuleCount} allow + DoH off (mirrors Chrome Policy Lock, strips chrome://*).",
            color = TextMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        if (!syncNotice.isNullOrBlank()) {
            Text(
                text = syncNotice,
                color = AccentGreen,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        if (status.isArmed) {
            OutlinedButton(
                onClick = onResyncNow,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Re-Sync WebView Policies Now", fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun OemEscapeConfigPanel(
    candidates: List<OemEscapeCandidate>,
    isShieldLocked: Boolean,
    isBusy: Boolean,
    onUpdateSelectedPackages: (Set<String>) -> Unit
) {
    val expandedState = rememberSaveable { mutableStateOf(false) }
    val selectedSet = remember(candidates) {
        candidates.filter { it.isSelected }.map { it.packageName }.toSet()
    }
    val safeCorePackages = remember(candidates) {
        candidates.filter { it.isInstalled && it.cautionTag == null }.map { it.packageName }.toSet()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isShieldLocked) Color(0xFF1D1318) else BgSurfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expandedState.value = !expandedState.value },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "One UI 7 Escape-Hatch Apps (${selectedSet.size}/${candidates.size})",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isShieldLocked) {
                    LockSmallTag(
                        text = "ONE-WAY",
                        textColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }
            }
            Text(
                text = if (expandedState.value) "[HIDE]" else "[EXPAND]",
                color = AccentAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        if (expandedState.value) {
            Text(
                text = if (isShieldLocked) {
                    "Monotonic mode active: checking a new app hides it immediately. Already-hidden apps cannot be unchecked until cooldown finishes."
                } else {
                    "Only installed curated escape hatches are shown. Critical system, Settings, WebView, GMS, Device Care & IME packages are never listed."
                },
                color = if (isShieldLocked) AccentAmber else TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )

            if (!isShieldLocked && candidates.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onUpdateSelectedPackages(selectedSet + safeCorePackages) },
                        enabled = !isBusy && safeCorePackages.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Select Safe Core", fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { onUpdateSelectedPackages(emptySet()) },
                        enabled = !isBusy && selectedSet.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clear", fontSize = 11.sp, maxLines = 1)
                    }
                }
            }

            if (candidates.isEmpty()) {
                Text(
                    text = "No curated One UI 7 escape-hatch packages detected on this device.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (item in candidates) {
                        val rowLocked = isShieldLocked && item.isSelected
                        val rowInteractable = !isBusy && !rowLocked
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        rowLocked -> Color(0xFF26171C)
                                        item.isSelected -> Color(0xFF23293A)
                                        else -> BgSurface
                                    }
                                )
                                .clickable(enabled = rowInteractable) {
                                    val next = if (item.isSelected) {
                                        selectedSet - item.packageName
                                    } else {
                                        selectedSet + item.packageName
                                    }
                                    onUpdateSelectedPackages(next)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = item.isSelected,
                                enabled = rowInteractable,
                                onCheckedChange = if (rowInteractable) {
                                    { checked ->
                                        val next = if (checked) {
                                            selectedSet + item.packageName
                                        } else {
                                            selectedSet - item.packageName
                                        }
                                        onUpdateSelectedPackages(next)
                                    }
                                } else {
                                    null
                                }
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = item.label,
                                        color = if (rowLocked) TextSecondary else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (item.cautionTag != null) {
                                        LockSmallTag(
                                            text = item.cautionTag,
                                            textColor = AccentAmber,
                                            bgColor = Color(0xFF2B2418)
                                        )
                                    }
                                    if (rowLocked) {
                                        LockSmallTag(
                                            text = "LOCKED",
                                            textColor = AccentRed,
                                            bgColor = Color(0xFF3A1A20)
                                        )
                                    }
                                }
                                Text(
                                    text = item.packageName,
                                    color = TextMuted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class OneUiPersistenceLiveState(
    val ignoringBatteryOptimizations: Boolean = false,
    val shortcutBoundToFocusLock: Boolean = false,
    val shortcutDetail: String = ""
)

private fun readOneUiPersistenceState(
    context: Context,
    packageName: String
): OneUiPersistenceLiveState {
    val ignoringBattery = runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(packageName) == true
    }.getOrDefault(false)

    val cr = context.contentResolver
    val sideTarget = runCatching {
        Settings.Secure.getString(cr, "accessibility_shortcut_target_service")
    }.getOrNull().orEmpty()
    val buttonTarget = runCatching {
        Settings.Secure.getString(cr, "accessibility_button_targets")
    }.getOrNull().orEmpty()

    val sideBound = sideTarget.contains(packageName, ignoreCase = true)
    val buttonBound = buttonTarget.contains(packageName, ignoreCase = true)
    val detail = when {
        sideBound && buttonBound -> "Hardware + Accessibility button shortcuts bound!"
        sideBound -> "Side+VolUp / VolUp+VolDown shortcut bound!"
        buttonBound -> "Accessibility floating button shortcut bound!"
        else -> ""
    }
    return OneUiPersistenceLiveState(
        ignoringBatteryOptimizations = ignoringBattery,
        shortcutBoundToFocusLock = sideBound || buttonBound,
        shortcutDetail = detail
    )
}

@Composable
internal fun OneUiPersistenceChecklistCard(
    packageName: String
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val liveStateHolder = remember(packageName) {
        mutableStateOf(readOneUiPersistenceState(context, packageName))
    }
    val expandedState = rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, packageName) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                liveStateHolder.value = readOneUiPersistenceState(context, packageName)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val live = liveStateHolder.value
    val showExpanded = expandedState.value || live.shortcutBoundToFocusLock

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expandedState.value = !expandedState.value },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "ONE UI 7 PERSISTENCE CHECKLIST",
                    color = TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (live.shortcutBoundToFocusLock) {
                    LockSmallTag(
                        text = "SHORTCUT!",
                        textColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                } else if (!live.ignoringBatteryOptimizations) {
                    LockSmallTag(
                        text = "BATTERY",
                        textColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                } else {
                    LockSmallTag(
                        text = "OK",
                        textColor = AccentGreen,
                        bgColor = Color(0xFF1A2B22)
                    )
                }
            }
            Text(
                text = if (showExpanded) "[HIDE]" else "[EXPAND]",
                color = AccentAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Battery Mode",
                color = TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = if (live.ignoringBatteryOptimizations) "UNRESTRICTED" else "OPTIMIZED — SET UNRESTRICTED",
                color = if (live.ignoringBatteryOptimizations) AccentGreen else AccentAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Accessibility Shortcut",
                color = TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = if (live.shortcutBoundToFocusLock) "BOUND (UNSAFE)" else "UNBOUND (SAFE)",
                color = if (live.shortcutBoundToFocusLock) AccentRed else AccentGreen,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        if (live.shortcutBoundToFocusLock) {
            BatchNoticeBox(
                text = "WARNING: ${live.shortcutDetail} Hardware keys could disable FocusLock Guard. Unbind in Accessibility -> Installed apps -> FocusLock Guard.",
                accentColor = AccentRed,
                bgColor = Color(0xFF3A1A20)
            )
        }

        if (showExpanded) {
            Spacer(modifier = Modifier.height(2.dp))
            val items = listOf(
                "1. App info -> Battery -> Unrestricted",
                "2. Device Care -> Background usage limits -> Put unused apps to sleep: OFF",
                "3. Device Care -> Background usage limits -> Never auto sleeping apps: add FocusLock & Focus Launcher",
                "4. Device Care -> Auto optimization -> Auto restart: OFF (prevents silent midnight resets)",
                "5. Settings -> Apps -> FocusLock -> Remove permissions if app isn't used: OFF",
                "6. Accessibility -> FocusLock Guard -> Shortcut: OFF (never bind Side+VolUp)"
            )
            for (line in items) {
                Text(
                    text = line,
                    color = TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            OutlinedButton(
                onClick = {
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open FocusLock App Info & Battery", fontSize = 12.sp)
            }
        }
    }
}
