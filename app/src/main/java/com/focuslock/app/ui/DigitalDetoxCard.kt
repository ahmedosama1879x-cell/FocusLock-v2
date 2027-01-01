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
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.DetoxLockSources
import com.focuslock.app.DetoxNotificationListenerService
import com.focuslock.app.DigitalDetoxLauncherHelper
import com.focuslock.app.DigitalDetoxManager
import com.focuslock.app.DigitalDetoxStore
import com.focuslock.app.InstalledAppItem
import com.focuslock.app.QuickBlockManager
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.domain.DurationInputMath
import com.focuslock.app.ui.components.PixelCrownSprite
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DETOX_START_PRESETS = listOf(
    DetoxDurationPreset("30m", 30L * 60L * 1_000L),
    DetoxDurationPreset("1h", 60L * 60L * 1_000L),
    DetoxDurationPreset("2h", 120L * 60L * 1_000L),
    DetoxDurationPreset("4h", 240L * 60L * 1_000L),
    DetoxDurationPreset("8h", 480L * 60L * 1_000L),
    DetoxDurationPreset("12h", 720L * 60L * 1_000L)
)

/**
 * Cockpit card for M19A Digital Detox Mode (Whitelist Phone Lockdown + Custom Notification Mute).
 * Placed directly below [QuickBlockSection].
 */
