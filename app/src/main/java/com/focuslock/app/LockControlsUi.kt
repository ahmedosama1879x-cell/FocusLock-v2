package com.focuslock.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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

@Immutable
internal enum class LockSectionGroup {
    APP_AND_BOOT,
    SYSTEM_HARDENING
}

@Immutable
internal data class LockFeatureSpec(
    val lockKey: String,
    val section: LockSectionGroup,
    val title: String,
    val shortLabel: String,
    val description: String,
    val statusSummary: String,
    val isArmed: Boolean,
    val isSupported: Boolean = true,
    val canArm: Boolean,
    val canDisarm: Boolean,
    val isHighSecurity: Boolean = CooldownManager.HIGH_SECURITY_LOCK_KEYS.contains(lockKey),
    val excludedFromSafeBatch: Boolean = CooldownManager.SAFE_BATCH_EXCLUDED_LOCK_KEYS.contains(lockKey),
    val activeNoticeTitle: String? = null,
    val activeNoticeBody: String? = null
)

@Immutable
internal sealed interface PendingArmConfirmation {
    data class SingleAdb(val resolvedDurationMs: Long) : PendingArmConfirmation
    data class SingleInstall(
        val resolvedDurationMs: Long,
        val isAdbAlreadyArmed: Boolean
    ) : PendingArmConfirmation

    data class BatchHighImpact(
        val selectedLockKeys: List<String>,
        val batchDurationMs: Long,
        val adbResolvedMs: Long?,
        val installResolvedMs: Long?,
        val isAdbAlreadyArmed: Boolean,
        val isInstallAlreadyArmed: Boolean
    ) : PendingArmConfirmation
}

internal fun formatPrivateSpaceStatusLabel(policyStatus: SystemPolicyStatus): String {
    return when {
        !policyStatus.isApi35OrHigher -> "N/A (< API 35)"
        policyStatus.privateProfileOwnRestricted -> "BLOCKED (API 35)"
        policyStatus.addPrivateProfileRestricted -> "OS-blocked (FocusLock: OPEN)"
        else -> "OPEN (API 35)"
    }
}

