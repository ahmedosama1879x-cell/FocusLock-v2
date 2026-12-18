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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
    CORE_SYSTEM_AND_ANTI_TAMPER,
    LAUNCHER_AND_NAVIGATION,
    BROWSER_AND_NETWORK_FORTRESS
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
    val livePreviewText: String? = null,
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

    data class SingleDns(
        val resolvedDurationMs: Long,
        val hostname: String
    ) : PendingArmConfirmation

    data class BatchHighImpact(
        val selectedLockKeys: List<String>,
        val batchDurationMs: Long,
        val adbResolvedMs: Long?,
        val installResolvedMs: Long?,
        val dnsResolvedMs: Long?,
        val dnsHostname: String?,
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

internal fun formatYoutubeRestrictLabel(mode: Int): String {
    return when (mode) {
        BrowserDnsPolicyManager.YOUTUBE_RESTRICT_STRICT -> "Strict"
        BrowserDnsPolicyManager.YOUTUBE_RESTRICT_MODERATE -> "Moderate"
        else -> "Off"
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
    val browserDns = policyStatus.browserDns
    val suspendedBrowsers = browserDns.suspendedSecondaryBrowserLabels
    val discoveredBrowsers = browserDns.discoveredSecondaryBrowsers
    val browserPreviewText = buildString {
        append("Approved: Chrome | Suspended Secondary Browsers: ")
        append(suspendedBrowsers.size)
        if (suspendedBrowsers.isNotEmpty()) {
            append("\nSuspended: ")
            append(suspendedBrowsers.joinToString(", "))
        } else {
            append("\nDetected Secondary Browsers: ")
            if (discoveredBrowsers.isEmpty()) {
                append("None")
            } else {
                append(discoveredBrowsers.joinToString(", ") { it.label })
            }
        }
    }
    val chromeCfg = browserDns.chromePolicyConfig
    val activeDnsDisplayHost = browserDns.livePrivateDnsHost ?: browserDns.configuredDnsHost

    return listOf(
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_INSTALL,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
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
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "ADB Debugging Lock",
            shortLabel = "ADB DEBUGGING LOCK",
            description = "Cuts off USB & Wireless ADB debugging immediately (DISALLOW_DEBUGGING_FEATURES).",
            statusSummary = "Status: ${if (policyStatus.isAdbLockArmed) "LOCKED" else "OPEN"} · min 12h enforced",
            isArmed = policyStatus.isAdbLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_LAUNCHER,
            section = LockSectionGroup.LAUNCHER_AND_NAVIGATION,
            title = "Lock Default Launcher (${SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE})",
            shortLabel = "LAUNCHER LOCK",
            description = "Pins Focus Launcher (${SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE}) as the persistent HOME app.",
            livePreviewText = "Active Home: ${policyStatus.activeHomeDisplay} | " +
                "Focus Launcher: ${if (policyStatus.focusLauncherInstalledAndReady) "READY" else "NOT INSTALLED / SUSPENDED"}",
            statusSummary = "Status: ${if (policyStatus.isLauncherLockArmed) "LOCKED (PINNED)" else "OPEN"}",
            isArmed = policyStatus.isLauncherLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner,
            activeNoticeTitle = if (policyStatus.isLauncherLockArmed && policyStatus.isRecentsLockArmed) {
                "Safety Interlock Active"
            } else {
                null
            },
            activeNoticeBody = if (policyStatus.isLauncherLockArmed && policyStatus.isRecentsLockArmed) {
                "Unlock Block Recent Apps first before releasing the default launcher."
            } else {
                null
            }
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_DEFAULT_APPS,
            section = LockSectionGroup.LAUNCHER_AND_NAVIGATION,
            title = "Lock Default Apps Settings",
            shortLabel = "DEFAULT APPS LOCK",
            description = "Blocks changing ALL default apps (Home, Browser, Phone, SMS) in Settings. Verify your active defaults above before arming.",
            livePreviewText = "Active Home: ${policyStatus.activeHomeDisplay} | Active Browser: ${browserDns.activeBrowserDisplay}",
            statusSummary = if (!policyStatus.defaultAppsSupported) {
                "Status: Requires Android 14+"
            } else {
                "Status: ${if (policyStatus.isDefaultAppsLockArmed) "LOCKED" else "OPEN"}"
            },
            isArmed = policyStatus.isDefaultAppsLockArmed,
            isSupported = policyStatus.defaultAppsSupported,
            canArm = isDeviceOwner && policyStatus.defaultAppsSupported,
            canDisarm = isDeviceOwner && policyStatus.defaultAppsSupported
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_RECENTS,
            section = LockSectionGroup.LAUNCHER_AND_NAVIGATION,
            title = "Block Recent Apps (One UI Home)",
            shortLabel = "RECENTS BLOCK",
            description = "Suspends One UI Home so tapping Recents triggers an admin-blocked popup. Requires Focus Launcher pinned as Home and 3-button navigation.",
            livePreviewText = if (!policyStatus.isLauncherLockArmed && !policyStatus.isRecentsLockArmed) {
                "Prerequisite: Arm Lock Default Launcher (${SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE}) first."
            } else {
                "Target: ${SystemPolicyManager.ONE_UI_HOME_PACKAGE} (${if (policyStatus.oneUiHomeInstalled) "Installed" else "Not Installed"})"
            },
            statusSummary = when {
                !policyStatus.oneUiHomeInstalled -> "Status: One UI Home not installed"
                policyStatus.isRecentsLockArmed -> "Status: LOCKED (One UI Home suspended)"
                else -> "Status: OPEN"
            },
            isArmed = policyStatus.isRecentsLockArmed,
            canArm = isDeviceOwner && policyStatus.oneUiHomeInstalled,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_BROWSER,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "Chrome-Only Browser Lock",
            shortLabel = "CHROME-ONLY LOCK",
            description = "Pins Google Chrome for http/https and suspends all secondary browsers (auto-sweeps newly installed browsers).",
            livePreviewText = browserPreviewText,
            statusSummary = "Status: ${if (policyStatus.isBrowserLockArmed) "LOCKED" else "OPEN"} · " +
                "Chrome: ${if (browserDns.chromeInstalledAndReady) "READY" else "UNAVAILABLE"}",
            isArmed = policyStatus.isBrowserLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_CHROME_POLICY,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "Managed Chrome Policy Lock",
            shortLabel = "CHROME POLICY",
            description = "Enforces Incognito disabled, DoH off, SafeSearch, YouTube Restrict, and URL Blocklist/Allowlist. Verify live enforcement anytime in Chrome by opening chrome://policy.",
            statusSummary = "Status: ${if (policyStatus.isChromePolicyLockArmed) "LOCKED" else "OPEN"} · " +
                "SafeSearch: ${if (chromeCfg.forceSafeSearch) "ON" else "OFF"} · " +
                "YT: ${formatYoutubeRestrictLabel(chromeCfg.youtubeRestrictMode)} · " +
                "StudyMode: ${if (chromeCfg.allowlistOnlyMode) "ON" else "OFF"} · " +
                "Rules: ${chromeCfg.urlBlocklist.size} block / ${chromeCfg.urlAllowlist.size} allow",
            isArmed = policyStatus.isChromePolicyLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_DNS,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "Custom Private DNS & VPN Lock",
            shortLabel = "PRIVATE DNS LOCK",
            description = "Locks Android Private DNS to a verified DoT host and disables Private DNS & VPN changes (DISALLOW_CONFIG_PRIVATE_DNS + DISALLOW_CONFIG_VPN).",
            statusSummary = when {
                !browserDns.dnsLockSupported -> "Status: Requires Android 10+"
                policyStatus.isDnsLockArmed -> "Status: LOCKED · Live OS DNS: $activeDnsDisplayHost"
                else -> "Status: OPEN · Selected Host: ${browserDns.configuredDnsHost}"
            },
            isArmed = policyStatus.isDnsLockArmed,
            isSupported = browserDns.dnsLockSupported,
            canArm = isDeviceOwner && browserDns.dnsLockSupported,
            canDisarm = isDeviceOwner && browserDns.dnsLockSupported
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
    onCancelCooldown: () -> Unit,
    extraContent: (@Composable () -> Unit)? = null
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
                if (!spec.livePreviewText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (spec.isArmed) Color(0xFF1D1318) else BgSurfaceAlt)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = spec.livePreviewText,
                            color = AccentGreen,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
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

        extraContent?.invoke()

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
internal fun ChromePolicyConfigPanel(
    config: ChromePolicyConfig,
    isPolicyLocked: Boolean,
    isBusy: Boolean,
    onUpdateConfig: (ChromePolicyConfig) -> Unit
) {
    val expandedState = rememberSaveable { mutableStateOf(false) }
    val blockInputState = rememberSaveable { mutableStateOf("") }
    val allowInputState = rememberSaveable { mutableStateOf("") }
    val showAllBlockRulesState = rememberSaveable { mutableStateOf(false) }
    val showAllAllowRulesState = rememberSaveable { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPolicyLocked) Color(0xFF1D1318) else BgSurfaceAlt)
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
                    text = "Chrome Rules & Study Mode",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isPolicyLocked) {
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

        if (config.allowlistOnlyMode && config.urlAllowlist.isEmpty()) {
            BatchNoticeBox(
                text = "Warning: Allowlist is empty — Chrome will block ALL websites until you add study domains!",
                accentColor = AccentRed,
                bgColor = Color(0xFF3A1A20)
            )
        }

        if (expandedState.value) {
            if (isPolicyLocked) {
                Text(
                    text = "Strict monotonic mode active: you can add blocklist rules, raise restrictions, or remove allowlist sites, but cannot weaken active protections.",
                    color = AccentAmber,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Force Google SafeSearch toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Force Google SafeSearch",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (isPolicyLocked && config.forceSafeSearch) {
                            LockSmallTag(
                                text = "LOCKED ON",
                                textColor = AccentAmber,
                                bgColor = Color(0xFF2B2418)
                            )
                        }
                    }
                    Text(
                        text = "Applies ForceGoogleSafeSearch in Chrome",
                        color = TextMuted,
                        fontSize = 10.sp
                    )
                }
                val safeSearchToggleEnabled = !isBusy && !(isPolicyLocked && config.forceSafeSearch)
                Switch(
                    checked = config.forceSafeSearch,
                    enabled = safeSearchToggleEnabled,
                    onCheckedChange = { next ->
                        feedbackState.value = null
                        onUpdateConfig(config.copy(forceSafeSearch = next))
                    }
                )
            }

            // YouTube Restrict segmented selector
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "YouTube Restrict Mode (${formatYoutubeRestrictLabel(config.youtubeRestrictMode)})",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val modes = listOf(
                        BrowserDnsPolicyManager.YOUTUBE_RESTRICT_OFF to "Off",
                        BrowserDnsPolicyManager.YOUTUBE_RESTRICT_MODERATE to "Moderate",
                        BrowserDnsPolicyManager.YOUTUBE_RESTRICT_STRICT to "Strict"
                    )
                    for ((modeVal, modeLabel) in modes) {
                        val isSelected = config.youtubeRestrictMode == modeVal
                        val canSelectMode = !isBusy && (!isPolicyLocked || modeVal >= config.youtubeRestrictMode)
                        CooldownChip(
                            label = if (!canSelectMode && isPolicyLocked) "$modeLabel [L]" else modeLabel,
                            selected = isSelected,
                            enabled = canSelectMode,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!isSelected) {
                                    feedbackState.value = null
                                    onUpdateConfig(config.copy(youtubeRestrictMode = modeVal))
                                }
                            }
                        )
                    }
                }
            }

            // Allowlist-Only Study Mode toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Allowlist-Only Study Mode",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (isPolicyLocked && config.allowlistOnlyMode) {
                            LockSmallTag(
                                text = "LOCKED ON",
                                textColor = AccentAmber,
                                bgColor = Color(0xFF2B2418)
                            )
                        }
                    }
                    Text(
                        text = "Pushes URLBlocklist = [\"*\"] (keeps your saved blocklist for later).",
                        color = TextMuted,
                        fontSize = 10.sp
                    )
                }
                val studyToggleEnabled = !isBusy && !(isPolicyLocked && config.allowlistOnlyMode)
                Switch(
                    checked = config.allowlistOnlyMode,
                    enabled = studyToggleEnabled,
                    onCheckedChange = { next ->
                        feedbackState.value = null
                        onUpdateConfig(config.copy(allowlistOnlyMode = next))
                    }
                )
            }

            feedbackState.value?.let { msg ->
                Text(
                    text = msg,
                    color = AccentAmber,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Bulk-Paste URLBlocklist Editor
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(BgSurface)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "URLBlocklist (${config.urlBlocklist.size} / ${BrowserDnsPolicyManager.MAX_CHROME_URL_RULES})",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (config.urlBlocklist.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                feedbackState.value = null
                                onUpdateConfig(config.copy(urlBlocklist = emptyList()))
                            },
                            enabled = !isBusy && !isPolicyLocked
                        ) {
                            Text(
                                text = if (isPolicyLocked) "Clear [Locked]" else "Clear All",
                                fontSize = 10.sp,
                                color = if (!isPolicyLocked && !isBusy) AccentRed else TextMuted
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = blockInputState.value,
                    onValueChange = { blockInputState.value = it },
                    placeholder = {
                        Text(
                            "Paste domains or URLs (newline or comma separated)\ne.g. youtube.com, reddit.com/r/all",
                            fontSize = 11.sp
                        )
                    },
                    enabled = !isBusy && config.urlBlocklist.size < BrowserDnsPolicyManager.MAX_CHROME_URL_RULES,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val parsed = BrowserDnsPolicyManager.parseBulkUrlRules(
                            blockInputState.value,
                            config.urlBlocklist
                        )
                        if (parsed.addedCount > 0) {
                            onUpdateConfig(config.copy(urlBlocklist = parsed.mergedRules))
                            blockInputState.value = ""
                        }
                        feedbackState.value = buildBulkFeedback("URLBlocklist", parsed)
                    },
                    enabled = !isBusy &&
                        blockInputState.value.isNotBlank() &&
                        config.urlBlocklist.size < BrowserDnsPolicyManager.MAX_CHROME_URL_RULES,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF283044))
                ) {
                    Text("Add Rules", fontSize = 12.sp)
                }

                if (config.urlBlocklist.isNotEmpty()) {
                    val visibleBlockRules = if (showAllBlockRulesState.value) {
                        config.urlBlocklist
                    } else {
                        config.urlBlocklist.take(25)
                    }
                    for (rule in visibleBlockRules) {
                        ChromeRuleRow(
                            rule = rule,
                            canRemove = !isBusy && !isPolicyLocked,
                            onRemove = {
                                feedbackState.value = null
                                onUpdateConfig(
                                    config.copy(urlBlocklist = config.urlBlocklist.filterNot { it == rule })
                                )
                            }
                        )
                    }
                    if (config.urlBlocklist.size > 25) {
                        TextButton(
                            onClick = { showAllBlockRulesState.value = !showAllBlockRulesState.value },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (showAllBlockRulesState.value) {
                                    "Show Fewer Rules"
                                } else {
                                    "Show All (${config.urlBlocklist.size} rules)"
                                },
                                fontSize = 10.sp,
                                color = AccentAmber
                            )
                        }
                    }
                }
            }

            // Bulk-Paste URLAllowlist Editor
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(BgSurface)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "URLAllowlist (${config.urlAllowlist.size} / ${BrowserDnsPolicyManager.MAX_CHROME_URL_RULES})",
                        color = TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (config.urlAllowlist.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                feedbackState.value = null
                                onUpdateConfig(config.copy(urlAllowlist = emptyList()))
                            },
                            enabled = !isBusy
                        ) {
                            Text(
                                text = "Clear All",
                                fontSize = 10.sp,
                                color = if (!isBusy) AccentRed else TextMuted
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = allowInputState.value,
                    onValueChange = { allowInputState.value = it },
                    placeholder = {
                        Text(
                            if (isPolicyLocked) {
                                "Locked while armed (cannot add allowed exceptions)"
                            } else {
                                "Paste study domains/URLs (newline or comma separated)\ne.g. wikipedia.org, developer.android.com"
                            },
                            fontSize = 11.sp
                        )
                    },
                    enabled = !isBusy &&
                        !isPolicyLocked &&
                        config.urlAllowlist.size < BrowserDnsPolicyManager.MAX_CHROME_URL_RULES,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        val parsed = BrowserDnsPolicyManager.parseBulkUrlRules(
                            allowInputState.value,
                            config.urlAllowlist
                        )
                        if (parsed.addedCount > 0) {
                            onUpdateConfig(config.copy(urlAllowlist = parsed.mergedRules))
                            allowInputState.value = ""
                        }
                        feedbackState.value = buildBulkFeedback("URLAllowlist", parsed)
                    },
                    enabled = !isBusy &&
                        !isPolicyLocked &&
                        allowInputState.value.isNotBlank() &&
                        config.urlAllowlist.size < BrowserDnsPolicyManager.MAX_CHROME_URL_RULES,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isPolicyLocked) "Add Allowed [Locked]" else "Add Allowed",
                        fontSize = 12.sp
                    )
                }

                if (config.urlAllowlist.isNotEmpty()) {
                    val visibleAllowRules = if (showAllAllowRulesState.value) {
                        config.urlAllowlist
                    } else {
                        config.urlAllowlist.take(25)
                    }
                    for (rule in visibleAllowRules) {
                        ChromeRuleRow(
                            rule = rule,
                            canRemove = !isBusy,
                            onRemove = {
                                feedbackState.value = null
                                onUpdateConfig(
                                    config.copy(urlAllowlist = config.urlAllowlist.filterNot { it == rule })
                                )
                            }
                        )
                    }
                    if (config.urlAllowlist.size > 25) {
                        TextButton(
                            onClick = { showAllAllowRulesState.value = !showAllAllowRulesState.value },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (showAllAllowRulesState.value) {
                                    "Show Fewer Allowed"
                                } else {
                                    "Show All (${config.urlAllowlist.size} allowed)"
                                },
                                fontSize = 10.sp,
                                color = AccentAmber
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildBulkFeedback(listName: String, parsed: BulkRuleParseResult): String {
    val parts = ArrayList<String>(4)
    parts.add("Added ${parsed.addedCount} to $listName")
    if (parsed.duplicateCount > 0) parts.add("${parsed.duplicateCount} duplicate")
    if (parsed.rejectedCount > 0) parts.add("${parsed.rejectedCount} invalid")
    if (parsed.truncatedCount > 0) {
        parts.add("${parsed.truncatedCount} truncated (max ${BrowserDnsPolicyManager.MAX_CHROME_URL_RULES})")
    }
    return parts.joinToString(" · ")
}

@Composable
private fun ChromeRuleRow(
    rule: String,
    canRemove: Boolean,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(BgSurfaceAlt)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = rule,
            color = TextPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(if (canRemove) Color(0xFF3A1A20) else BgSurface)
                .clickable(enabled = canRemove, onClick = onRemove)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "×",
                color = if (canRemove) AccentRed else TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
internal fun PrivateDnsConfigPanel(
    dnsHostInput: String,
    livePrivateDnsHost: String?,
    isDnsLocked: Boolean,
    isBusy: Boolean,
    onHostInputChange: (String) -> Unit,
    onSelectPresetHost: (String) -> Unit
) {
    val validation = remember(dnsHostInput) {
        BrowserDnsPolicyManager.validateDotHostname(dnsHostInput)
    }
    val normalizedCurrent = validation.normalizedHost
    val isAdGuardPreset = normalizedCurrent == BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY
    val isCloudflarePreset = normalizedCurrent == BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY
    val isCustomPreset = !isAdGuardPreset && !isCloudflarePreset
    val editingEnabled = !isDnsLocked && !isBusy

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isDnsLocked) Color(0xFF1D1318) else BgSurfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "DNS-over-TLS Hostname",
                color = TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (isDnsLocked) {
                LockSmallTag(
                    text = "OS LOCKED",
                    textColor = AccentAmber,
                    bgColor = Color(0xFF2B2418)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CooldownChip(
                label = "AdGuard Family",
                selected = isAdGuardPreset,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectPresetHost(BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY) }
            )
            CooldownChip(
                label = "Cloudflare Family",
                selected = isCloudflarePreset,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectPresetHost(BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY) }
            )
            CooldownChip(
                label = "Custom Host",
                selected = isCustomPreset,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!isCustomPreset) {
                        onHostInputChange("")
                    }
                }
            )
        }

        OutlinedTextField(
            value = if (isDnsLocked && !livePrivateDnsHost.isNullOrBlank()) livePrivateDnsHost else dnsHostInput,
            onValueChange = onHostInputChange,
            readOnly = !editingEnabled,
            enabled = editingEnabled,
            singleLine = true,
            label = { Text("Private DNS Host (port 853)", fontSize = 11.sp) },
            placeholder = { Text("family.adguard-dns.com", fontSize = 11.sp) },
            modifier = Modifier.fillMaxWidth()
        )

        if (!isDnsLocked) {
            if (validation.isValid) {
                Text(
                    text = "Valid DoT host: ${validation.normalizedHost}",
                    color = AccentGreen,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else {
                Text(
                    text = validation.errorMessage ?: "Invalid DoT hostname",
                    color = AccentRed,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            Text(
                text = "Live OS Private DNS: ${livePrivateDnsHost ?: validation.normalizedHost}",
                color = AccentAmber,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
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
    val launcherSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_LAUNCHER)
    val recentsSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_RECENTS)
    val dnsSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_DNS)

    val isAdbAlreadyArmed = specs.any { it.lockKey == CooldownManager.LOCK_KEY_ADB && it.isArmed }
    val isInstallAlreadyArmed = specs.any { it.lockKey == CooldownManager.LOCK_KEY_INSTALL && it.isArmed }
    val isLauncherAlreadyArmed = specs.any { it.lockKey == CooldownManager.LOCK_KEY_LAUNCHER && it.isArmed }

    val adbAndInstallCombined = (adbSelected || isAdbAlreadyArmed) &&
        (installSelected || isInstallAlreadyArmed) &&
        (adbSelected || installSelected)
    val highSecurityClamped = (adbSelected || safeBootSelected) &&
        batchDurationMs < CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
    val dnsHighSelected = dnsSelected &&
        batchDurationMs >= CooldownManager.DNS_LOCK_CONFIRM_MIN_DURATION_MS
    val recentsMissingLauncher = recentsSelected && !launcherSelected && !isLauncherAlreadyArmed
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
                    text = "Select All Safe skips ADB, Install, Recents, Default Apps & Private DNS (manual opt-in).",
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

                if (recentsMissingLauncher) {
                    BatchNoticeBox(
                        text = "Block Recent Apps requires Lock Default Launcher (${SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE}) to be armed first.",
                        accentColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                }

                if (dnsHighSelected) {
                    BatchNoticeBox(
                        text = "Private DNS & VPN Lock (${CooldownManager.formatDurationShort(batchDurationMs)}) uses DoT port 853 and blocks VPNs (confirmation required).",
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
                    dnsHighSelected ||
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

        is PendingArmConfirmation.SingleDns -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Lock Private DNS & VPN ($label)?"
            bodyText = "Host: ${confirmation.hostname}\n\n" +
                "Private DNS uses DNS-over-TLS (port 853) and disables VPNs for $label. " +
                "Public/campus captive-portal Wi-Fi networks that block port 853 may lose internet until you switch to mobile data or the cooldown expires."
            confirmButtonText = "Lock Private DNS ($label)"
        }

        is PendingArmConfirmation.BatchHighImpact -> {
            val items = ArrayList<String>(3)
            confirmation.adbResolvedMs?.let { ms ->
                items.add("• Lock ADB (${CooldownManager.formatDurationShort(ms)}) — cuts off USB & Wireless ADB immediately")
            }
            confirmation.installResolvedMs?.let { ms ->
                items.add("• Lock Installs (${CooldownManager.formatDurationShort(ms)}) — blocks Play Store & local FocusLock APK updates")
            }
            confirmation.dnsResolvedMs?.let { ms ->
                val dnsLabel = CooldownManager.formatDurationShort(ms)
                val hostSuffix = confirmation.dnsHostname?.let { " ($it)" } ?: ""
                items.add(
                    "• Private DNS & VPN$hostSuffix ($dnsLabel) — Private DNS uses DNS-over-TLS (port 853) and disables VPNs for $dnsLabel; captive-portal/port-853-blocked Wi-Fi may lose internet until you switch to mobile data or the cooldown expires"
                )
            }
            val combinedBoth = (confirmation.adbResolvedMs != null || confirmation.isAdbAlreadyArmed) &&
                (confirmation.installResolvedMs != null || confirmation.isInstallAlreadyArmed)
            val combinedWarning = if (combinedBoth) {
                "\n\nCRITICAL: Both ADB Debugging and Global Installs will be locked simultaneously, blocking all APK update paths until a cooldown finishes."
            } else {
                ""
            }
            titleText = when {
                confirmation.adbResolvedMs != null &&
                    confirmation.installResolvedMs == null &&
                    confirmation.dnsResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 -> {
                    val label = CooldownManager.formatDurationShort(confirmation.adbResolvedMs)
                    "Lock ADB ($label)?"
                }

                confirmation.installResolvedMs != null &&
                    confirmation.adbResolvedMs == null &&
                    confirmation.dnsResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 -> {
                    val label = CooldownManager.formatDurationShort(confirmation.installResolvedMs)
                    "Lock Installs ($label)?"
                }

                confirmation.dnsResolvedMs != null &&
                    confirmation.adbResolvedMs == null &&
                    confirmation.installResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 -> {
                    val label = CooldownManager.formatDurationShort(confirmation.dnsResolvedMs)
                    "Lock Private DNS ($label)?"
                }

                else -> "Confirm Batch Arm (${confirmation.selectedLockKeys.size} locks)?"
            }
            bodyText = "This batch includes high-impact restrictions:\n\n" +
                items.joinToString("\n") +
                "\n\nUnlocking requires waiting out each lock's full snapshotted cooldown.$combinedWarning"
            confirmButtonText = when {
                confirmation.adbResolvedMs != null &&
                    confirmation.installResolvedMs == null &&
                    confirmation.dnsResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 ->
                    "Lock ADB (${CooldownManager.formatDurationShort(confirmation.adbResolvedMs)})"
                confirmation.installResolvedMs != null &&
                    confirmation.adbResolvedMs == null &&
                    confirmation.dnsResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 ->
                    "Lock Installs (${CooldownManager.formatDurationShort(confirmation.installResolvedMs)})"
                confirmation.dnsResolvedMs != null &&
                    confirmation.adbResolvedMs == null &&
                    confirmation.installResolvedMs == null &&
                    confirmation.selectedLockKeys.size == 1 ->
                    "Lock Private DNS (${CooldownManager.formatDurationShort(confirmation.dnsResolvedMs)})"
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
    val defaultAppsLabel = when {
        !policyStatus.defaultAppsSupported -> "N/A (< API 34)"
        policyStatus.isDefaultAppsLockArmed -> "LOCKED"
        else -> "OPEN"
    }
    val addUserLocked = policyStatus.addUserOwnRestricted || policyStatus.addUserRestricted
    val browserDns = policyStatus.browserDns
    val suspendedBrowserCount = browserDns.suspendedSecondaryBrowserLabels.size
    val liveDnsHost = browserDns.livePrivateDnsHost ?: browserDns.configuredDnsHost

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
        OverviewStatusLine(
            label = "Default Launcher Lock",
            value = if (policyStatus.isLauncherLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isLauncherLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Default Apps Lock",
            value = defaultAppsLabel,
            valueColor = if (policyStatus.isDefaultAppsLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Recent Apps Block",
            value = if (policyStatus.isRecentsLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isRecentsLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Chrome-Only Browser Lock",
            value = if (policyStatus.isBrowserLockArmed) {
                "LOCKED ($suspendedBrowserCount susp)"
            } else {
                "OPEN"
            },
            valueColor = if (policyStatus.isBrowserLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Chrome Managed Policy",
            value = if (policyStatus.isChromePolicyLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isChromePolicyLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Private DNS & VPN Lock",
            value = when {
                !browserDns.dnsLockSupported -> "N/A (< API 29)"
                policyStatus.isDnsLockArmed -> "LOCKED ($liveDnsHost)"
                else -> "OPEN"
            },
            valueColor = if (policyStatus.isDnsLockArmed) AccentRed else TextMuted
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
