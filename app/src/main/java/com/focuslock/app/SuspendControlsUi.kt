package com.focuslock.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.focuslock.app.domain.ScheduleMath
import com.focuslock.app.domain.ScheduleRule
import com.focuslock.app.ui.components.AnthemInlayStrip
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SuspendControlShape = RoundedCornerShape(TacticalTokens.CardRadius)

@Composable
private fun SuspendStatusPill(
    text: String,
    textColor: Color,
    borderColor: Color,
    bgColor: Color
) {
    Text(
        text = text,
        color = textColor,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(SuspendControlShape)
            .background(bgColor)
            .border(TacticalTokens.BorderWidth, borderColor, SuspendControlShape)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
internal fun SuspendAppsTab(
    isDeviceOwner: Boolean,
    isInitialLoading: Boolean,
    isRefreshing: Boolean,
    showSystemApps: Boolean,
    searchQuery: String,
    showSuspendedOnly: Boolean,
    packageName: String,
    apps: List<InstalledAppItem>,
    hiddenPackages: Set<String>,
    busyPackages: Set<String>,
    isBatchAppMutating: Boolean,
    defaultAppLockDurationMs: Long,
    preferredDurations: Map<String, Long>,
    armedDurations: Map<String, Long>,
    pendingCooldowns: Map<String, PendingCooldown>,
    cooldownRemainingByKey: Map<String, Long>,
    isBrowserLockArmed: Boolean,
    managedSecondaryBrowserPackages: Set<String>,
    onSearchQueryChange: (String) -> Unit,
    onToggleShowSuspendedOnly: () -> Unit,
    onToggleShowSystem: () -> Unit,
    onApplyDefaultAppDuration: (Long) -> Unit,
    onBatchLockOrRatchetApps: (Set<String>, Long, Boolean) -> Unit,
    onStartCooldownForAllLocked: () -> Unit,
    onSelectUnlockedAppDuration: (String, Long) -> Unit,
    onRatchetAppDurationUp: (String, Long, Boolean) -> Unit,
    onLockAppWithBrowserTimer: (InstalledAppItem, Long) -> Unit,
    onToggleSuspend: (InstalledAppItem, Boolean) -> Unit,
    onToggleFreeze: (InstalledAppItem, Boolean) -> Unit,
    onConfirmAppCooldownUnlock: (InstalledAppItem, Boolean) -> Unit,
    onCancelAppCooldown: (String, Boolean) -> Unit,
    onScheduleReconciled: () -> Unit = {},
    expandOvernightRequestNonce: Int = 0,
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current.applicationContext
    val palette = LocalTacticalPalette.current
    val dialerExpandedState = rememberSaveable { mutableStateOf(false) }
    val dialerDurationMsState = rememberSaveable(defaultAppLockDurationMs) {
        mutableLongStateOf(defaultAppLockDurationMs)
    }
    val batchSelectModeState = rememberSaveable { mutableStateOf(false) }
    val batchActionSuspendState = rememberSaveable { mutableStateOf(true) }
    val selectedPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val expandedRowDialersState = remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val scheduleRefreshTickState = remember { mutableIntStateOf(0) }
    val nightTargetPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val qbStateVersion = QuickBlockManager.stateVersion.collectAsState()
    val quickBlockActivePackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val detoxStateVersion = DigitalDetoxManager.stateVersion.collectAsState()
    val detoxActivePackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(appContext, scheduleRefreshTickState.intValue, expandOvernightRequestNonce) {
        nightTargetPackagesState.value = withContext(Dispatchers.IO) {
            WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
        }
    }

    LaunchedEffect(appContext, qbStateVersion.value, scheduleRefreshTickState.intValue) {
        quickBlockActivePackagesState.value = withContext(Dispatchers.IO) {
            QuickBlockManager.getActivePackages(appContext)
        }
    }

    LaunchedEffect(appContext, detoxStateVersion.value, scheduleRefreshTickState.intValue) {
        detoxActivePackagesState.value = withContext(Dispatchers.IO) {
            DigitalDetoxManager.getActiveOwnedPackages(appContext)
        }
    }

    val quickBlockActivePackages = quickBlockActivePackagesState.value
    val detoxActivePackages = detoxActivePackagesState.value
    fun isQuickBlockOnly(pkg: String): Boolean {
        val suspendKey = CooldownManager.appSuspendLockKey(pkg)
        return quickBlockActivePackages.contains(pkg) &&
            !armedDurations.containsKey(suspendKey) &&
            !pendingCooldowns.containsKey(suspendKey)
    }

    fun isDetoxOnly(pkg: String): Boolean {
        val suspendKey = CooldownManager.appSuspendLockKey(pkg)
        return detoxActivePackages.contains(pkg) &&
            !quickBlockActivePackages.contains(pkg) &&
            !armedDurations.containsKey(suspendKey) &&
            !pendingCooldowns.containsKey(suspendKey)
    }

    fun isNonManualAutoOwned(pkg: String): Boolean = isQuickBlockOnly(pkg) || isDetoxOnly(pkg)

    val suspendedCount = remember(apps, quickBlockActivePackages, detoxActivePackages, armedDurations, pendingCooldowns) {
        apps.count { it.isSuspended && !isNonManualAutoOwned(it.packageName) }
    }

    val filteredApps = remember(apps, searchQuery, showSuspendedOnly, quickBlockActivePackages, detoxActivePackages, armedDurations, pendingCooldowns) {
        val q = searchQuery.trim().lowercase()
        apps.filter { app ->
            val matchesFilter = !showSuspendedOnly || (app.isSuspended && !isNonManualAutoOwned(app.packageName)) || app.isHidden
            val matchesQuery = q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    val availablePackageSet = remember(apps) {
        apps.map { it.packageName }.toSet()
    }
    val effectiveSelectedPackages = remember(selectedPackagesState.value, availablePackageSet) {
        selectedPackagesState.value.intersect(availablePackageSet)
    }

    val eligibleCooldownQueueCount = remember(
        apps,
        isBrowserLockArmed,
        managedSecondaryBrowserPackages,
        quickBlockActivePackages,
        detoxActivePackages,
        armedDurations,
        pendingCooldowns
    ) {
        var count = 0
        for (app in apps) {
            val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
            val freezeKey = CooldownManager.appFreezeLockKey(app.packageName)
            val browserManaged = isBrowserLockArmed &&
                managedSecondaryBrowserPackages.contains(app.packageName)
            val hasUserSuspend = app.isSuspended &&
                !isNonManualAutoOwned(app.packageName) &&
                (!browserManaged || armedDurations.containsKey(suspendKey))
            if (hasUserSuspend && !pendingCooldowns.containsKey(suspendKey)) {
                count++
            }
            if (app.isHidden && !pendingCooldowns.containsKey(freezeKey)) {
                count++
            }
        }
        count
    }

    val totalLockedCount = remember(
        apps,
        isBrowserLockArmed,
        managedSecondaryBrowserPackages,
        quickBlockActivePackages,
        detoxActivePackages,
        armedDurations,
        pendingCooldowns
    ) {
        var count = 0
        for (app in apps) {
            val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
            val browserManaged = isBrowserLockArmed &&
                managedSecondaryBrowserPackages.contains(app.packageName)
            if ((app.isSuspended && !isNonManualAutoOwned(app.packageName) && (!browserManaged || armedDurations.containsKey(suspendKey))) ||
                app.isHidden
            ) {
                count++
            }
        }
        count
    }

    val controlsDisabled = isBatchAppMutating || busyPackages.isNotEmpty()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp)
    ) {
        if (!isDeviceOwner) {
            item(key = "do_banner", contentType = "banner") {
                InfoBanner(
                    title = "Device Owner Required for App Suspension",
                    body = "Read-only preview. When ready to switch from OwnDroid:\nadb shell dpm set-device-owner $packageName/.DeviceOwnerReceiver",
                    accentColor = AccentAmber
                )
            }
        }

        item(key = "overnight_schedule", contentType = "overnight_schedule") {
            OvernightScheduleCard(
                apps = apps,
                isBusy = controlsDisabled,
                isBrowserLockArmed = isBrowserLockArmed,
                managedSecondaryBrowserPackages = managedSecondaryBrowserPackages,
                armedDurations = armedDurations,
                onScheduleReconciled = {
                    scheduleRefreshTickState.intValue++
                    onScheduleReconciled()
                },
                expandRequestNonce = expandOvernightRequestNonce
            )
        }

        item(key = "universal_dialer", contentType = "universal_dialer") {
            UniversalAppDialerCard(
                expanded = dialerExpandedState.value,
                defaultAppLockDurationMs = defaultAppLockDurationMs,
                dialerDurationMs = dialerDurationMsState.longValue,
                batchSelectMode = batchSelectModeState.value,
                batchActionSuspend = batchActionSuspendState.value,
                selectedPackages = effectiveSelectedPackages,
                apps = apps,
                isDeviceOwner = isDeviceOwner,
                isBusy = controlsDisabled,
                isBrowserLockArmed = isBrowserLockArmed,
                managedSecondaryBrowserPackages = managedSecondaryBrowserPackages,
                armedDurations = armedDurations,
                onToggleExpanded = { dialerExpandedState.value = !dialerExpandedState.value },
                onSelectDialerDuration = { dialerDurationMsState.longValue = it },
                onApplyDefaultTimer = { onApplyDefaultAppDuration(dialerDurationMsState.longValue) },
                onToggleBatchSelectMode = {
                    val nextMode = !batchSelectModeState.value
                    batchSelectModeState.value = nextMode
                    if (!nextMode) {
                        selectedPackagesState.value = emptySet()
                    }
                },
                onSetBatchActionSuspend = { batchActionSuspendState.value = it },
                onSelectAllSuspended = {
                    batchSelectModeState.value = true
                    selectedPackagesState.value = apps
                        .filter { it.isSuspended && !isNonManualAutoOwned(it.packageName) }
                        .map { it.packageName }
                        .toSet()
                },
                onSelectAllFrozen = {
                    batchSelectModeState.value = true
                    selectedPackagesState.value = apps
                        .filter { it.isHidden }
                        .map { it.packageName }
                        .toSet()
                },
                onClearSelection = { selectedPackagesState.value = emptySet() },
                onBatchLockOrRatchet = {
                    if (effectiveSelectedPackages.isNotEmpty()) {
                        onBatchLockOrRatchetApps(
                            effectiveSelectedPackages,
                            dialerDurationMsState.longValue,
                            batchActionSuspendState.value
                        )
                    }
                }
            )
        }

        item(key = "content_shield_m20", contentType = "content_shield_m20") {
            // M20 Content Shield: directly under UNIVERSAL APP DIALER, above the APP SHIELDS list.
            Column(
                Modifier.fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(TacticalTokens.BgSurface)
                    .padding(12.dp)
            ) { com.focuslock.app.ui.ContentShieldCard(appContext, isDeviceOwner) }
        }

        item(key = "app_search", contentType = "search") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search apps or package name...", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        item(key = "filter_row", contentType = "filter_row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterPill(
                    label = if (showSystemApps) "SYSTEM APPS: ON" else "SYSTEM APPS: OFF",
                    active = showSystemApps,
                    enabled = !controlsDisabled,
                    modifier = Modifier.weight(1f),
                    onClick = onToggleShowSystem
                )
                FilterPill(
                    label = if (showSuspendedOnly) "FILTER: SUSPENDED" else "FILTER: ALL",
                    active = showSuspendedOnly,
                    enabled = true,
                    modifier = Modifier.weight(1f),
                    onClick = onToggleShowSuspendedOnly
                )
            }
        }

        item(key = "summary_row", contentType = "summary_row") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "APP SHIELDS (MANUAL + NIGHT)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isRefreshing) {
                        Text(
                            text = "REFRESHING...",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = palette.accent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Text(
                    text = "SUSPENDED: $suspendedCount / ${apps.size}  |  NIGHT: ${nightTargetPackagesState.value.size}  |  FROZEN: ${hiddenPackages.size}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    color = if (hiddenPackages.isNotEmpty()) TacticalTokens.AccentReset else TacticalTokens.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (totalLockedCount > 0) {
            item(key = "cooldown_all_locked", contentType = "cooldown_all") {
                OutlinedButton(
                    onClick = onStartCooldownForAllLocked,
                    enabled = isDeviceOwner && !controlsDisabled && eligibleCooldownQueueCount > 0,
                    shape = SuspendControlShape,
                    border = BorderStroke(TacticalTokens.BorderWidth, TacticalTokens.BorderStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget)
                ) {
                    Text(
                        text = if (eligibleCooldownQueueCount > 0) {
                            "Start Cooldown for All Locked Apps ($eligibleCooldownQueueCount)"
                        } else {
                            "Cooldown Already Running for All Locked Apps"
                        },
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (isInitialLoading) {
            item(key = "initial_loading", contentType = "loading") {
                Text(
                    text = if (showSystemApps) "Loading installed & system packages..." else "Loading installed apps...",
                    color = TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        } else {
            items(
                items = filteredApps,
                key = { it.packageName },
                contentType = { "app_row" }
            ) { app ->
                val isRowBusy = isBatchAppMutating || busyPackages.contains(app.packageName)
                val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
                val freezeKey = CooldownManager.appFreezeLockKey(app.packageName)
                val isBrowserManaged = isBrowserLockArmed &&
                    managedSecondaryBrowserPackages.contains(app.packageName)
                val isChromeBlocked = isBrowserLockArmed &&
                    app.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE

                VaultAppControlRow(
                    item = app,
                    showSystemBadge = showSystemApps && app.isSystemApp,
                    isNightScheduled = nightTargetPackagesState.value.contains(app.packageName),
                    isQuickBlockManaged = quickBlockActivePackages.contains(app.packageName),
                    isDetoxManaged = detoxActivePackages.contains(app.packageName),
                    enabled = isDeviceOwner && !isRowBusy,
                    batchSelectMode = batchSelectModeState.value,
                    isBatchSelected = effectiveSelectedPackages.contains(app.packageName),
                    isBrowserLockManaged = isBrowserManaged,
                    isChromeBlockedByBrowserLock = isChromeBlocked,
                    defaultAppDurationMs = defaultAppLockDurationMs,
                    preferredSuspendMs = preferredDurations[suspendKey] ?: defaultAppLockDurationMs,
                    preferredFreezeMs = preferredDurations[freezeKey] ?: defaultAppLockDurationMs,
                    armedSuspendMs = armedDurations[suspendKey],
                    armedFreezeMs = armedDurations[freezeKey],
                    suspendPending = pendingCooldowns[suspendKey],
                    freezePending = pendingCooldowns[freezeKey],
                    suspendRemainingMs = cooldownRemainingByKey[suspendKey] ?: 0L,
                    freezeRemainingMs = cooldownRemainingByKey[freezeKey] ?: 0L,
                    expandedDialerTarget = expandedRowDialersState.value[app.packageName],
                    onToggleBatchSelect = {
                        val cur = selectedPackagesState.value
                        selectedPackagesState.value = if (cur.contains(app.packageName)) {
                            cur - app.packageName
                        } else {
                            cur + app.packageName
                        }
                    },
                    onToggleDialerTarget = { target ->
                        val cur = expandedRowDialersState.value
                        expandedRowDialersState.value = if (cur[app.packageName] == target) {
                            cur - app.packageName
                        } else {
                            cur + (app.packageName to target)
                        }
                    },
                    onSelectUnlockedDuration = { durationMs ->
                        onSelectUnlockedAppDuration(app.packageName, durationMs)
                    },
                    onRatchetUp = { durationMs, isFreeze ->
                        onRatchetAppDurationUp(app.packageName, durationMs, isFreeze)
                    },
                    onLockBrowserWithAppTimer = { durationMs ->
                        onLockAppWithBrowserTimer(app, durationMs)
                    },
                    onToggleSuspend = { shouldSuspend -> onToggleSuspend(app, shouldSuspend) },
                    onToggleFreeze = { shouldHide -> onToggleFreeze(app, shouldHide) },
                    onConfirmSuspendUnlock = { onConfirmAppCooldownUnlock(app, false) },
                    onConfirmFreezeUnlock = { onConfirmAppCooldownUnlock(app, true) },
                    onCancelSuspendCooldown = { onCancelAppCooldown(app.packageName, false) },
                    onCancelFreezeCooldown = { onCancelAppCooldown(app.packageName, true) }
                )
            }
        }
    }
}

@Composable
private fun UniversalAppDialerCard(
    expanded: Boolean,
    defaultAppLockDurationMs: Long,
    dialerDurationMs: Long,
    batchSelectMode: Boolean,
    batchActionSuspend: Boolean,
    selectedPackages: Set<String>,
    apps: List<InstalledAppItem>,
    isDeviceOwner: Boolean,
    isBusy: Boolean,
    isBrowserLockArmed: Boolean,
    managedSecondaryBrowserPackages: Set<String>,
    armedDurations: Map<String, Long>,
    onToggleExpanded: () -> Unit,
    onSelectDialerDuration: (Long) -> Unit,
    onApplyDefaultTimer: () -> Unit,
    onToggleBatchSelectMode: () -> Unit,
    onSetBatchActionSuspend: (Boolean) -> Unit,
    onSelectAllSuspended: () -> Unit,
    onSelectAllFrozen: () -> Unit,
    onClearSelection: () -> Unit,
    onBatchLockOrRatchet: () -> Unit
) {
    val dialerLabel = CooldownManager.formatDurationShort(dialerDurationMs)
    val defaultLabel = CooldownManager.formatDurationShort(defaultAppLockDurationMs)

    val batchPlanCount = remember(
        selectedPackages,
        apps,
        dialerDurationMs,
        batchActionSuspend,
        isBrowserLockArmed,
        managedSecondaryBrowserPackages,
        armedDurations
    ) {
        val appMap = apps.associateBy { it.packageName }
        var actionable = 0
        for (pkg in selectedPackages) {
            val item = appMap[pkg] ?: continue
            val suspendKey = CooldownManager.appSuspendLockKey(pkg)
            val freezeKey = CooldownManager.appFreezeLockKey(pkg)
            val isChromeBlocked = isBrowserLockArmed &&
                pkg == BrowserDnsPolicyManager.CHROME_PACKAGE
            val isBrowserManaged = isBrowserLockArmed &&
                managedSecondaryBrowserPackages.contains(pkg)
            var willAct = false

            if (item.isSuspended) {
                val existingSuspend = armedDurations[suspendKey]
                if (existingSuspend != null && dialerDurationMs > existingSuspend) {
                    willAct = true
                } else if (isBrowserManaged && existingSuspend == null) {
                    willAct = true
                }
            }
            if (item.isHidden) {
                val existingFreeze = armedDurations[freezeKey]
                if (existingFreeze != null && dialerDurationMs > existingFreeze) {
                    willAct = true
                }
            }
            if (!item.isSuspended && !item.isHidden && !isChromeBlocked) {
                if (batchActionSuspend) {
                    willAct = true
                } else if (!item.isProtectedFromFreeze && !item.isSystemApp) {
                    willAct = true
                }
            }
            if (willAct) actionable++
        }
        actionable
    }

    val dialerMood = if (batchSelectMode || selectedPackages.isNotEmpty()) HudMood.FOCUS else HudMood.READY
    val dialerAccent = if (dialerMood == HudMood.FOCUS) TacticalTokens.AccentShield else TacticalTokens.TextSecondary

    TacticalCard(
        mood = dialerMood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TacticalTokens.MinTouchTarget)
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = TacticalTokens.CardPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PixelShieldSprite(
                tint = dialerAccent,
                modifier = Modifier.size(16.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "UNIVERSAL APP DIALER",
                    color = TacticalTokens.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                SuspendStatusPill(
                    text = "DEFAULT: $defaultLabel",
                    textColor = TacticalTokens.AccentShield,
                    borderColor = TacticalTokens.AccentShield.copy(alpha = 0.45f),
                    bgColor = TacticalTokens.AccentShield.copy(alpha = 0.14f)
                )
                Text(
                    text = "Default app timer or batch lock / ratchet upward.",
                    color = TacticalTokens.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expanded) "[HIDE]" else "[EXPAND]",
                color = TacticalTokens.AccentShield,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = TacticalTokens.CardPadding, end = TacticalTokens.CardPadding, bottom = TacticalTokens.CardPadding),
                verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SuspendControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Dialer Duration",
                            color = TacticalTokens.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Text(
                            text = dialerLabel,
                            color = TacticalTokens.AccentShield,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    CooldownPresetGrid(
                        presets = CooldownManager.STANDARD_PRESETS,
                        selectedDurationMs = dialerDurationMs,
                        enabled = !isBusy,
                        onSelectDuration = onSelectDialerDuration
                    )
                }

                OutlinedButton(
                    onClick = onApplyDefaultTimer,
                    enabled = !isBusy,
                    shape = SuspendControlShape,
                    border = BorderStroke(TacticalTokens.BorderWidth, TacticalTokens.BorderStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget)
                ) {
                    Text(
                        text = "Apply as Default Timer ($dialerLabel)",
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterPill(
                        label = if (batchSelectMode) "MULTI-SELECT: ON" else "MULTI-SELECT: OFF",
                        active = batchSelectMode,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        onClick = onToggleBatchSelectMode
                    )
                    FilterPill(
                        label = if (batchActionSuspend) "MODE: SUSPEND" else "MODE: FREEZE",
                        active = true,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        onClick = { onSetBatchActionSuspend(!batchActionSuspend) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onSelectAllSuspended,
                        enabled = !isBusy,
                        shape = SuspendControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TacticalTokens.MinTouchTarget),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Select Suspended", fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onSelectAllFrozen,
                        enabled = !isBusy,
                        shape = SuspendControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TacticalTokens.MinTouchTarget),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Select Frozen", fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onClearSelection,
                        enabled = !isBusy && selectedPackages.isNotEmpty(),
                        shape = SuspendControlShape,
                        modifier = Modifier
                            .weight(0.6f)
                            .heightIn(min = TacticalTokens.MinTouchTarget),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Clear", fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (batchSelectMode || selectedPackages.isNotEmpty()) {
                    Text(
                        text = "Selected: ${selectedPackages.size} · Ready to lock or extend upward to $dialerLabel: $batchPlanCount",
                        color = TacticalTokens.TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Button(
                        onClick = onBatchLockOrRatchet,
                        enabled = isDeviceOwner && !isBusy && batchPlanCount > 0,
                        shape = SuspendControlShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = TacticalTokens.MinTouchTarget),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                    ) {
                        Text(
                            text = if (batchPlanCount == 0) {
                                "Select Unarmed or Shorter-Timer Apps"
                            } else {
                                "Batch Lock / Ratchet Up ($batchPlanCount) -> $dialerLabel"
                            },
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultAppControlRow(
    item: InstalledAppItem,
    showSystemBadge: Boolean,
    isNightScheduled: Boolean,
    isQuickBlockManaged: Boolean,
    isDetoxManaged: Boolean,
    enabled: Boolean,
    batchSelectMode: Boolean,
    isBatchSelected: Boolean,
    isBrowserLockManaged: Boolean,
    isChromeBlockedByBrowserLock: Boolean,
    defaultAppDurationMs: Long,
    preferredSuspendMs: Long,
    preferredFreezeMs: Long,
    armedSuspendMs: Long?,
    armedFreezeMs: Long?,
    suspendPending: PendingCooldown?,
    freezePending: PendingCooldown?,
    suspendRemainingMs: Long,
    freezeRemainingMs: Long,
    expandedDialerTarget: String?,
    onToggleBatchSelect: () -> Unit,
    onToggleDialerTarget: (String) -> Unit,
    onSelectUnlockedDuration: (Long) -> Unit,
    onRatchetUp: (Long, Boolean) -> Unit,
    onLockBrowserWithAppTimer: (Long) -> Unit,
    onToggleSuspend: (Boolean) -> Unit,
    onToggleFreeze: (Boolean) -> Unit,
    onConfirmSuspendUnlock: () -> Unit,
    onConfirmFreezeUnlock: () -> Unit,
    onCancelSuspendCooldown: () -> Unit,
    onCancelFreezeCooldown: () -> Unit
) {
    val palette = LocalTacticalPalette.current
    val hasIndependentSuspendSnapshot = armedSuspendMs != null
    val isQuickBlockOnly = isQuickBlockManaged && !hasIndependentSuspendSnapshot && suspendPending == null
    val isDetoxOnly = isDetoxManaged && !isQuickBlockManaged && !hasIndependentSuspendSnapshot && suspendPending == null
    val isExternalAutoOnly = isQuickBlockOnly || isDetoxOnly
    val isSuspendLocked = (
        item.isSuspended &&
            !isExternalAutoOnly &&
            (!isBrowserLockManaged || hasIndependentSuspendSnapshot)
        ) || suspendPending != null
    val isFreezeLocked = item.isHidden || freezePending != null
    val isProtectedApp = item.isProtectedFromFreeze ||
        item.packageName == "com.android.vending" ||
        item.packageName == SCHEDULE_GOOGLE_SEARCH_PACKAGE
    val isManualLock = (
        hasIndependentSuspendSnapshot ||
            isFreezeLocked ||
            (item.isSuspended && !isBrowserLockManaged && !isNightScheduled && !isQuickBlockManaged && !isDetoxManaged)
        )

    val effectiveSuspendMs = CooldownManager.resolveLockDurationMs(
        CooldownManager.appSuspendLockKey(item.packageName),
        suspendPending?.durationMs ?: armedSuspendMs ?: preferredSuspendMs
    )
    val effectiveFreezeMs = CooldownManager.resolveLockDurationMs(
        CooldownManager.appFreezeLockKey(item.packageName),
        freezePending?.durationMs ?: armedFreezeMs ?: preferredFreezeMs
    )

    val canTriggerFreeze = enabled &&
        freezePending == null &&
        (item.isHidden || (!item.isProtectedFromFreeze && !item.isSystemApp && !isChromeBlockedByBrowserLock))

    val freezeLabel = when {
        freezePending != null -> "Unlocking"
        item.isHidden -> "Unfreeze"
        isChromeBlockedByBrowserLock -> "Browser Lock"
        item.isProtectedFromFreeze -> "Protected"
        item.isSystemApp -> "System"
        else -> "Freeze"
    }

    val suspendSwitchEnabled = enabled &&
        suspendPending == null &&
        !isExternalAutoOnly &&
        !(item.isSuspended && isBrowserLockManaged) &&
        !(!item.isSuspended && isChromeBlockedByBrowserLock)

    val isHighlighted = item.isHidden || (item.isSuspended && !isExternalAutoOnly) || suspendPending != null || freezePending != null
    val rowMood: HudMood? = when {
        isHighlighted -> HudMood.LOCKED
        isNightScheduled || isChromeBlockedByBrowserLock -> HudMood.FOCUS
        isProtectedApp -> HudMood.READY
        else -> null
    }

    TacticalCard(
        mood = rowMood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = if (isHighlighted) TacticalTokens.AccentLocked.copy(alpha = 0.4f) else TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(horizontal = TacticalTokens.CardPadding, vertical = 10.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = TacticalTokens.MinTouchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (batchSelectMode) {
                    Checkbox(
                        checked = isBatchSelected,
                        onCheckedChange = { onToggleBatchSelect() },
                        enabled = enabled
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isHighlighted) {
                            PixelLockSprite(
                                tint = TacticalTokens.AccentLocked,
                                modifier = Modifier.size(13.dp)
                            )
                        } else if (isProtectedApp) {
                            PixelShieldSprite(
                                tint = TacticalTokens.AccentReady,
                                modifier = Modifier.size(13.dp)
                            )
                        } else if (isNightScheduled || isChromeBlockedByBrowserLock) {
                            PixelShieldSprite(
                                tint = palette.accent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = item.label,
                            color = if (isHighlighted) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    Text(
                        text = item.packageName,
                        color = TacticalTokens.TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isProtectedApp && !item.isHidden) {
                            SuspendStatusPill(
                                text = "PROTECTED",
                                textColor = TacticalTokens.AccentReady,
                                borderColor = TacticalTokens.AccentReady.copy(alpha = 0.55f),
                                bgColor = TacticalTokens.AccentReady.copy(alpha = 0.14f)
                            )
                        }
                        if (isNightScheduled) {
                            SuspendStatusPill(
                                text = "NIGHT",
                                textColor = palette.secondary,
                                borderColor = palette.secondary.copy(alpha = 0.55f),
                                bgColor = palette.secondary.copy(alpha = 0.14f)
                            )
                        }
                        if (isManualLock && !item.isHidden) {
                            SuspendStatusPill(
                                text = "MANUAL",
                                textColor = palette.accent,
                                borderColor = palette.accent.copy(alpha = 0.55f),
                                bgColor = palette.accent.copy(alpha = 0.14f)
                            )
                        }
                        if (isQuickBlockOnly && !item.isHidden) {
                            SuspendStatusPill(
                                text = "QUICK BLOCK",
                                textColor = TacticalTokens.AccentShield,
                                borderColor = TacticalTokens.AccentShield.copy(alpha = 0.55f),
                                bgColor = TacticalTokens.AccentShield.copy(alpha = 0.14f)
                            )
                        }
                        if (isDetoxOnly && !item.isHidden) {
                            SuspendStatusPill(
                                text = "DETOX",
                                textColor = TacticalTokens.AccentReset,
                                borderColor = TacticalTokens.AccentReset.copy(alpha = 0.55f),
                                bgColor = TacticalTokens.AccentReset.copy(alpha = 0.14f)
                            )
                        }
                        if (item.isSuspended && !item.isHidden && !isExternalAutoOnly) {
                            SuspendStatusPill(
                                text = "SUSPENDED",
                                textColor = TacticalTokens.AccentLocked,
                                borderColor = TacticalTokens.AccentLocked.copy(alpha = 0.55f),
                                bgColor = TacticalTokens.AccentLocked.copy(alpha = 0.14f)
                            )
                        }
                        if (item.isHidden) {
                            SuspendStatusPill(
                                text = "FROZEN",
                                textColor = TacticalTokens.AccentLocked,
                                borderColor = TacticalTokens.AccentLocked.copy(alpha = 0.55f),
                                bgColor = TacticalTokens.AccentLocked.copy(alpha = 0.14f)
                            )
                        }
                        if (showSystemBadge) {
                            SuspendStatusPill(
                                text = "SYS",
                                textColor = TacticalTokens.AccentReset,
                                borderColor = TacticalTokens.AccentReset.copy(alpha = 0.45f),
                                bgColor = TacticalTokens.AccentReset.copy(alpha = 0.14f)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(SuspendControlShape)
                                .background(
                                    when {
                                        item.isHidden && freezePending == null -> TacticalTokens.AccentReady.copy(alpha = 0.18f)
                                        else -> TacticalTokens.BgElevated
                                    }
                                )
                                .border(
                                    width = TacticalTokens.BorderWidth,
                                    color = when {
                                        item.isHidden && freezePending == null -> TacticalTokens.AccentReady.copy(alpha = 0.5f)
                                        canTriggerFreeze -> TacticalTokens.BorderStrong
                                        else -> TacticalTokens.BorderHairline
                                    },
                                    shape = SuspendControlShape
                                )
                                .clickable(enabled = canTriggerFreeze) {
                                    onToggleFreeze(!item.isHidden)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = freezeLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    item.isHidden && canTriggerFreeze -> TacticalTokens.AccentReady
                                    canTriggerFreeze -> TacticalTokens.AccentReset
                                    else -> TacticalTokens.TextMuted
                                },
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Switch(
                            checked = item.isSuspended && !isExternalAutoOnly,
                            onCheckedChange = onToggleSuspend,
                            enabled = suspendSwitchEnabled
                        )
                    }
                }
            }

            if (isQuickBlockOnly) {
                Text(
                    text = "Managed by Quick Block — auto-unblocks on expiry",
                    color = TacticalTokens.AccentShield,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            } else if (isDetoxOnly) {
                Text(
                    text = "Managed by Digital Detox — auto-unblocks on expiry",
                    color = TacticalTokens.AccentReset,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            } else if (isBrowserLockManaged) {
                Text(
                    text = if (hasIndependentSuspendSnapshot) {
                        "Locked by Chrome-Only Browser Lock (+ independent SUSPEND timer: ${CooldownManager.formatDurationShort(effectiveSuspendMs)})"
                    } else {
                        "Locked by Chrome-Only Browser Lock"
                    },
                    color = TacticalTokens.AccentReset,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            } else if (isChromeBlockedByBrowserLock) {
                Text(
                    text = "Approved browser under Chrome-Only Browser Lock",
                    color = TacticalTokens.AccentShield,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Compact Timer Dialer Pill Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val suspendPillText = when {
                    suspendPending != null ->
                        "Suspend: ${CooldownManager.formatRemainingTime(suspendRemainingMs)} ${if (expandedDialerTarget == "suspend") "▴" else "▾"}"
                    isSuspendLocked ->
                        "Locked: ${CooldownManager.formatDurationShort(effectiveSuspendMs)} ${if (expandedDialerTarget == "suspend") "▴" else "▾"}"
                    isBrowserLockManaged ->
                        "Add App Timer ${if (expandedDialerTarget == "browser_timer") "▴" else "▾"}"
                    else ->
                        "Timer: ${CooldownManager.formatDurationShort(preferredSuspendMs)} ${if (expandedDialerTarget == "suspend") "▴" else "▾"}"
                }
                val suspendPillTarget = if (isBrowserLockManaged && !isSuspendLocked) "browser_timer" else "suspend"
                Box(
                    modifier = Modifier
                        .clip(SuspendControlShape)
                        .background(
                            if (isSuspendLocked) TacticalTokens.AccentReset.copy(alpha = 0.14f) else TacticalTokens.BgElevated
                        )
                        .border(
                            width = TacticalTokens.BorderWidth,
                            color = if (isSuspendLocked) TacticalTokens.AccentReset.copy(alpha = 0.45f) else TacticalTokens.BorderHairline,
                            shape = SuspendControlShape
                        )
                        .clickable(enabled = enabled) {
                            onToggleDialerTarget(suspendPillTarget)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = suspendPillText,
                        color = if (isSuspendLocked) TacticalTokens.AccentReset else TacticalTokens.AccentShield,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isFreezeLocked) {
                    val freezePillText = if (freezePending != null) {
                        "Freeze: ${CooldownManager.formatRemainingTime(freezeRemainingMs)} ${if (expandedDialerTarget == "freeze") "▴" else "▾"}"
                    } else {
                        "Freeze: ${CooldownManager.formatDurationShort(effectiveFreezeMs)} ${if (expandedDialerTarget == "freeze") "▴" else "▾"}"
                    }
                    Box(
                        modifier = Modifier
                            .clip(SuspendControlShape)
                            .background(TacticalTokens.AccentReset.copy(alpha = 0.14f))
                            .border(
                                width = TacticalTokens.BorderWidth,
                                color = TacticalTokens.AccentReset.copy(alpha = 0.45f),
                                shape = SuspendControlShape
                            )
                            .clickable(enabled = enabled) {
                                onToggleDialerTarget("freeze")
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = freezePillText,
                            color = TacticalTokens.AccentReset,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Expandable inline 3x3 dialer grid (only rendered when tapped!)
            when (expandedDialerTarget) {
                "suspend" -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SuspendControlShape)
                            .background(TacticalTokens.BgElevated)
                            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isSuspendLocked) {
                            Text(
                                text = "Suspend Timer locked at ${CooldownManager.formatDurationShort(effectiveSuspendMs)} — tap longer slot to extend upward:",
                                color = TacticalTokens.AccentReset,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            CooldownPresetGrid(
                                presets = CooldownManager.STANDARD_PRESETS,
                                selectedDurationMs = effectiveSuspendMs,
                                enabled = enabled,
                                lockedFloorDurationMs = effectiveSuspendMs,
                                onSelectDuration = { nextMs -> onRatchetUp(nextMs, false) }
                            )
                        } else {
                            Text(
                                text = "Select Suspend / Freeze timer for ${item.label}:",
                                color = TacticalTokens.TextSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            CooldownPresetGrid(
                                presets = CooldownManager.STANDARD_PRESETS,
                                selectedDurationMs = preferredSuspendMs,
                                enabled = enabled,
                                onSelectDuration = onSelectUnlockedDuration
                            )
                        }
                    }
                }

                "freeze" -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SuspendControlShape)
                            .background(TacticalTokens.BgElevated)
                            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Freeze Timer locked at ${CooldownManager.formatDurationShort(effectiveFreezeMs)} — tap longer slot to extend upward:",
                            color = TacticalTokens.AccentReset,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        CooldownPresetGrid(
                            presets = CooldownManager.STANDARD_PRESETS,
                            selectedDurationMs = effectiveFreezeMs,
                            enabled = enabled,
                            lockedFloorDurationMs = effectiveFreezeMs,
                            onSelectDuration = { nextMs -> onRatchetUp(nextMs, true) }
                        )
                    }
                }

                "browser_timer" -> {
                    val selectedBrowserTimerMsState = remember(item.packageName, defaultAppDurationMs) {
                        mutableLongStateOf(preferredSuspendMs)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SuspendControlShape)
                            .background(TacticalTokens.BgElevated)
                            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Attach independent SUSPEND timer (persists even after Chrome-Only Browser Lock unlocks):",
                            color = TacticalTokens.TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        CooldownPresetGrid(
                            presets = CooldownManager.STANDARD_PRESETS,
                            selectedDurationMs = selectedBrowserTimerMsState.longValue,
                            enabled = enabled,
                            onSelectDuration = { selectedBrowserTimerMsState.longValue = it }
                        )
                        Button(
                            onClick = {
                                onLockBrowserWithAppTimer(selectedBrowserTimerMsState.longValue)
                                onToggleDialerTarget("browser_timer")
                            },
                            enabled = enabled,
                            shape = SuspendControlShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = TacticalTokens.MinTouchTarget),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF283044))
                        ) {
                            Text(
                                text = "Lock App Timer (${CooldownManager.formatDurationShort(selectedBrowserTimerMsState.longValue)})",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (suspendPending != null) {
                AppInlineCooldownPanel(
                    labelPrefix = "UNSUSPEND",
                    remainingMs = suspendRemainingMs,
                    canConfirm = enabled && !isBrowserLockManaged,
                    canCancel = enabled,
                    blockedReason = if (isBrowserLockManaged) {
                        "Blocked while Chrome-Only Browser Lock is armed"
                    } else {
                        null
                    },
                    onConfirm = onConfirmSuspendUnlock,
                    onCancel = onCancelSuspendCooldown
                )
            }

            if (freezePending != null) {
                AppInlineCooldownPanel(
                    labelPrefix = "UNFREEZE",
                    remainingMs = freezeRemainingMs,
                    canConfirm = enabled,
                    canCancel = enabled,
                    blockedReason = null,
                    onConfirm = onConfirmFreezeUnlock,
                    onCancel = onCancelFreezeCooldown
                )
            }
        }
    }
}

@Composable
private fun AppInlineCooldownPanel(
    labelPrefix: String,
    remainingMs: Long,
    canConfirm: Boolean,
    canCancel: Boolean,
    blockedReason: String?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val isReady = remainingMs <= 0L
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SuspendControlShape)
            .background(TacticalTokens.BgElevated)
            .border(
                width = TacticalTokens.BorderWidth,
                color = if (isReady) TacticalTokens.AccentReady.copy(alpha = 0.45f) else TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                shape = SuspendControlShape
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (isReady) {
                "$labelPrefix READY (00:00)"
            } else {
                "$labelPrefix COOLDOWN: ${CooldownManager.formatRemainingTime(remainingMs)}"
            },
            color = if (isReady) TacticalTokens.AccentReady else TacticalTokens.AccentReset,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!blockedReason.isNullOrBlank()) {
            Text(
                text = blockedReason,
                color = TacticalTokens.AccentLocked,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onConfirm,
                enabled = canConfirm && isReady,
                shape = SuspendControlShape,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = TacticalTokens.MinTouchTarget),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Confirm Unlock Now", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onCancel,
                enabled = canCancel,
                shape = SuspendControlShape,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = TacticalTokens.MinTouchTarget),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Cancel (Keep Locked)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private const val SCHEDULE_PRIMARY_ID = "overnight_primary"
private const val SCHEDULE_GOOGLE_SEARCH_PACKAGE = "com.google.android.googlequicksearchbox"

private val DEFAULT_OVERNIGHT_RULE = ScheduleRule(
    id = SCHEDULE_PRIMARY_ID,
    enabled = false,
    startMinuteOfDay = 23 * 60,
    endMinuteOfDay = 6 * 60,
    daysOfWeekMask = ScheduleMath.ALL_DAYS_MASK
)

private val SCHEDULE_PRESETS = listOf(
    Triple("23:00–06:00", 23 * 60, 6 * 60),
    Triple("22:00–07:00", 22 * 60, 7 * 60),
    Triple("00:00–06:00", 0, 6 * 60)
)

private val SCHEDULE_DAY_PILLS = listOf(
    DayOfWeek.MONDAY to "M",
    DayOfWeek.TUESDAY to "T",
    DayOfWeek.WEDNESDAY to "W",
    DayOfWeek.THURSDAY to "T",
    DayOfWeek.FRIDAY to "F",
    DayOfWeek.SATURDAY to "S",
    DayOfWeek.SUNDAY to "S"
)

private fun formatMinuteOfDay(minuteOfDay: Int): String {
    val normalized = ((minuteOfDay % 1440) + 1440) % 1440
    return String.format(Locale.US, "%02d:%02d", normalized / 60, normalized % 60)
}

private fun formatZonedTime(dateTime: ZonedDateTime): String =
    String.format(Locale.US, "%02d:%02d", dateTime.hour, dateTime.minute)

private fun stepMinuteOfDay(current: Int, deltaMinutes: Int, avoidEqualTo: Int): Int {
    var next = ((current + deltaMinutes) % 1440 + 1440) % 1440
    if (next == avoidEqualTo) {
        next = ((next + deltaMinutes) % 1440 + 1440) % 1440
    }
    return next
}

private fun resolvePrimaryScheduleRule(rules: List<ScheduleRule>): ScheduleRule =
    rules.firstOrNull { it.id == SCHEDULE_PRIMARY_ID }
        ?: rules.firstOrNull()
        ?: DEFAULT_OVERNIGHT_RULE

private fun replacePrimaryScheduleRule(
    existing: List<ScheduleRule>,
    updated: ScheduleRule
): List<ScheduleRule> {
    val targetId = existing.firstOrNull { it.id == SCHEDULE_PRIMARY_ID }?.id
        ?: existing.firstOrNull()?.id
        ?: updated.id
    val normalized = updated.copy(id = targetId)
    return if (existing.any { it.id == targetId }) {
        existing.map { if (it.id == targetId) normalized else it }
    } else {
        listOf(normalized) + existing
    }
}

@Composable
private fun OvernightScheduleCard(
    apps: List<InstalledAppItem>,
    isBusy: Boolean,
    isBrowserLockArmed: Boolean,
    managedSecondaryBrowserPackages: Set<String>,
    armedDurations: Map<String, Long>,
    onScheduleReconciled: () -> Unit,
    expandRequestNonce: Int = 0
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    val expandedState = rememberSaveable { mutableStateOf(false) }
    val showAppsDialogState = remember { mutableStateOf(false) }
    val appPickerSearchState = remember { mutableStateOf("") }
    val rulesState = remember { mutableStateOf<List<ScheduleRule>>(emptyList()) }
    val targetPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val nowState = remember { mutableStateOf(ZonedDateTime.now()) }
    val isReconcilingState = remember { mutableStateOf(false) }

    LaunchedEffect(expandRequestNonce) {
        if (expandRequestNonce > 0) {
            expandedState.value = true
        }
    }

    LaunchedEffect(Unit) {
        val (loadedRules, loadedTargets) = withContext(Dispatchers.IO) {
            WatchdogPreferences.getScheduleRulesDirectBoot(context) to
                WatchdogPreferences.getScheduleTargetPackagesDirectBoot(context)
        }
        rulesState.value = loadedRules
        targetPackagesState.value = loadedTargets
        nowState.value = ZonedDateTime.now()

        while (true) {
            delay(15_000L)
            nowState.value = ZonedDateTime.now()
        }
    }

    val primaryRule = resolvePrimaryScheduleRule(rulesState.value)
    val isActive = ScheduleMath.isAnyRuleActiveAt(rulesState.value, nowState.value)
    val nextTransition = ScheduleMath.nextTransitionAfter(rulesState.value, nowState.value)
    val unlockTimeText = if (isActive && nextTransition != null && !nextTransition.targetActive) {
        formatZonedTime(nextTransition.instant)
    } else {
        formatMinuteOfDay(primaryRule.endMinuteOfDay)
    }

    val scheduleMood = when {
        isActive -> HudMood.LOCKED
        primaryRule.enabled -> HudMood.FOCUS
        else -> HudMood.READY
    }
    val statusTag = when {
        isActive -> "LOCKED"
        primaryRule.enabled -> "ARMED"
        else -> "OFF"
    }
    val statusTextColor = when {
        isActive -> TacticalTokens.AccentLocked
        primaryRule.enabled -> TacticalTokens.AccentShield
        else -> TacticalTokens.TextSecondary
    }
    val statusBorderColor = when {
        isActive -> TacticalTokens.AccentLocked.copy(alpha = 0.45f)
        primaryRule.enabled -> TacticalTokens.AccentShield.copy(alpha = 0.45f)
        else -> TacticalTokens.BorderHairline
    }
    val statusBgColor = when {
        isActive -> TacticalTokens.AccentLocked.copy(alpha = 0.14f)
        primaryRule.enabled -> TacticalTokens.AccentShield.copy(alpha = 0.14f)
        else -> TacticalTokens.BgElevated
    }
    val subtitleText = when {
        isActive -> "Unlocks at $unlockTimeText"
        primaryRule.enabled && nextTransition != null ->
            "Next lock: ${formatZonedTime(nextTransition.instant)}"
        primaryRule.enabled -> "Select at least one active day"
        else -> "Suspends selected apps on a daily window"
    }

    val editsEnabled = !isActive && !isReconcilingState.value && !isBusy
    val addTargetsEnabled = !isReconcilingState.value && !isBusy

    val copyableSuspendedPackages = remember(
        apps,
        targetPackagesState.value,
        isBrowserLockArmed,
        managedSecondaryBrowserPackages,
        armedDurations
    ) {
        apps.filter { app ->
            if (!app.isSuspended) return@filter false
            if (app.packageName == SCHEDULE_GOOGLE_SEARCH_PACKAGE) return@filter false
            if (isBrowserLockArmed && app.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE) {
                return@filter false
            }
            val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
            val isBrowserOnly = isBrowserLockArmed &&
                managedSecondaryBrowserPackages.contains(app.packageName) &&
                !armedDurations.containsKey(suspendKey)
            !isBrowserOnly
        }.map { it.packageName }.toSet() - targetPackagesState.value
    }

    val sortedAppsForSchedule = remember(apps, targetPackagesState.value, isBrowserLockArmed) {
        val selected = targetPackagesState.value
        apps.filter { app ->
            app.packageName != SCHEDULE_GOOGLE_SEARCH_PACKAGE &&
                !(isBrowserLockArmed && app.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE)
        }.sortedWith(
            compareByDescending<InstalledAppItem> { selected.contains(it.packageName) }
                .thenBy { it.label.lowercase(Locale.US) }
        )
    }

    fun persistRuleUpdate(transform: (ScheduleRule) -> ScheduleRule) {
        if (isReconcilingState.value || isBusy) return
        val liveNow = ZonedDateTime.now()
        if (ScheduleMath.isAnyRuleActiveAt(rulesState.value, liveNow)) {
            nowState.value = liveNow
            return
        }
        isReconcilingState.value = true
        scope.launch {
            try {
                val (savedRules, savedTargets) = withContext(Dispatchers.IO) {
                    val currentRules = WatchdogPreferences.getScheduleRulesDirectBoot(context)
                    if (!ScheduleMath.isAnyRuleActiveAt(currentRules, ZonedDateTime.now())) {
                        val updatedPrimary = transform(resolvePrimaryScheduleRule(currentRules))
                        val nextRules = replacePrimaryScheduleRule(currentRules, updatedPrimary)
                        WatchdogPreferences.setScheduleRulesDirectBoot(context, nextRules)
                        ScheduleManager.reconcileAndScheduleNext(context, "ui_update")
                    }
                    WatchdogPreferences.getScheduleRulesDirectBoot(context) to
                        WatchdogPreferences.getScheduleTargetPackagesDirectBoot(context)
                }
                rulesState.value = savedRules
                targetPackagesState.value = savedTargets
                nowState.value = ZonedDateTime.now()
                onScheduleReconciled()
            } finally {
                isReconcilingState.value = false
            }
        }
    }

    fun persistTargetPackagesUpdate(
        addPackages: Set<String> = emptySet(),
        removePackages: Set<String> = emptySet()
    ) {
        if (isReconcilingState.value || isBusy) return
        val liveNow = ZonedDateTime.now()
        val liveActive = ScheduleMath.isAnyRuleActiveAt(rulesState.value, liveNow)
        if (liveActive && removePackages.isNotEmpty()) {
            nowState.value = liveNow
            return
        }
        isReconcilingState.value = true
        scope.launch {
            try {
                val (savedRules, savedTargets) = withContext(Dispatchers.IO) {
                    val currentRules = WatchdogPreferences.getScheduleRulesDirectBoot(context)
                    val currentTargets = WatchdogPreferences.getScheduleTargetPackagesDirectBoot(context)
                    val activeNow = ScheduleMath.isAnyRuleActiveAt(currentRules, ZonedDateTime.now())
                    val allowedRemovals = if (activeNow) emptySet() else removePackages
                    val nextTargets = (currentTargets - allowedRemovals) + addPackages
                    if (nextTargets != currentTargets) {
                        WatchdogPreferences.setScheduleTargetPackagesDirectBoot(context, nextTargets)
                        ScheduleManager.reconcileAndScheduleNext(context, "ui_update")
                    }
                    WatchdogPreferences.getScheduleRulesDirectBoot(context) to
                        WatchdogPreferences.getScheduleTargetPackagesDirectBoot(context)
                }
                rulesState.value = savedRules
                targetPackagesState.value = savedTargets
                nowState.value = ZonedDateTime.now()
                onScheduleReconciled()
            } finally {
                isReconcilingState.value = false
            }
        }
    }

    TacticalCard(
        mood = scheduleMood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TacticalTokens.MinTouchTarget)
                .clickable { expandedState.value = !expandedState.value }
                .padding(horizontal = TacticalTokens.CardPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isActive) {
                PixelLockSprite(
                    tint = TacticalTokens.AccentLocked,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                PixelShieldSprite(
                    tint = if (primaryRule.enabled) TacticalTokens.AccentShield else TacticalTokens.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Overnight Focus Schedule",
                        color = if (isActive) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    SuspendStatusPill(
                        text = statusTag,
                        textColor = statusTextColor,
                        borderColor = statusBorderColor,
                        bgColor = statusBgColor
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleText,
                    color = if (isActive) TacticalTokens.AccentReset else TacticalTokens.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expandedState.value) "▲" else "▼",
                color = if (isActive) TacticalTokens.AccentLocked else TacticalTokens.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }

        AnthemInlayStrip(
            mood = scheduleMood,
            modifier = Modifier.padding(
                start = TacticalTokens.CardPadding,
                end = TacticalTokens.CardPadding,
                bottom = TacticalTokens.CardPadding
            )
        )

        if (expandedState.value) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = TacticalTokens.CardPadding,
                        end = TacticalTokens.CardPadding,
                        bottom = TacticalTokens.CardPadding
                    ),
                verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SuspendControlShape)
                            .background(TacticalTokens.AccentLocked.copy(alpha = 0.14f))
                            .border(
                                width = TacticalTokens.BorderWidth,
                                color = TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                                shape = SuspendControlShape
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Schedule active — edits locked until $unlockTimeText",
                            color = TacticalTokens.AccentLocked,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget)
                        .clip(SuspendControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Enable Schedule",
                            color = TacticalTokens.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${formatMinuteOfDay(primaryRule.startMinuteOfDay)} – ${formatMinuteOfDay(primaryRule.endMinuteOfDay)}",
                            color = TacticalTokens.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Switch(
                        checked = primaryRule.enabled,
                        onCheckedChange = { checked ->
                            persistRuleUpdate { it.copy(enabled = checked) }
                        },
                        enabled = editsEnabled
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for ((label, presetStart, presetEnd) in SCHEDULE_PRESETS) {
                        val selected = primaryRule.startMinuteOfDay == presetStart &&
                            primaryRule.endMinuteOfDay == presetEnd
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                                .clip(SuspendControlShape)
                                .background(
                                    when {
                                        selected && editsEnabled -> TacticalTokens.AccentShield.copy(alpha = 0.14f)
                                        selected -> TacticalTokens.BgElevated
                                        else -> TacticalTokens.BgElevated
                                    }
                                )
                                .border(
                                    width = TacticalTokens.BorderWidth,
                                    color = if (selected) TacticalTokens.AccentShield.copy(alpha = 0.5f) else TacticalTokens.BorderHairline,
                                    shape = SuspendControlShape
                                )
                                .clickable(enabled = editsEnabled) {
                                    persistRuleUpdate {
                                        it.copy(
                                            startMinuteOfDay = presetStart,
                                            endMinuteOfDay = presetEnd
                                        )
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = when {
                                    !editsEnabled -> TacticalTokens.TextMuted
                                    selected -> TacticalTokens.AccentShield
                                    else -> TacticalTokens.TextSecondary
                                },
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SuspendControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ScheduleTimeStepperRow(
                        label = "Start",
                        minuteOfDay = primaryRule.startMinuteOfDay,
                        enabled = editsEnabled,
                        onStep = { delta ->
                            persistRuleUpdate { rule ->
                                rule.copy(
                                    startMinuteOfDay = stepMinuteOfDay(
                                        current = rule.startMinuteOfDay,
                                        deltaMinutes = delta,
                                        avoidEqualTo = rule.endMinuteOfDay
                                    )
                                )
                            }
                        }
                    )
                    ScheduleTimeStepperRow(
                        label = "End",
                        minuteOfDay = primaryRule.endMinuteOfDay,
                        enabled = editsEnabled,
                        onStep = { delta ->
                            persistRuleUpdate { rule ->
                                rule.copy(
                                    endMinuteOfDay = stepMinuteOfDay(
                                        current = rule.endMinuteOfDay,
                                        deltaMinutes = delta,
                                        avoidEqualTo = rule.startMinuteOfDay
                                    )
                                )
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for ((day, shortLabel) in SCHEDULE_DAY_PILLS) {
                        val bit = ScheduleMath.dayBit(day)
                        val selected = (primaryRule.daysOfWeekMask and bit) != 0
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 38.dp)
                                .clip(SuspendControlShape)
                                .background(
                                    when {
                                        selected && editsEnabled -> TacticalTokens.AccentShield.copy(alpha = 0.14f)
                                        selected -> TacticalTokens.BgElevated
                                        else -> TacticalTokens.BgElevated
                                    }
                                )
                                .border(
                                    width = TacticalTokens.BorderWidth,
                                    color = if (selected) TacticalTokens.AccentShield.copy(alpha = 0.5f) else TacticalTokens.BorderHairline,
                                    shape = SuspendControlShape
                                )
                                .clickable(enabled = editsEnabled) {
                                    persistRuleUpdate { rule ->
                                        rule.copy(daysOfWeekMask = rule.daysOfWeekMask xor bit)
                                    }
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = shortLabel,
                                color = when {
                                    !editsEnabled && selected -> TacticalTokens.AccentShield.copy(alpha = 0.6f)
                                    !editsEnabled -> TacticalTokens.TextMuted
                                    selected -> TacticalTokens.AccentShield
                                    else -> TacticalTokens.TextSecondary
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SuspendControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, SuspendControlShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Target apps (${targetPackagesState.value.size})",
                            color = TacticalTokens.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        OutlinedButton(
                            onClick = {
                                if (copyableSuspendedPackages.isNotEmpty()) {
                                    persistTargetPackagesUpdate(addPackages = copyableSuspendedPackages)
                                }
                            },
                            enabled = addTargetsEnabled && copyableSuspendedPackages.isNotEmpty(),
                            shape = SuspendControlShape,
                            modifier = Modifier.heightIn(min = TacticalTokens.MinTouchTarget),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Copy current suspended",
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (sortedAppsForSchedule.isEmpty()) {
                        Text(
                            text = "No eligible apps loaded yet.",
                            color = TacticalTokens.TextMuted,
                            fontSize = 11.sp
                        )
                    } else {
                        val selectedApps = sortedAppsForSchedule.filter {
                            targetPackagesState.value.contains(it.packageName)
                        }
                        if (selectedApps.isEmpty()) {
                            Text(
                                text = "No target apps selected yet.",
                                color = TacticalTokens.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            val previewApps = selectedApps.take(4)
                            val overflowCount = (selectedApps.size - previewApps.size).coerceAtLeast(0)
                            val previewText = buildString {
                                append(previewApps.joinToString(", ") { it.label })
                                if (overflowCount > 0) {
                                    append(" +$overflowCount more")
                                }
                            }
                            Text(
                                text = "Selected: $previewText",
                                color = TacticalTokens.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                appPickerSearchState.value = ""
                                showAppsDialogState.value = true
                            },
                            enabled = !isBusy && !isReconcilingState.value,
                            shape = SuspendControlShape,
                            border = BorderStroke(TacticalTokens.BorderWidth, TacticalTokens.BorderStrong),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = TacticalTokens.MinTouchTarget)
                        ) {
                            Text(
                                text = "Show Apps (${sortedAppsForSchedule.size})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAppsDialogState.value) {
        val pickerQuery = appPickerSearchState.value.trim().lowercase(Locale.US)
        val filteredScheduleApps = remember(sortedAppsForSchedule, pickerQuery) {
            if (pickerQuery.isEmpty()) {
                sortedAppsForSchedule
            } else {
                sortedAppsForSchedule.filter { app ->
                    app.label.lowercase(Locale.US).contains(pickerQuery) ||
                        app.packageName.lowercase(Locale.US).contains(pickerQuery)
                }
            }
        }

        AlertDialog(
            onDismissRequest = { showAppsDialogState.value = false },
            containerColor = TacticalTokens.BgSurface,
            title = {
                Text(
                    text = "Schedule Target Apps (${targetPackagesState.value.size})",
                    color = TacticalTokens.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = appPickerSearchState.value,
                        onValueChange = { appPickerSearchState.value = it },
                        placeholder = { Text("Filter apps...", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isActive) {
                        Text(
                            text = "Active window: you can add apps, but removing locked apps waits until $unlockTimeText.",
                            color = TacticalTokens.AccentReset,
                            fontSize = 11.sp,
                            maxLines = 2
                        )
                    }
                    if (filteredScheduleApps.isEmpty()) {
                        Text(
                            text = "No matching apps.",
                            color = TacticalTokens.TextMuted,
                            fontSize = 11.sp
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(
                                items = filteredScheduleApps,
                                key = { it.packageName }
                            ) { app ->
                                val isSelected = targetPackagesState.value.contains(app.packageName)
                                val canToggleRow = addTargetsEnabled && (!isActive || !isSelected)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = TacticalTokens.MinTouchTarget)
                                        .clip(SuspendControlShape)
                                        .clickable(enabled = canToggleRow) {
                                            if (isSelected) {
                                                persistTargetPackagesUpdate(
                                                    removePackages = setOf(app.packageName)
                                                )
                                            } else {
                                                persistTargetPackagesUpdate(
                                                    addPackages = setOf(app.packageName)
                                                )
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = null,
                                        enabled = canToggleRow
                                    )
                                    Text(
                                        text = app.label,
                                        color = if (isSelected) TacticalTokens.TextPrimary else TacticalTokens.TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isSelected && isActive) {
                                        SuspendStatusPill(
                                            text = "LOCKED",
                                            textColor = TacticalTokens.AccentLocked,
                                            borderColor = TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                                            bgColor = TacticalTokens.AccentLocked.copy(alpha = 0.14f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppsDialogState.value = false }) {
                    Text(
                        text = "DONE",
                        color = TacticalTokens.AccentShield,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        )
    }
}

@Composable
private fun ScheduleTimeStepperRow(
    label: String,
    minuteOfDay: Int,
    enabled: Boolean,
    onStep: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TacticalTokens.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.weight(1f))
        OutlinedButton(
            onClick = { onStep(-30) },
            enabled = enabled,
            shape = SuspendControlShape,
            modifier = Modifier.heightIn(min = TacticalTokens.MinTouchTarget),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = "-30m",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            text = formatMinuteOfDay(minuteOfDay),
            color = if (enabled) TacticalTokens.TextPrimary else TacticalTokens.TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
        OutlinedButton(
            onClick = { onStep(30) },
            enabled = enabled,
            shape = SuspendControlShape,
            modifier = Modifier.heightIn(min = TacticalTokens.MinTouchTarget),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = "+30m",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