internal fun buildLockFeatureSpecs(
    isDeviceOwner: Boolean,
    policyStatus: SystemPolicyStatus,
    bootShieldEnabled: Boolean,
    hideBootShieldExitButton: Boolean
): List<LockFeatureSpec> {
    val privateSpaceLabel = formatPrivateSpaceStatusLabel(policyStatus)
    val userControlStatusLabel = when {
        !policyStatus.userControlSupported -> "N/A (< API 30)"
        policyStatus.isUserControlLockArmed -> "LOCKED"
        else -> "OPEN"
    }
    val addUserStatusLabel = if (policyStatus.addUserOwnRestricted || policyStatus.addUserRestricted) {
        "BLOCKED"
    } else {
        "OPEN"
    }

    return listOf(
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_INSTALL,
            section = LockSectionGroup.APP_AND_BOOT,
            title = "Global Install Lock",
            shortLabel = "INSTALL LOCK",
            description = "Blocks Play Store downloads and local/ADB APK installs (DISALLOW_INSTALL_APPS).",
            statusSummary = "Status: ${if (policyStatus.isInstallLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isInstallLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner,
            activeNoticeTitle = if (policyStatus.isInstallLockArmed) "APK Update Reminder" else null,
            activeNoticeBody = if (policyStatus.isInstallLockArmed) {
                "Install Lock blocks local and adb install updates for FocusLock itself until unlocked after its cooldown."
            } else {
                null
            }
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_UNINSTALL,
            section = LockSectionGroup.APP_AND_BOOT,
            title = "Global Uninstall Lock",
            shortLabel = "UNINSTALL LOCK",
            description = "Blocks uninstalling FocusLock and all other apps from Settings or launcher (DISALLOW_UNINSTALL_APPS + self-block).",
            statusSummary = "Status: ${if (policyStatus.isUninstallLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isUninstallLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_BOOT_SHIELD,
            section = LockSectionGroup.APP_AND_BOOT,
            title = "Boot Shield (20s on Boot)",
            shortLabel = "BOOT SHIELD",
            description = "Runs the 20s Lock Task shield once after device unlock on boot (20s hard auto-exit failsafe).",
            statusSummary = "Status: ${if (bootShieldEnabled) "LOCKED" else "OPEN"}",
            isArmed = bootShieldEnabled,
            canArm = isDeviceOwner,
            canDisarm = true
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT,
            section = LockSectionGroup.APP_AND_BOOT,
            title = "Hide Boot Shield Exit Button",
            shortLabel = "BOOT SHIELD EXIT HIDE",
            description = "Hides Exit Lock Task Now during Boot Shield only (20s failsafe always active; manual 10s test keeps Exit).",
            statusSummary = "Exit Button: ${if (hideBootShieldExitButton) "HIDDEN" else "VISIBLE"}",
            isArmed = hideBootShieldExitButton,
            canArm = isDeviceOwner,
            canDisarm = true
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_TIME_TAMPER,
            section = LockSectionGroup.SYSTEM_HARDENING,
            title = "Time Tamper Lock",
            shortLabel = "TIME LOCK",
            description = "Forces automatic network time/timezone and blocks Date & Time edits (DISALLOW_CONFIG_DATE_TIME).",
            statusSummary = "Date/Time: ${if (policyStatus.isTimeTamperLockArmed) "LOCKED" else "OPEN"} · " +
                "Auto Time/Zone: ${if (policyStatus.autoTimeEnabled && policyStatus.autoTimeZoneEnabled) "ON" else "OFF"}",
            isArmed = policyStatus.isTimeTamperLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_USER_CONTROL,
            section = LockSectionGroup.SYSTEM_HARDENING,
            title = "Force-Stop & Clear-Data Lock (FocusLock)",
            shortLabel = "FORCE-STOP LOCK",
            description = "Blocks manual Force stop & Clear data for FocusLock only (setUserControlDisabledPackages).",
            statusSummary = "Status: $userControlStatusLabel",
            isArmed = policyStatus.isUserControlLockArmed,
            isSupported = policyStatus.userControlSupported,
            canArm = isDeviceOwner && policyStatus.userControlSupported,
            canDisarm = isDeviceOwner && policyStatus.userControlSupported
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_PROFILE,
            section = LockSectionGroup.SYSTEM_HARDENING,
            title = "Block Private Space & New Users",
            shortLabel = "PROFILE & USER LOCK",
            description = "Blocks secondary users and Android 15 Private Space creation (DISALLOW_ADD_USER + DISALLOW_ADD_PRIVATE_PROFILE).",
            statusSummary = "Add User: $addUserStatusLabel | Private Space: $privateSpaceLabel",
            isArmed = policyStatus.isProfileBlockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_SAFE_BOOT,
            section = LockSectionGroup.SYSTEM_HARDENING,
            title = "Safe Mode Lock",
            shortLabel = "SAFE MODE LOCK",
            description = "Blocks booting into Android Safe Mode (DISALLOW_SAFE_BOOT).",
            statusSummary = "Status: ${if (policyStatus.isSafeBootLockArmed) "LOCKED" else "OPEN"} · min 12h enforced",
            isArmed = policyStatus.isSafeBootLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_ADB,
            section = LockSectionGroup.SYSTEM_HARDENING,
            title = "ADB Debugging Lock",
            shortLabel = "ADB DEBUGGING LOCK",
            description = "Cuts off USB & Wireless ADB debugging immediately (DISALLOW_DEBUGGING_FEATURES).",
            statusSummary = "Status: ${if (policyStatus.isAdbLockArmed) "LOCKED" else "OPEN"} · min 12h enforced",
            isArmed = policyStatus.isAdbLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        )
    )
}

