package com.focuslock.app

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    modifier: Modifier = Modifier
) {
    val dialerExpandedState = rememberSaveable { mutableStateOf(false) }
    val dialerDurationMsState = rememberSaveable(defaultAppLockDurationMs) {
        mutableLongStateOf(defaultAppLockDurationMs)
    }
    val batchSelectModeState = rememberSaveable { mutableStateOf(false) }
    val batchActionSuspendState = rememberSaveable { mutableStateOf(true) }
    val selectedPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val expandedRowDialersState = remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val suspendedCount = remember(apps) {
        apps.count { it.isSuspended }
    }

    val filteredApps = remember(apps, searchQuery, showSuspendedOnly) {
        val q = searchQuery.trim().lowercase()
        apps.filter { app ->
            val matchesFilter = !showSuspendedOnly || app.isSuspended || app.isHidden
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
        armedDurations
    ) {
        var count = 0
        for (app in apps) {
            val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
            val browserManaged = isBrowserLockArmed &&
                managedSecondaryBrowserPackages.contains(app.packageName)
            if ((app.isSuspended && (!browserManaged || armedDurations.containsKey(suspendKey))) ||
                app.isHidden
            ) {
                count++
            }
        }
        count
    }

    val controlsDisabled = isBatchAppMutating || busyPackages.isNotEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!isDeviceOwner) {
            InfoBanner(
                title = "Device Owner Required for App Suspension",
                body = "Read-only preview. When ready to switch from OwnDroid:\nadb shell dpm set-device-owner $packageName/.DeviceOwnerReceiver",
                accentColor = AccentAmber
            )
        }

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
                    .filter { it.isSuspended }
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

        OvernightScheduleCard(
            apps = apps,
            isBusy = controlsDisabled,
            isBrowserLockArmed = isBrowserLockArmed,
            managedSecondaryBrowserPackages = managedSecondaryBrowserPackages,
            armedDurations = armedDurations,
            onScheduleReconciled = onScheduleReconciled
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text("Search apps or package name...", fontSize = 13.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SUSPENDED: $suspendedCount / ${apps.size}  |  Frozen: ${hiddenPackages.size}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (hiddenPackages.isNotEmpty()) AccentAmber else TextSecondary,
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
                    color = AccentAmber,
                    maxLines = 1
                )
            }
        }

        if (totalLockedCount > 0) {
            OutlinedButton(
                onClick = onStartCooldownForAllLocked,
                enabled = isDeviceOwner && !controlsDisabled && eligibleCooldownQueueCount > 0,
                modifier = Modifier.fillMaxWidth()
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

        if (isInitialLoading) {
            Text(
                text = if (showSystemApps) "Loading installed & system packages..." else "Loading installed apps...",
                color = TextMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "UNIVERSAL APP DIALER",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    LockSmallTag(
                        text = "DEFAULT: $defaultLabel",
                        textColor = AccentAmber,
                        bgColor = BgSurfaceAlt
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Set default app timer or batch lock / ratchet selected apps upward.",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
            Text(
                text = if (expanded) "[HIDE]" else "[EXPAND]",
                color = AccentAmber,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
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
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = dialerLabel,
                            color = AccentAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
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
                    modifier = Modifier.fillMaxWidth()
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
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Select Suspended", fontSize = 10.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onSelectAllFrozen,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Select Frozen", fontSize = 10.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onClearSelection,
                        enabled = !isBusy && selectedPackages.isNotEmpty(),
                        modifier = Modifier.weight(0.6f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        Text("Clear", fontSize = 10.sp, maxLines = 1)
                    }
                }

                if (batchSelectMode || selectedPackages.isNotEmpty()) {
                    Text(
                        text = "Selected: ${selectedPackages.size} · Ready to lock or extend upward to $dialerLabel: $batchPlanCount",
                        color = TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Button(
                        onClick = onBatchLockOrRatchet,
                        enabled = isDeviceOwner && !isBusy && batchPlanCount > 0,
                        modifier = Modifier.fillMaxWidth(),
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
    val hasIndependentSuspendSnapshot = armedSuspendMs != null
    val isSuspendLocked = (item.isSuspended && (!isBrowserLockManaged || hasIndependentSuspendSnapshot)) ||
        suspendPending != null
    val isFreezeLocked = item.isHidden || freezePending != null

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
        !(item.isSuspended && isBrowserLockManaged) &&
        !(!item.isSuspended && isChromeBlockedByBrowserLock)

    val isHighlighted = item.isHidden || item.isSuspended || suspendPending != null || freezePending != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (isHighlighted) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                    .padding(end = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.label,
                        color = if (isHighlighted) AccentRed else TextPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (item.isHidden) {
                        LockSmallTag(
                            text = "FROZEN",
                            textColor = AccentRed,
                            bgColor = Color(0xFF3A1A20)
                        )
                    }
                    if (showSystemBadge) {
                        LockSmallTag(
                            text = "SYS",
                            textColor = AccentAmber,
                            bgColor = Color(0xFF2B2418)
                        )
                    }
                    if (item.isProtectedFromFreeze && !item.isHidden) {
                        LockSmallTag(
                            text = "Protected",
                            textColor = TextSecondary,
                            bgColor = BgSurfaceAlt
                        )
                    }
                }
                Text(
                    text = item.packageName,
                    color = TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            when {
                                item.isHidden && freezePending == null -> Color(0xFF2E7D32)
                                canTriggerFreeze -> Color(0xFF283044)
                                else -> BgSurfaceAlt
                            }
                        )
                        .clickable(enabled = canTriggerFreeze) {
                            onToggleFreeze(!item.isHidden)
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = freezeLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = when {
                            item.isHidden && canTriggerFreeze -> TextPrimary
                            canTriggerFreeze -> AccentAmber
                            else -> TextMuted
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Switch(
                    checked = item.isSuspended,
                    onCheckedChange = onToggleSuspend,
                    enabled = suspendSwitchEnabled
                )
            }
        }

        if (isBrowserLockManaged) {
            Text(
                text = if (hasIndependentSuspendSnapshot) {
                    "Locked by Chrome-Only Browser Lock (+ independent SUSPEND timer: ${CooldownManager.formatDurationShort(effectiveSuspendMs)})"
                } else {
                    "Locked by Chrome-Only Browser Lock"
                },
                color = AccentAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        } else if (isChromeBlockedByBrowserLock) {
            Text(
                text = "Approved browser under Chrome-Only Browser Lock",
                color = AccentGreen,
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
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isSuspendLocked) Color(0xFF332615) else BgSurfaceAlt)
                    .clickable(enabled = enabled) {
                        onToggleDialerTarget(suspendPillTarget)
                    }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text(
                    text = suspendPillText,
                    color = if (isSuspendLocked) AccentAmber else AccentGreen,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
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
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF332615))
                        .clickable(enabled = enabled) {
                            onToggleDialerTarget("freeze")
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = freezePillText,
                        color = AccentAmber,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isSuspendLocked) {
                        Text(
                            text = "Suspend Timer locked at ${CooldownManager.formatDurationShort(effectiveSuspendMs)} — tap longer slot to extend upward:",
                            color = AccentAmber,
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
                            color = TextSecondary,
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Freeze Timer locked at ${CooldownManager.formatDurationShort(effectiveFreezeMs)} — tap longer slot to extend upward:",
                        color = AccentAmber,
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Attach independent SUSPEND timer (persists even after Chrome-Only Browser Lock unlocks):",
                        color = TextSecondary,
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
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF283044))
                    ) {
                        Text(
                            text = "Lock App Timer (${CooldownManager.formatDurationShort(selectedBrowserTimerMsState.longValue)})",
                            fontSize = 11.sp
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
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF191115))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (isReady) {
                "$labelPrefix READY (00:00)"
            } else {
                "$labelPrefix COOLDOWN: ${CooldownManager.formatRemainingTime(remainingMs)}"
            },
            color = if (isReady) AccentGreen else AccentAmber,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )
        if (!blockedReason.isNullOrBlank()) {
            Text(
                text = blockedReason,
                color = AccentRed,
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
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Confirm Unlock Now", fontSize = 11.sp, maxLines = 1)
            }
            OutlinedButton(
                onClick = onCancel,
                enabled = canCancel,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text("Cancel (Keep Locked)", fontSize = 11.sp, maxLines = 1)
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
    onScheduleReconciled: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    val expandedState = rememberSaveable { mutableStateOf(false) }
    val rulesState = remember { mutableStateOf<List<ScheduleRule>>(emptyList()) }
    val targetPackagesState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val nowState = remember { mutableStateOf(ZonedDateTime.now()) }
    val isReconcilingState = remember { mutableStateOf(false) }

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

    val statusTag = when {
        isActive -> "ACTIVE"
        primaryRule.enabled -> "ARMED"
        else -> "OFF"
    }
    val statusColor = when {
        isActive -> AccentRed
        primaryRule.enabled -> AccentAmber
        else -> TextMuted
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (isActive) Color(0xFF26171C) else BgSurface),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expandedState.value = !expandedState.value }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Overnight Focus Schedule",
                        color = if (isActive) AccentRed else TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    LockSmallTag(
                        text = statusTag,
                        textColor = statusColor,
                        bgColor = BgSurfaceAlt
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleText,
                    color = if (isActive) AccentAmber else TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expandedState.value) "▲" else "▼",
                color = AccentAmber,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }

        if (expandedState.value) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF331B20))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Schedule active — edits locked until $unlockTimeText",
                            color = AccentRed,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Enable Schedule",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${formatMinuteOfDay(primaryRule.startMinuteOfDay)} – ${formatMinuteOfDay(primaryRule.endMinuteOfDay)}",
                            color = TextSecondary,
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
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        selected && editsEnabled -> Color(0xFF283554)
                                        selected -> Color(0xFF22283A)
                                        else -> BgSurfaceAlt
                                    }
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
                                    !editsEnabled -> TextMuted
                                    selected -> AccentAmber
                                    else -> TextSecondary
                                },
                                fontSize = 10.sp,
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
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
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        selected && editsEnabled -> Color(0xFF283554)
                                        selected -> Color(0xFF22283A)
                                        else -> BgSurfaceAlt
                                    }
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
                                    !editsEnabled && selected -> AccentAmber.copy(alpha = 0.6f)
                                    !editsEnabled -> TextMuted
                                    selected -> AccentAmber
                                    else -> TextSecondary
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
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
                            color = TextPrimary,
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
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Copy current suspended",
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (sortedAppsForSchedule.isEmpty()) {
                        Text(
                            text = "No eligible apps loaded yet.",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 160.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            for (app in sortedAppsForSchedule) {
                                val isSelected = targetPackagesState.value.contains(app.packageName)
                                val canToggleRow = addTargetsEnabled && (!isActive || !isSelected)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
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
                                        color = if (isSelected) TextPrimary else TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isSelected && isActive) {
                                        LockSmallTag(
                                            text = "LOCKED",
                                            textColor = AccentRed,
                                            bgColor = BgSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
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
            color = TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.weight(1f))
        OutlinedButton(
            onClick = { onStep(-30) },
            enabled = enabled,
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
            color = if (enabled) TextPrimary else TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
        OutlinedButton(
            onClick = { onStep(30) },
            enabled = enabled,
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