@Composable
fun DigitalDetoxCard(
    context: Context,
    isDeviceOwner: Boolean,
    installedApps: List<InstalledAppItem>,
    onDetoxReconciled: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val detoxVersion = DigitalDetoxManager.stateVersion.collectAsState()
    val qbVersion = QuickBlockManager.stateVersion.collectAsState()
    val resumeTickState = remember { mutableIntStateOf(0) }

    val sessionState = remember { mutableStateOf(DigitalDetoxManager.getSessionState(appContext)) }
    val configState = remember { mutableStateOf(DigitalDetoxManager.getSavedConfig(appContext)) }
    val lockSourcesState = remember { mutableStateOf(DetoxLockSources()) }
    val selectableAppsState = remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    val notifAccessState = remember { mutableStateOf(DetoxNotificationListenerService.isNotificationListenerEnabled(appContext)) }
    val homePinStatusState = remember { mutableStateOf(DigitalDetoxLauncherHelper.getDetoxHomePinStatus(appContext)) }

    val selectedDurationMsState = remember { mutableLongStateOf(DigitalDetoxMath.DEFAULT_DURATION_MS) }
    val nowWallMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val whitelistExpandedState = remember { mutableStateOf(false) }
    val notifPickerExpandedState = remember { mutableStateOf(false) }
    val confirmDialogOpenState = remember { mutableStateOf(false) }
    val isApplyingState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<String?>(null) }
    val feedbackErrorState = remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumeTickState.intValue += 1 }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(appContext, detoxVersion.value, qbVersion.value, resumeTickState.intValue, installedApps.size) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                DigitalDetoxManager.getSessionState(appContext) to DigitalDetoxManager.getSavedConfig(appContext),
                DigitalDetoxManager.getLockSourcesSnapshot(appContext) to DigitalDetoxStore.loadSelectableLaunchableApps(appContext),
                DetoxNotificationListenerService.isNotificationListenerEnabled(appContext) to DigitalDetoxLauncherHelper.getDetoxHomePinStatus(appContext)
            )
        }
        sessionState.value = loaded.first.first
        configState.value = loaded.first.second
        lockSourcesState.value = loaded.second.first
        selectableAppsState.value = loaded.second.second
        notifAccessState.value = loaded.third.first
        homePinStatusState.value = loaded.third.second
        nowWallMsState.longValue = System.currentTimeMillis()
    }

    val session = sessionState.value
    val config = configState.value
    val isActive = DigitalDetoxMath.isActiveAt(session, nowWallMsState.longValue)

    LaunchedEffect(session.active, session.endTimeMs) {
        if (!session.active) return@LaunchedEffect
        while (true) {
            val nowWall = System.currentTimeMillis()
            nowWallMsState.longValue = nowWall
            val rem = DigitalDetoxMath.remainingMs(session, nowWall)
            if (rem <= 0L) {
                sessionState.value = withContext(Dispatchers.IO) {
                    DigitalDetoxManager.reconcile(appContext)
                    DigitalDetoxManager.getSessionState(appContext)
                }
                nowWallMsState.longValue = System.currentTimeMillis()
                onDetoxReconciled()
                break
            }
            delay(minOf(1_000L, rem.coerceAtLeast(1L)))
        }
    }

    val mood = if (isActive) HudMood.LOCKED else HudMood.RESET
    val accent = LocalTacticalPalette.current.accentFor(mood)
    val selectedPresetLabel = DurationInputMath.formatDurationCompact(selectedDurationMsState.longValue)
    val remainingMs = DigitalDetoxMath.remainingMs(session, nowWallMsState.longValue)
    val atMaxCap = remainingMs >= DigitalDetoxMath.MAX_DURATION_MS - 1_000L

    fun persistConfig(
        nextWhitelist: Set<String> = config.whitelistPackages,
        nextNotifs: Set<String> = config.allowedNotificationPackages,
        nextMute: Boolean = config.muteNotificationsEnabled,
        nextCustomized: Boolean = config.allowedNotificationsCustomized
    ) {
        val syncedNotifs = if (nextCustomized) nextNotifs else nextWhitelist
        configState.value = config.copy(nextWhitelist, syncedNotifs, nextMute, nextCustomized)
        scope.launch(Dispatchers.IO) {
            DigitalDetoxManager.saveConfig(appContext, nextWhitelist, syncedNotifs, nextMute, nextCustomized)
        }
    }

    if (confirmDialogOpenState.value) {
        DigitalDetoxConfirmDialog(
            durationLabel = selectedPresetLabel,
            whitelistCount = config.whitelistPackages.size,
            muteEnabled = config.muteNotificationsEnabled,
            allowedNotifCount = config.allowedNotificationPackages.size,
            onDismiss = { confirmDialogOpenState.value = false },
            onConfirmStart = {
                confirmDialogOpenState.value = false
                isApplyingState.value = true
                feedbackState.value = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        DigitalDetoxManager.startDetoxSession(
                            appContext, selectedDurationMsState.longValue,
                            config.whitelistPackages, config.allowedNotificationPackages, config.muteNotificationsEnabled
                        )
                    }
                    isApplyingState.value = false
                    sessionState.value = res.session
                    nowWallMsState.longValue = System.currentTimeMillis()
                    feedbackErrorState.value = !res.applied
                    feedbackState.value = res.message
                    if (res.applied) {
                        whitelistExpandedState.value = false
                        notifPickerExpandedState.value = false
                        onDetoxReconciled()
                        DigitalDetoxManager.launchOverlayActivity(appContext)
                    }
                }
            }
        )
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
                    else PixelCrownSprite(accent, Modifier.size(16.dp))
                    Text("DIGITAL DETOX", color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DetoxCardBadge(if (isActive) "ZERO-MERCY ACTIVE" else "WHITELIST LOCK", accent)
            }

            if (isActive) {
                ActiveDetoxBody(
                    appContext = appContext, remainingMs = remainingMs,
                    mutedEnabled = session.muteNotificationsEnabled, mutedCount = session.mutedNotificationCount,
                    homePinStatus = homePinStatusState.value,
                    notifAccessGranted = notifAccessState.value,
                    activeWhitelist = session.whitelistPackages, atMaxCap = atMaxCap,
                    isApplying = isApplyingState.value, accent = accent,
                    onOpenScreen = { DigitalDetoxManager.launchOverlayActivity(appContext) },
                    onGrantNotificationAccess = {
                        runCatching { appContext.startActivity(DetoxNotificationListenerService.buildNotificationAccessSettingsIntent()) }
                    },
                    onExtend = { deltaMs ->
                        isApplyingState.value = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { DigitalDetoxManager.extendDetoxSession(appContext, deltaMs) }
                            sessionState.value = res.session; nowWallMsState.longValue = System.currentTimeMillis()
                            feedbackErrorState.value = !res.applied; feedbackState.value = res.message; isApplyingState.value = false
                        }
                    },
                    onRemoveMidSession = { pkg ->
                        isApplyingState.value = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { DigitalDetoxManager.removeWhitelistPackageMidSession(appContext, pkg) }
                            sessionState.value = res.session; feedbackErrorState.value = !res.applied
                            feedbackState.value = res.message; isApplyingState.value = false
                            if (res.applied) onDetoxReconciled()
                        }
                    }
                )
            } else {
                DETOX_START_PRESETS.chunked(3).forEach { rowPresets ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowPresets.forEach { preset ->
                            val selected = selectedDurationMsState.longValue == preset.durationMs
                            Box(
                                modifier = Modifier.weight(1f).heightIn(min = 42.dp).clip(DetoxCardShape)
                                    .background(if (selected) accent.copy(alpha = 0.16f) else TacticalTokens.BgElevated)
                                    .border(TacticalTokens.BorderWidth, if (selected) accent else TacticalTokens.BorderHairline, DetoxCardShape)
                                    .clickable(enabled = !isApplyingState.value) { selectedDurationMsState.longValue = preset.durationMs; feedbackState.value = null },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(preset.label, color = if (selected) accent else TacticalTokens.TextSecondary, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
                CustomDurationInputRow(
                    label = "CUSTOM (15m–24h)", durationMs = selectedDurationMsState.longValue,
                    minDurationMs = DigitalDetoxMath.MIN_DURATION_MS, maxDurationMs = DigitalDetoxMath.MAX_DURATION_MS,
                    enabled = !isApplyingState.value, accent = accent,
                    onApplyDurationMs = { nextMs -> selectedDurationMsState.longValue = nextMs; feedbackState.value = null }
                )

                DetoxExpanderBar("WHITELIST APPS (${config.whitelistPackages.size} ALLOWED)", if (whitelistExpandedState.value) "HIDE" else "PICK", accent) {
                    whitelistExpandedState.value = !whitelistExpandedState.value
                }
                if (whitelistExpandedState.value) {
                    DigitalDetoxWhitelistPicker(
                        apps = selectableAppsState.value, selectedPackages = config.whitelistPackages,
                        lockSources = lockSourcesState.value, accent = accent, isApplying = isApplyingState.value,
                        onTogglePackage = { pkg -> persistConfig(nextWhitelist = if (pkg in config.whitelistPackages) config.whitelistPackages - pkg else config.whitelistPackages + pkg) },
                        onAddPackages = { pkgs -> persistConfig(nextWhitelist = config.whitelistPackages + pkgs) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().clip(DetoxCardShape).background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, DetoxCardShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("CUSTOM NOTIFICATION MUTE", color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text(if (config.muteNotificationsEnabled) "Mutes non-allowed apps until 00:00" else "Notifications left untouched", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    }
                    Switch(checked = config.muteNotificationsEnabled, onCheckedChange = { persistConfig(nextMute = it) }, enabled = !isApplyingState.value)
                }

                if (config.muteNotificationsEnabled) {
                    if (!notifAccessState.value) {
                        Box(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(DetoxCardShape)
                                .background(TacticalTokens.AccentReset.copy(alpha = 0.14f))
                                .border(TacticalTokens.BorderWidth, TacticalTokens.AccentReset, DetoxCardShape)
                                .clickable { runCatching { appContext.startActivity(DetoxNotificationListenerService.buildNotificationAccessSettingsIntent()) } }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("GRANT NOTIFICATION ACCESS", color = TacticalTokens.AccentReset, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                    DetoxExpanderBar("ALLOWED NOTIFICATIONS (${config.allowedNotificationPackages.size} APPS + CALLS/ALARMS)", if (notifPickerExpandedState.value) "HIDE" else "EDIT", accent) {
                        notifPickerExpandedState.value = !notifPickerExpandedState.value
                    }
                    if (notifPickerExpandedState.value) {
                        DigitalDetoxNotificationPicker(
                            apps = selectableAppsState.value, allowedPackages = config.allowedNotificationPackages,
                            accent = accent, isApplying = isApplyingState.value,
                            onResetToWhitelist = { persistConfig(nextNotifs = config.whitelistPackages, nextCustomized = false) },
                            onTogglePackage = { pkg -> persistConfig(nextNotifs = if (pkg in config.allowedNotificationPackages) config.allowedNotificationPackages - pkg else config.allowedNotificationPackages + pkg, nextCustomized = true) },
                            onAddPackages = { pkgs -> persistConfig(nextNotifs = config.allowedNotificationPackages + pkgs, nextCustomized = true) }
                        )
                    }
                }

                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(DetoxCardShape)
                        .background(if (isApplyingState.value) TacticalTokens.BgElevated else accent.copy(alpha = 0.18f))
                        .border(TacticalTokens.BorderWidth, if (isApplyingState.value) TacticalTokens.BorderHairline else accent, DetoxCardShape)
                        .clickable(enabled = !isApplyingState.value) {
                            if (!isDeviceOwner) { feedbackErrorState.value = true; feedbackState.value = "Device Owner is inactive — cannot start Digital Detox." }
                            else confirmDialogOpenState.value = true
                        }.padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (isApplyingState.value) "STARTING DIGITAL DETOX..." else "START DIGITAL DETOX ($selectedPresetLabel)", color = if (isApplyingState.value) TacticalTokens.TextMuted else accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
            }

            DetoxSchedulesSection(
                appContext = appContext,
                isDeviceOwner = isDeviceOwner,
                accent = accent,
                onSchedulesChanged = onDetoxReconciled
            )

            feedbackState.value?.let { msg ->
                Text(msg, color = if (feedbackErrorState.value) TacticalTokens.AccentLocked else TacticalTokens.AccentReady, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