@Composable
internal fun GuardedLockCard(
    spec: LockFeatureSpec,
    preferredDurationMs: Long,
    armedDurationMs: Long?,
    pendingCooldown: PendingCooldown?,
    cooldownRemainingMs: Long,
    isTimeTamperLockArmed: Boolean,
    isBusy: Boolean,
    onSelectDuration: (Long) -> Unit,
    onToggleLock: (Boolean) -> Unit,
    onConfirmUnlock: () -> Unit,
    onCancelCooldown: () -> Unit
) {
    val presets = remember(spec.lockKey) { CooldownManager.presetsForLockKey(spec.lockKey) }
    val resolvedPreferredMs = CooldownManager.resolveLockDurationMs(spec.lockKey, preferredDurationMs)
    val effectiveArmedMs = CooldownManager.resolveLockDurationMs(
        spec.lockKey,
        pendingCooldown?.durationMs ?: armedDurationMs ?: resolvedPreferredMs
    )
    val isTimerLocked = spec.isArmed || pendingCooldown != null
    val displayedDurationMs = if (isTimerLocked) effectiveArmedMs else resolvedPreferredMs
    val chipsEnabled = !isTimerLocked && !isBusy && spec.isSupported
    val switchEnabled = !isBusy && pendingCooldown == null &&
        (if (spec.isArmed) spec.canDisarm else spec.canArm)

    val showMultiDayTimeTip = CooldownManager.isMultiDayDuration(displayedDurationMs) &&
        !isTimeTamperLockArmed &&
        spec.lockKey != CooldownManager.LOCK_KEY_TIME_TAMPER

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (spec.isArmed) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = spec.title,
                        color = if (spec.isArmed) AccentRed else TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (spec.isHighSecurity) {
                        LockSmallTag(
                            text = "MIN 12H",
                            textColor = AccentAmber,
                            bgColor = Color(0xFF2B2418)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = spec.description,
                    color = TextSecondary,
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = spec.statusSummary,
                    color = if (spec.isArmed) AccentAmber else TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Switch(
                checked = spec.isArmed,
                onCheckedChange = onToggleLock,
                enabled = switchEnabled
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (spec.isArmed) Color(0xFF1D1318) else BgSurfaceAlt)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isTimerLocked) {
                    Text(
                        text = "Locked with ${CooldownManager.formatDurationShort(effectiveArmedMs)}",
                        color = AccentAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (pendingCooldown != null) "COOLING DOWN" else "TIMER LOCKED",
                        color = TextMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                } else {
                    Text(
                        text = "Unlock Timer",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Selected: ${CooldownManager.formatDurationShort(resolvedPreferredMs)}",
                        color = AccentGreen,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            CooldownPresetGrid(
                presets = presets,
                selectedDurationMs = displayedDurationMs,
                enabled = chipsEnabled,
                onSelectDuration = onSelectDuration
            )

            if (showMultiDayTimeTip) {
                Text(
                    text = "Tip: Arm Time Tamper Lock so reboots cannot bypass multi-day timers.",
                    color = AccentAmber,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (spec.activeNoticeTitle != null && spec.activeNoticeBody != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2B2418))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = spec.activeNoticeTitle,
                    color = AccentAmber,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = spec.activeNoticeBody,
                    color = TextPrimary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (pendingCooldown != null) {
            InlineCooldownActionPanel(
                labelPrefix = spec.shortLabel,
                remainingMs = cooldownRemainingMs,
                canConfirm = spec.canDisarm && !isBusy,
                canCancel = !isBusy,
                onConfirm = onConfirmUnlock,
                onCancel = onCancelCooldown
            )
        }
    }
}

@Composable
internal fun CooldownPresetGrid(
    presets: List<CooldownPreset>,
    selectedDurationMs: Long,
    enabled: Boolean,
    onSelectDuration: (Long) -> Unit
) {
    val rows = remember(presets) {
        if (presets.size <= 5) {
            listOf(presets)
        } else {
            presets.chunked(4)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (rowPresets in rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (preset in rowPresets) {
                    val isSelected = selectedDurationMs == preset.durationMs
                    CooldownChip(
                        label = preset.label,
                        selected = isSelected,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectDuration(preset.durationMs) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CooldownChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgColor = when {
        selected && enabled -> Color(0xFF332615)
        selected && !enabled -> Color(0xFF2E2116)
        else -> BgSurface
    }
    val textColor = when {
        selected -> AccentAmber
        enabled -> TextSecondary
        else -> TextMuted
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun InlineCooldownActionPanel(
    labelPrefix: String,
    remainingMs: Long,
    canConfirm: Boolean,
    canCancel: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val isReady = remainingMs <= 0L
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF191115))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (isReady) {
                "$labelPrefix UNLOCK READY (00:00)"
            } else {
                "$labelPrefix UNLOCK COOLDOWN: ${CooldownManager.formatRemainingTime(remainingMs)}"
            },
            color = if (isReady) AccentGreen else AccentAmber,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        Button(
            onClick = onConfirm,
            enabled = canConfirm && isReady,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
        ) {
            Text("Confirm Unlock Now")
        }
        OutlinedButton(
            onClick = onCancel,
            enabled = canCancel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Cancel Unlock (Keep Locked)")
        }
    }
}

@Composable
internal fun BatchArmCard(
    specs: List<LockFeatureSpec>,
    armedDurations: Map<String, Long>,
    preferredDurations: Map<String, Long>,
    expanded: Boolean,
    batchDurationMs: Long,
    selectedLockKeys: Set<String>,
    isDeviceOwner: Boolean,
    isTimeTamperLockArmed: Boolean,
    isBusy: Boolean,
    onToggleExpanded: () -> Unit,
    onSelectBatchDuration: (Long) -> Unit,
    onToggleBatchKey: (String) -> Unit,
    onSelectAllSafe: () -> Unit,
    onClearSelection: () -> Unit,
    onArmSelected: () -> Unit
) {
    val armedCount = specs.count { it.isArmed }
    val eligibleUnarmedKeys = remember(specs) {
        specs.filter { !it.isArmed && it.canArm }.map { it.lockKey }.toSet()
    }
    val effectiveSelectedKeys = remember(selectedLockKeys, eligibleUnarmedKeys) {
        selectedLockKeys.intersect(eligibleUnarmedKeys)
    }

    val adbSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_ADB)
    val installSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_INSTALL)
    val safeBootSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_SAFE_BOOT)
    val timeLockSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_TIME_TAMPER)

    val isAdbAlreadyArmed = specs.any { it.lockKey == CooldownManager.LOCK_KEY_ADB && it.isArmed }
    val isInstallAlreadyArmed = specs.any { it.lockKey == CooldownManager.LOCK_KEY_INSTALL && it.isArmed }

    val adbAndInstallCombined = (adbSelected || isAdbAlreadyArmed) &&
        (installSelected || isInstallAlreadyArmed) &&
        (adbSelected || installSelected)
    val highSecurityClamped = (adbSelected || safeBootSelected) &&
        batchDurationMs < CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
    val showMultiDayTip = CooldownManager.isMultiDayDuration(batchDurationMs) &&
        !isTimeTamperLockArmed &&
        !timeLockSelected &&
        effectiveSelectedKeys.isNotEmpty()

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
                        text = "BATCH ARM",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    LockSmallTag(
                        text = "$armedCount/${specs.size} ARMED",
                        textColor = if (armedCount > 0) AccentAmber else TextSecondary,
                        bgColor = BgSurfaceAlt
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Arm multiple unarmed protections at once with a shared timer.",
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                            text = "Batch Timer",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = CooldownManager.formatDurationShort(batchDurationMs),
                            color = AccentAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    CooldownPresetGrid(
                        presets = CooldownManager.STANDARD_PRESETS,
                        selectedDurationMs = batchDurationMs,
                        enabled = !isBusy,
                        onSelectDuration = onSelectBatchDuration
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSelectAllSafe,
                        enabled = !isBusy && isDeviceOwner,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Select All Safe", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onClearSelection,
                        enabled = !isBusy && effectiveSelectedKeys.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clear", fontSize = 12.sp, maxLines = 1)
                    }
                }

                Text(
                    text = "Select All Safe skips ADB Debugging & Global Install Lock (manual opt-in).",
                    color = TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    for (spec in specs) {
                        val isChecked = effectiveSelectedKeys.contains(spec.lockKey)
                        val rowSelectable = !spec.isArmed && spec.canArm && !isBusy
                        val resolvedTargetMs = CooldownManager.resolveLockDurationMs(
                            spec.lockKey,
                            batchDurationMs
                        )
                        val existingSnapMs = CooldownManager.resolveLockDurationMs(
                            spec.lockKey,
                            armedDurations[spec.lockKey]
                                ?: preferredDurations[spec.lockKey]
                                ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        spec.isArmed -> Color(0xFF1F161A)
                                        isChecked -> Color(0xFF23293A)
                                        else -> BgSurfaceAlt
                                    }
                                )
                                .clickable(enabled = rowSelectable) {
                                    onToggleBatchKey(spec.lockKey)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = spec.isArmed || isChecked,
                                    onCheckedChange = if (rowSelectable) {
                                        { onToggleBatchKey(spec.lockKey) }
                                    } else {
                                        null
                                    },
                                    enabled = rowSelectable
                                )
                                Column(modifier = Modifier.padding(start = 6.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = spec.title,
                                            color = if (spec.isArmed) TextMuted else TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (spec.excludedFromSafeBatch && !spec.isArmed) {
                                            LockSmallTag(
                                                text = "MANUAL",
                                                textColor = AccentRed,
                                                bgColor = Color(0xFF3A1A20)
                                            )
                                        }
                                    }
                                }
                            }

                            when {
                                spec.isArmed -> {
                                    Text(
                                        text = "ACTIVE (${CooldownManager.formatDurationShort(existingSnapMs)})",
                                        color = AccentGreen,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                !spec.isSupported -> {
                                    Text(
                                        text = "UNSUPPORTED",
                                        color = TextMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                resolvedTargetMs > batchDurationMs -> {
                                    Text(
                                        text = "-> ${CooldownManager.formatDurationShort(resolvedTargetMs)} min",
                                        color = AccentAmber,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                else -> {
                                    Text(
                                        text = "-> ${CooldownManager.formatDurationShort(resolvedTargetMs)}",
                                        color = if (isChecked) AccentAmber else TextMuted,
                                        fontSize = 10.sp,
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

                if (highSecurityClamped) {
                    BatchNoticeBox(
                        text = "12h minimum enforced: Safe Mode / ADB will arm at 12h instead of ${CooldownManager.formatDurationShort(batchDurationMs)}.",
                        accentColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }

                if (adbAndInstallCombined) {
                    BatchNoticeBox(
                        text = "High-lockout warning: Arming both ADB Debugging Lock and Global Install Lock blocks USB/Wireless ADB and local APK updates until a cooldown expires.",
                        accentColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                } else if (adbSelected) {
                    val adbResolved = CooldownManager.resolveLockDurationMs(
                        CooldownManager.LOCK_KEY_ADB,
                        batchDurationMs
                    )
                    BatchNoticeBox(
                        text = "ADB Debugging Lock selected: USB & Wireless ADB will cut off immediately (${CooldownManager.formatDurationShort(adbResolved)} cooldown).",
                        accentColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                } else if (installSelected && batchDurationMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS) {
                    BatchNoticeBox(
                        text = "Global Install Lock (${CooldownManager.formatDurationShort(batchDurationMs)}) selected: local APK updates for FocusLock will wait on this full cooldown.",
                        accentColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }

                if (showMultiDayTip) {
                    BatchNoticeBox(
                        text = "Tip: Arm Time Tamper Lock so reboots cannot bypass multi-day timers.",
                        accentColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }

                val requiresWarningColor = adbSelected ||
                    (installSelected && batchDurationMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS)
                Button(
                    onClick = onArmSelected,
                    enabled = isDeviceOwner && !isBusy && effectiveSelectedKeys.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (requiresWarningColor) AccentRed else Color(0xFF2E7D32)
                    )
                ) {
                    Text(
                        text = if (effectiveSelectedKeys.isEmpty()) {
                            "Select Unarmed Protections to Arm"
                        } else {
                            "Arm Selected (${effectiveSelectedKeys.size})"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchNoticeBox(
    text: String,
    accentColor: Color,
    bgColor: Color
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            color = accentColor,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
internal fun LockSmallTag(
    text: String,
    textColor: Color,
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
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}

@Composable
internal fun HighImpactLockConfirmDialog(
    confirmation: PendingArmConfirmation,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val titleText: String
    val bodyText: String
    val confirmButtonText: String

    when (confirmation) {
        is PendingArmConfirmation.SingleAdb -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Lock ADB Debugging ($label)?"
            bodyText = "USB and Wireless ADB will cut off immediately.\n\n" +
                "Unlocking requires waiting out the full $label cooldown (minimum 12h enforced). " +
                "While locked, future APK updates require local on-device install or waiting out the cooldown."
            confirmButtonText = "Lock ADB ($label)"
        }

        is PendingArmConfirmation.SingleInstall -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Lock Installs ($label)?"
            val adbNote = if (confirmation.isAdbAlreadyArmed) {
                "\n\nWARNING: ADB Debugging Lock is already active — both ADB and local APK installs will be blocked until a cooldown expires."
            } else {
                ""
            }
            bodyText = "Play Store downloads and local APK installs will be blocked immediately.\n\n" +
                "Local APK updates — including FocusLock updates while ADB is locked — must wait out the full $label cooldown before installing.$adbNote"
            confirmButtonText = "Lock Installs ($label)"
        }

        is PendingArmConfirmation.BatchHighImpact -> {
            val items = ArrayList<String>(2)
            confirmation.adbResolvedMs?.let { ms ->
                items.add("• Lock ADB (${CooldownManager.formatDurationShort(ms)}) — cuts off USB & Wireless ADB immediately")
            }
            confirmation.installResolvedMs?.let { ms ->
                items.add("• Lock Installs (${CooldownManager.formatDurationShort(ms)}) — blocks Play Store & local FocusLock APK updates")
            }
            val combinedBoth = (confirmation.adbResolvedMs != null || confirmation.isAdbAlreadyArmed) &&
                (confirmation.installResolvedMs != null || confirmation.isInstallAlreadyArmed)
            val combinedWarning = if (combinedBoth) {
                "\n\nCRITICAL: Both ADB Debugging and Global Installs will be locked simultaneously, blocking all APK update paths until a cooldown finishes."
            } else {
                ""
            }
            titleText = when {
                confirmation.adbResolvedMs != null && confirmation.installResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 -> {
                    val label = CooldownManager.formatDurationShort(confirmation.adbResolvedMs)
                    "Lock ADB ($label)?"
                }

                confirmation.installResolvedMs != null && confirmation.adbResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 -> {
                    val label = CooldownManager.formatDurationShort(confirmation.installResolvedMs)
                    "Lock Installs ($label)?"
                }

                else -> "Confirm Batch Arm (${confirmation.selectedLockKeys.size} locks)?"
            }
            bodyText = "This batch includes high-impact restrictions:\n\n" +
                items.joinToString("\n") +
                "\n\nUnlocking requires waiting out each lock's full snapshotted cooldown.$combinedWarning"
            confirmButtonText = when {
                confirmation.adbResolvedMs != null && confirmation.selectedLockKeys.size == 1 ->
                    "Lock ADB (${CooldownManager.formatDurationShort(confirmation.adbResolvedMs)})"
                confirmation.installResolvedMs != null && confirmation.selectedLockKeys.size == 1 ->
                    "Lock Installs (${CooldownManager.formatDurationShort(confirmation.installResolvedMs)})"
                else -> "Arm Selected (${confirmation.selectedLockKeys.size})"
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) {
                onDismiss()
            }
        },
        containerColor = BgSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = titleText,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Text(
                text = bodyText,
                fontSize = 13.sp
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy
            ) {
                Text("Cancel", color = TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
            ) {
                Text(confirmButtonText)
            }
        }
    )
}

@Composable
internal fun PolicyStatusOverviewCard(
    policyStatus: SystemPolicyStatus,
    bootShieldEnabled: Boolean,
    hideBootShieldExitButton: Boolean
) {
    val privateSpaceLabel = formatPrivateSpaceStatusLabel(policyStatus)
    val userControlLabel = when {
        !policyStatus.userControlSupported -> "N/A (< API 30)"
        policyStatus.isUserControlLockArmed -> "LOCKED"
        else -> "OPEN"
    }
    val addUserLocked = policyStatus.addUserOwnRestricted || policyStatus.addUserRestricted

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "VERIFIED POLICY STATUS",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = TextSecondary
        )
        OverviewStatusLine(
            label = "Global Install Lock",
            value = if (policyStatus.isInstallLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isInstallLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Global Uninstall Lock",
            value = if (policyStatus.isUninstallLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isUninstallLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Boot Shield (20s)",
            value = if (bootShieldEnabled) "LOCKED" else "OPEN",
            valueColor = if (bootShieldEnabled) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Boot Shield Exit Button",
            value = if (hideBootShieldExitButton) "HIDDEN" else "VISIBLE",
            valueColor = if (hideBootShieldExitButton) AccentAmber else TextMuted
        )
        OverviewStatusLine(
            label = "Auto Time / Time Zone",
            value = "${if (policyStatus.autoTimeEnabled) "ON" else "OFF"} / ${if (policyStatus.autoTimeZoneEnabled) "ON" else "OFF"}",
            valueColor = if (policyStatus.autoTimeEnabled && policyStatus.autoTimeZoneEnabled) AccentGreen else TextMuted
        )
        OverviewStatusLine(
            label = "Date/Time Lock",
            value = if (policyStatus.isTimeTamperLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isTimeTamperLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Force-Stop Lock",
            value = userControlLabel,
            valueColor = if (policyStatus.isUserControlLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Safe Mode Lock",
            value = if (policyStatus.isSafeBootLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isSafeBootLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "ADB Debugging Lock",
            value = if (policyStatus.isAdbLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isAdbLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Add User Block",
            value = if (addUserLocked) "BLOCKED" else "OPEN",
            valueColor = if (addUserLocked) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Private Space Block",
            value = privateSpaceLabel,
            valueColor = when {
                !policyStatus.isApi35OrHigher -> TextMuted
                policyStatus.privateProfileOwnRestricted -> AccentRed
                policyStatus.addPrivateProfileRestricted -> AccentAmber
                else -> TextMuted
            }
        )
    }
}

@Composable
private fun OverviewStatusLine(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}
