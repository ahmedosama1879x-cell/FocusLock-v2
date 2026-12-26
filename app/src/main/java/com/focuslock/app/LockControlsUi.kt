package com.focuslock.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.ui.components.AnthemInlayStrip
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.TacticalTokens

private val LockControlShape = RoundedCornerShape(TacticalTokens.CardRadius)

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
    val isOptIn: Boolean = false,
    val livePreviewText: String? = null,
    val activeNoticeTitle: String? = null,
    val activeNoticeBody: String? = null
)

@Immutable
internal data class BatchHighImpactItem(
    val lockKey: String,
    val title: String,
    val targetDurationMs: Long,
    val isRatchetUp: Boolean,
    val previousDurationMs: Long? = null,
    val cancelsCooldown: Boolean = false
)

@Immutable
internal sealed interface PendingArmConfirmation {
    data class SingleAdb(val resolvedDurationMs: Long) : PendingArmConfirmation
    data class SingleInstall(
        val resolvedDurationMs: Long,
        val isAdbAlreadyArmed: Boolean
    ) : PendingArmConfirmation

    data class SingleUnknownSources(
        val resolvedDurationMs: Long,
        val isAdbAlreadyArmed: Boolean
    ) : PendingArmConfirmation

    data class SingleAppsControl(
        val resolvedDurationMs: Long
    ) : PendingArmConfirmation

    data class SingleChromeAccountGuard(
        val resolvedDurationMs: Long
    ) : PendingArmConfirmation

    data class SingleDns(
        val resolvedDurationMs: Long,
        val hostname: String
    ) : PendingArmConfirmation

    data class SingleRatchetUp(
        val lockKey: String,
        val title: String,
        val fromDurationMs: Long,
        val toDurationMs: Long,
        val cancelsActiveCooldown: Boolean
    ) : PendingArmConfirmation

    data class BatchHighImpact(
        val selectedLockKeys: List<String>,
        val armCount: Int,
        val ratchetCount: Int,
        val batchDurationMs: Long,
        val highImpactItems: List<BatchHighImpactItem>,
        val dnsHostname: String?,
        val isAdbEffective: Boolean,
        val isInstallEffective: Boolean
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
    val installedSelectedCompanions = policyStatus.companionCandidates.filter { it.isSelected && it.isInstalled }
    val companionPreviewText = if (installedSelectedCompanions.isEmpty()) {
        "Select at least one companion app (e.g., Focus Launcher) first."
    } else {
        "Selected (${installedSelectedCompanions.size}): " +
            installedSelectedCompanions.joinToString(", ") { it.label }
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
            description = "Enforces DISALLOW_INSTALL_APPS + DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY to block new app installs.",
            statusSummary = "Status: ${if (policyStatus.isInstallLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isInstallLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner,
            activeNoticeTitle = if (policyStatus.isInstallLockArmed) "Self-Updater Notice" else null,
            activeNoticeBody = if (policyStatus.isInstallLockArmed) {
                "Verified FocusLock updates remain available via FocusLock Self-Updater while Self-Update Lock is OFF."
            } else {
                null
            }
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_SELF_UPDATE,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "FocusLock Self-Update Lock",
            shortLabel = "SELF-UPDATE LOCK",
            description = "Locks the verified anti-downgrade in-app FocusLock APK updater until its bounded cooldown expires.",
            statusSummary = "Status: ${if (policyStatus.isSelfUpdateLockArmed) "LOCKED" else "OPEN (Updater Ready)"}",
            isArmed = policyStatus.isSelfUpdateLockArmed,
            isOptIn = true,
            canArm = isDeviceOwner,
            canDisarm = true
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_APP_STORES,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Google Play & App Stores Lock",
            shortLabel = "APP STORES LOCK",
            description = "Suspends Google Play, Galaxy Store, known 3rd-party stores, and non-system REQUEST_INSTALL_PACKAGES stores (never touches WebView restrictions on Play Store).",
            statusSummary = buildString {
                val appStores = policyStatus.appStoresLock
                append("Status: ${if (appStores.isArmed) "LOCKED" else "OPEN"}")
                append(" · Known: ${appStores.detectedKnownStores.size}")
                append(" · 3rd-Party: ${appStores.detectedDynamicStores.size}")
                if (appStores.suspendedPackages.isNotEmpty()) {
                    append(" · Suspended: ${appStores.suspendedPackages.size}")
                }
            },
            isArmed = policyStatus.isAppStoresLockArmed,
            isOptIn = true,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Block APK Sideloading",
            shortLabel = "SIDELOAD LOCK",
            description = "Blocks sideloading APKs from Chrome/My Files while keeping Google Play Store open (DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY).",
            statusSummary = when {
                !policyStatus.unknownSourcesSupported -> "Status: Requires Android 10+"
                policyStatus.isUnknownSourcesLockArmed -> "Status: LOCKED"
                else -> "Status: OPEN"
            },
            isArmed = policyStatus.isUnknownSourcesLockArmed,
            isSupported = policyStatus.unknownSourcesSupported,
            canArm = isDeviceOwner && policyStatus.unknownSourcesSupported,
            canDisarm = isDeviceOwner && policyStatus.unknownSourcesSupported
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_SELF_UNINSTALL,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "FocusLock Uninstall Lock (Self-Protection)",
            shortLabel = "SELF-UNINSTALL LOCK",
            description = "Blocks uninstalling FocusLock itself (dpm.setUninstallBlocked) even when Global Uninstall Lock is OFF.",
            statusSummary = "Status: ${if (policyStatus.isSelfUninstallLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isSelfUninstallLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_UNINSTALL,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Global Uninstall Lock",
            shortLabel = "GLOBAL UNINSTALL LOCK",
            description = "Blocks uninstalling all apps from Settings or launcher (UserManager.DISALLOW_UNINSTALL_APPS) with its own independent timer.",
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
            lockKey = CooldownManager.LOCK_KEY_COMPANION_SHIELD,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Companion App Bundle Shield",
            shortLabel = "COMPANION SHIELD",
            description = "Protects companion apps (e.g., Focus Launcher) from force-stop, clear-data, and uninstall even when Global Uninstall Lock is OFF.",
            livePreviewText = companionPreviewText,
            statusSummary = if (policyStatus.isCompanionShieldLockArmed) {
                "Status: LOCKED (${policyStatus.activeShieldedCompanionPackages.size} shielded)"
            } else {
                "Status: OPEN · ${installedSelectedCompanions.size} selected"
            },
            isArmed = policyStatus.isCompanionShieldLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_WATCHDOG,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Watchdog Protection Time Lock",
            shortLabel = "WATCHDOG LOCK",
            description = "Locks WATCHDOG tab rules against weakening and guards Settings -> Accessibility -> Installed apps -> FocusLock plus Device Care sleeping rules. Pair with Prevent Force-Stop (user_control_lock) to block force-killing the service.",
            livePreviewText = "FocusLock Guard (Accessibility): ${if (policyStatus.settingsGuardAccessibilityEnabled) "ENABLED" else "DISABLED (Enable in Settings first)"}",
            statusSummary = "Status: ${if (policyStatus.isWatchdogLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isWatchdogLockArmed,
            canArm = true,
            canDisarm = true
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_OVERLAY_GUARD,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Appear-on-Top Guard (Overlay Only)",
            shortLabel = "OVERLAY GUARD",
            description = "Surgically blocks \"Appear on top\" with zero-timeout click intercept, instant touch-eating black shield overlay, and direct HOME bounce — WITHOUT disabling Force Stop, Clear Data, or Uninstall on other apps.",
            livePreviewText = "Scope: ${if (policyStatus.overlayGuardBlockEntireScreen) "Block Entire Screen" else "Protected Apps Only"} · " +
                "FocusLock Guard: ${if (policyStatus.settingsGuardAccessibilityEnabled) "ENABLED" else "DISABLED"}",
            statusSummary = "Status: ${if (policyStatus.isOverlayGuardLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isOverlayGuardLockArmed,
            canArm = true,
            canDisarm = true
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_ASSIST_KEYGUARD,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Android 15 Assist, User-Switch & Lock-Screen Shield",
            shortLabel = "ASSIST & SHORTCUTS",
            description = "Blocks Circle to Search / Assist screenshots (DISALLOW_ASSIST_CONTENT, API 35+), user switching (DISALLOW_USER_SWITCH), and lock-screen quick shortcuts (KEYGUARD_DISABLE_SHORTCUTS_ALL, keeps fingerprint/biometrics).",
            livePreviewText = if (policyStatus.secondaryUserCount > 0) {
                "Secondary Profile Audit: WARNING — ${policyStatus.secondaryUserCount} secondary user(s) detected!"
            } else {
                "Secondary Profile Audit: Secondary users detected: 0"
            },
            statusSummary = "Status: ${if (policyStatus.isAssistKeyguardLockArmed) "LOCKED" else "OPEN"} · " +
                "Assist: ${if (!policyStatus.assistContentSupported) "N/A" else if (policyStatus.assistContentOwnRestricted) "OFF" else "ON"} · " +
                "UserSwitch: ${if (policyStatus.userSwitchOwnRestricted) "OFF" else "ON"} · " +
                "Shortcuts: ${if (!policyStatus.keyguardShortcutsSupported) "N/A" else if (policyStatus.keyguardShortcutsDisabled) "OFF" else "ON"}",
            isArmed = policyStatus.isAssistKeyguardLockArmed,
            isSupported = policyStatus.assistContentSupported || policyStatus.userSwitchSupported || policyStatus.keyguardShortcutsSupported,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_OEM_ESCAPE,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "One UI 7 Escape-Hatch Shield (Opt-In)",
            shortLabel = "OEM ESCAPE SHIELD",
            description = "Hides selected Samsung One UI 7 escape hatches (Samsung Internet, Edge Panels, Bixby, Routines, Dual Messenger, etc.) monotonically while armed. Never touches Settings, SystemUI, WebView, GMS, Device Care, or IME.",
            livePreviewText = run {
                val sel = policyStatus.oemEscapeCandidates.filter { it.isSelected }
                if (sel.isEmpty()) {
                    "Select at least one installed One UI 7 escape-hatch app below before arming."
                } else {
                    "Selected (${sel.size}): ${sel.joinToString(", ") { it.label }}"
                }
            },
            statusSummary = if (policyStatus.isOemEscapeLockArmed) {
                val hiddenCount = policyStatus.oemEscapeCandidates.count { it.isSelected && it.isActivelyHidden }
                "Status: LOCKED ($hiddenCount hidden)"
            } else {
                val selectedCount = policyStatus.oemEscapeCandidates.count { it.isSelected }
                "Status: OPEN · $selectedCount selected"
            },
            isArmed = policyStatus.isOemEscapeLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_APPS_CONTROL,
            section = LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER,
            title = "Global App Control Lock",
            shortLabel = "APPS CONTROL LOCK",
            description = "System-wide Android restriction blocking Force Stop, Clear Data/Cache, Uninstall, and (where enforced by One UI 7) toggling \"Appear on top\" across ALL apps. Test with 30s first — malfunctioning apps cannot be force-stopped while active.",
            statusSummary = "Status: ${if (policyStatus.isAppsControlLockArmed) "LOCKED" else "OPEN"}",
            isArmed = policyStatus.isAppsControlLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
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
            description = "Cuts off USB & Wireless ADB debugging immediately (DISALLOW_DEBUGGING_FEATURES + ADB_ENABLED=0).",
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
            description = "Pins Google Chrome for http/https, blocks clearing Chrome data, and suspends all secondary browsers (auto-sweeps newly installed browsers).",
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
            title = "Managed Chrome Policy Lock v2",
            shortLabel = "CHROME POLICY",
            description = "Enforces 22 Android-verified Chrome policies (Incognito off, DoH off, SafeSites, direct proxy, Sync/Translate/Suggest off, SafeSearch, YouTube Restrict, anti-bypass URLBlocklist) and protects Chrome from Clear Data. Verify in chrome://policy.",
            statusSummary = "Status: ${if (policyStatus.isChromePolicyLockArmed) "LOCKED" else "OPEN"} · " +
                "SafeSearch: ${if (chromeCfg.forceSafeSearch) "ON" else "OFF"} · " +
                "YT: ${formatYoutubeRestrictLabel(chromeCfg.youtubeRestrictMode)} · " +
                "StudyMode: ${if (chromeCfg.allowlistOnlyMode) "ON" else "OFF"} · " +
                "Custom Rules: ${chromeCfg.urlBlocklist.size} block / ${chromeCfg.urlAllowlist.size} allow",
            isArmed = policyStatus.isChromePolicyLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "Chrome & Account Lock",
            shortLabel = "ACCOUNT GUARD",
            description = "Sign into all Google accounts you need BEFORE arming. Blocks adding/removing Google accounts system-wide without affecting Play Store. Also enforces Chrome BrowserSignin=2 (forced sign-in) + Incognito off.",
            statusSummary = "Status: ${if (policyStatus.isChromeAccountGuardLockArmed) "LOCKED" else "OPEN"} · " +
                "OS Accounts: ${if (policyStatus.modifyAccountsRestricted) "LOCKED" else "OPEN"} · " +
                "Chrome Policy: ${if (policyStatus.chromeAccountGuardPolicyActive) "ENFORCED" else "OFF"}",
            isArmed = policyStatus.isChromeAccountGuardLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner,
            isOptIn = true,
            activeNoticeTitle = if (policyStatus.isChromeAccountGuardLockArmed) "Google Accounts Locked" else null,
            activeNoticeBody = if (policyStatus.isChromeAccountGuardLockArmed) {
                "Adding or removing Google accounts is blocked system-wide (DISALLOW_MODIFY_ACCOUNTS) and Chrome forced sign-in (BrowserSignin=2) is active. Play Store remains unaffected."
            } else {
                null
            }
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_WEBVIEW_SHIELD,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "Per-App System WebView Shield",
            shortLabel = "WEBVIEW SHIELD",
            description = "Pushes com.android.browser:URLBlocklist, URLAllowlist & DoH-off restrictions directly to every installed user app plus Captive Portal, Gmail, Samsung Account & Settings so in-app WebViews cannot bypass Chrome policies.",
            livePreviewText = "Synced Apps: ${policyStatus.webViewShield.syncedPackageCount} | " +
                "Active Rules: ${policyStatus.webViewShield.effectiveBlockRuleCount} block / ${policyStatus.webViewShield.effectiveAllowRuleCount} allow",
            statusSummary = "Status: ${if (policyStatus.isWebViewShieldLockArmed) "LOCKED (${policyStatus.webViewShield.syncedPackageCount} apps)" else "OPEN"}",
            isArmed = policyStatus.isWebViewShieldLockArmed,
            canArm = isDeviceOwner,
            canDisarm = isDeviceOwner
        ),
        LockFeatureSpec(
            lockKey = CooldownManager.LOCK_KEY_DNS,
            section = LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS,
            title = "VPN & Network Settings Lock",
            shortLabel = "VPN & NET LOCK",
            description = "Locks Android Private DNS, VPN & Network Reset settings (DISALLOW_CONFIG_PRIVATE_DNS + DISALLOW_CONFIG_VPN + DISALLOW_NETWORK_RESET) using the DoT host configured in PRIVATE DNS (DoT) above.",
            statusSummary = when {
                !browserDns.dnsLockSupported -> "Status: Requires Android 10+"
                policyStatus.isDnsLockArmed -> "Status: LOCKED · Active DoT: $activeDnsDisplayHost"
                else -> "Status: OPEN · Target DoT: ${browserDns.configuredDnsHost}"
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
    val chipsEnabled = !isBusy && spec.isSupported
    val hasLongerSlot = presets.any { it.durationMs > effectiveArmedMs }
    val switchEnabled = !isBusy && pendingCooldown == null &&
        (if (spec.isArmed) spec.canDisarm else spec.canArm)

    val showMultiDayTimeTip = CooldownManager.isMultiDayDuration(displayedDurationMs) &&
        !isTimeTamperLockArmed &&
        spec.lockKey != CooldownManager.LOCK_KEY_TIME_TAMPER

    val cardMood = if (spec.isArmed) HudMood.LOCKED else HudMood.FOCUS

    TacticalCard(
        mood = cardMood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = TacticalTokens.MinTouchTarget),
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
                        if (spec.isArmed) {
                            PixelLockSprite(
                                tint = TacticalTokens.AccentLocked,
                                modifier = Modifier.size(16.dp)
                            )
                        } else {
                            PixelShieldSprite(
                                tint = TacticalTokens.AccentShield,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = spec.title,
                            color = if (spec.isArmed) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (spec.isHighSecurity) {
                            LockSmallTag(
                                text = "MIN 12H",
                                textColor = TacticalTokens.AccentReset,
                                bgColor = TacticalTokens.AccentReset.copy(alpha = 0.14f)
                            )
                        }
                        if (spec.isOptIn) {
                            LockSmallTag(
                                text = "OPT-IN",
                                textColor = TacticalTokens.AccentReady,
                                bgColor = TacticalTokens.AccentReady.copy(alpha = 0.14f)
                            )
                        }
                    }
                    if (!spec.livePreviewText.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(LockControlShape)
                                .background(TacticalTokens.BgElevated)
                                .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, LockControlShape)
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = spec.livePreviewText,
                                color = TacticalTokens.AccentReady,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = spec.description,
                        color = TacticalTokens.TextSecondary,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = spec.statusSummary,
                        color = if (spec.isArmed) TacticalTokens.AccentReset else TacticalTokens.TextMuted,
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
                    .clip(LockControlShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, LockControlShape)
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
                            color = TacticalTokens.AccentReset,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Text(
                            text = if (pendingCooldown != null) "COOLING DOWN" else "UPWARD ONLY",
                            color = if (hasLongerSlot) TacticalTokens.AccentReady else TacticalTokens.TextMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    } else {
                        Text(
                            text = "Unlock Timer",
                            color = TacticalTokens.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Text(
                            text = "Selected: ${CooldownManager.formatDurationShort(resolvedPreferredMs)}",
                            color = TacticalTokens.AccentShield,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                CooldownPresetGrid(
                    presets = presets,
                    selectedDurationMs = displayedDurationMs,
                    enabled = chipsEnabled,
                    lockedFloorDurationMs = if (isTimerLocked) effectiveArmedMs else null,
                    onSelectDuration = onSelectDuration
                )

                if (isTimerLocked && hasLongerSlot) {
                    Text(
                        text = "Tap a longer slot to extend immediately (upward only).",
                        color = TacticalTokens.AccentReady,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                if (showMultiDayTimeTip) {
                    Text(
                        text = "Tip: Arm Time Tamper Lock so reboots cannot bypass multi-day timers.",
                        color = TacticalTokens.AccentReset,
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
                        .clip(LockControlShape)
                        .background(TacticalTokens.AccentReset.copy(alpha = 0.12f))
                        .border(
                            width = TacticalTokens.BorderWidth,
                            color = TacticalTokens.AccentReset.copy(alpha = 0.45f),
                            shape = LockControlShape
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = spec.activeNoticeTitle,
                        color = TacticalTokens.AccentReset,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    Text(
                        text = spec.activeNoticeBody,
                        color = TacticalTokens.TextPrimary,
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
internal fun CompanionShieldConfigPanel(
    candidates: List<CompanionAppCandidate>,
    isShieldLocked: Boolean,
    isBusy: Boolean,
    onUpdateSelectedPackages: (Set<String>) -> Unit
) {
    val expandedState = rememberSaveable { mutableStateOf(false) }
    val selectedSet = remember(candidates) {
        candidates.filter { it.isSelected }.map { it.packageName }.toSet()
    }
    val installedSelectedCount = remember(candidates) {
        candidates.count { it.isSelected && it.isInstalled }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isShieldLocked) Color(0xFF1D1318) else BgSurfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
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
                    text = "Protected Companions ($installedSelectedCount)",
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

        if (installedSelectedCount == 0 && !isShieldLocked) {
            Text(
                text = "Select at least one companion app (e.g., Focus Launcher) first.",
                color = AccentAmber,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        if (expandedState.value) {
            if (isShieldLocked) {
                Text(
                    text = "One-way mode active: you can add new companion apps immediately, but removing already-protected apps waits for cooldown.",
                    color = AccentAmber,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            if (candidates.isEmpty()) {
                Text(
                    text = "No eligible user companion apps found.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            } else {
                for (candidate in candidates) {
                    val lockedChecked = isShieldLocked && candidate.isSelected
                    val canToggle = !isBusy && !lockedChecked && (candidate.isInstalled || candidate.isSelected)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (candidate.isSelected) Color(0xFF23293A) else BgSurface)
                            .clickable(enabled = canToggle) {
                                val next = if (candidate.isSelected) {
                                    selectedSet - candidate.packageName
                                } else {
                                    selectedSet + candidate.packageName
                                }
                                onUpdateSelectedPackages(next)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = candidate.isSelected,
                            onCheckedChange = if (canToggle) {
                                { checked ->
                                    val next = if (checked) {
                                        selectedSet + candidate.packageName
                                    } else {
                                        selectedSet - candidate.packageName
                                    }
                                    onUpdateSelectedPackages(next)
                                }
                            } else {
                                null
                            },
                            enabled = canToggle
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
                                    text = candidate.label,
                                    color = if (candidate.isSelected) TextPrimary else TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (candidate.isRecommendedCompanion) {
                                    LockSmallTag(
                                        text = "Recommended Companion",
                                        textColor = AccentGreen,
                                        bgColor = Color(0xFF1A2B22)
                                    )
                                }
                                if (lockedChecked) {
                                    LockSmallTag(
                                        text = "LOCKED ON",
                                        textColor = AccentAmber,
                                        bgColor = Color(0xFF2B2418)
                                    )
                                }
                            }
                            Text(
                                text = if (candidate.isInstalled) candidate.packageName else "${candidate.packageName} (not installed)",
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

@Composable
internal fun AccessibilityEnableHintPanel(
    message: String,
    isBusy: Boolean,
    onOpenAccessibilitySettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF2B2418))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = message,
            color = AccentAmber,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        OutlinedButton(
            onClick = onOpenAccessibilitySettings,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Open Accessibility Settings", fontSize = 12.sp)
        }
    }
}

@Composable
internal fun OverlayGuardConfigPanel(
    blockEntireScreen: Boolean,
    isGuardLocked: Boolean,
    isAccessibilityEnabled: Boolean,
    isBusy: Boolean,
    onUpdateBlockEntireScreen: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isGuardLocked) Color(0xFF1D1318) else BgSurfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Appear-on-Top Guard Scope",
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (isGuardLocked) {
                LockSmallTag(
                    text = if (blockEntireScreen) "LOCKED FULL" else "ONE-WAY",
                    textColor = AccentAmber,
                    bgColor = Color(0xFF2B2418)
                )
            }
        }

        val canSelectEntire = !isBusy
        val canSelectProtectedOnly = !isBusy && !(isGuardLocked && blockEntireScreen)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CooldownChip(
                label = "Block Entire Screen",
                selected = blockEntireScreen,
                enabled = canSelectEntire,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!blockEntireScreen) {
                        onUpdateBlockEntireScreen(true)
                    }
                }
            )
            CooldownChip(
                label = if (!canSelectProtectedOnly && isGuardLocked) "Protected Only [L]" else "Protected Only",
                selected = !blockEntireScreen,
                enabled = canSelectProtectedOnly,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (blockEntireScreen) {
                        onUpdateBlockEntireScreen(false)
                    }
                }
            )
        }

        Text(
            text = if (blockEntireScreen) {
                "Default (strongest on One UI 7): blocks the entire \"Appear on top\" inline switch list."
            } else {
                "Protected Apps Only: allows toggling \"Appear on top\" for unrelated apps; blocks only FocusLock & protected companions."
            },
            color = TextMuted,
            fontSize = 10.sp
        )

        if (isGuardLocked && blockEntireScreen) {
            Text(
                text = "Monotonic while armed: cannot weaken to Protected Apps Only until cooldown completes.",
                color = AccentAmber,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        } else if (isGuardLocked) {
            Text(
                text = "You can strengthen to Block Entire Screen immediately while armed.",
                color = AccentGreen,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        if (!isAccessibilityEnabled) {
            OutlinedButton(
                onClick = onOpenAccessibilitySettings,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Accessibility Settings", fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun PrivateDnsConfigPanel(
    dnsHostInput: String,
    isCustomMode: Boolean,
    livePrivateDnsHost: String?,
    isDnsLocked: Boolean,
    isBusy: Boolean,
    onHostInputChange: (String) -> Unit,
    onSelectPresetHost: (String) -> Unit,
    onSelectCustomMode: () -> Unit
) {
    val validation = remember(dnsHostInput) {
        BrowserDnsPolicyManager.validateDotHostname(dnsHostInput)
    }
    val normalizedCurrent = validation.normalizedHost
    val isAdGuardPreset = !isCustomMode && normalizedCurrent == BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY
    val isCloudflarePreset = !isCustomMode && normalizedCurrent == BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY
    val isCustomSelected = isCustomMode || (!isAdGuardPreset && !isCloudflarePreset)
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
                label = "AdGuard",
                selected = isAdGuardPreset,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectPresetHost(BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY) }
            )
            CooldownChip(
                label = "Cloudflare",
                selected = isCloudflarePreset,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelectPresetHost(BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY) }
            )
            CooldownChip(
                label = "Custom",
                selected = isCustomSelected,
                enabled = editingEnabled,
                modifier = Modifier.weight(1f),
                onClick = onSelectCustomMode
            )
        }

        val shownHostText = when {
            isDnsLocked && !livePrivateDnsHost.isNullOrBlank() -> livePrivateDnsHost
            dnsHostInput.isNotBlank() -> dnsHostInput.trim()
            else -> "Enter custom TLS hostname below"
        }
        Text(
            text = "Host: $shownHostText",
            color = if (isDnsLocked) AccentAmber else TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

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
            if (!livePrivateDnsHost.isNullOrBlank() &&
                !livePrivateDnsHost.equals(validation.normalizedHost, ignoreCase = true)
            ) {
                Text(
                    text = "Current OS Private DNS: $livePrivateDnsHost",
                    color = TextMuted,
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
    lockedFloorDurationMs: Long? = null,
    onSelectDuration: (Long) -> Unit
) {
    // 9 standard presets -> crisp 3x3 grid; 6 high-security presets -> crisp 2x3 grid
    val rows = remember(presets) { presets.chunked(3) }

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
                    val isRatchetMode = lockedFloorDurationMs != null
                    val isCurrentSnapshot = isRatchetMode && preset.durationMs == lockedFloorDurationMs
                    val isUpwardSlot = isRatchetMode && preset.durationMs > lockedFloorDurationMs!!
                    val isSelected = if (isRatchetMode) {
                        isCurrentSnapshot
                    } else {
                        selectedDurationMs == preset.durationMs
                    }
                    val chipEnabled = if (isRatchetMode) {
                        enabled && isUpwardSlot
                    } else {
                        enabled
                    }
                    val chipLabel = if (isUpwardSlot) "↑ ${preset.label}" else preset.label
                    CooldownChip(
                        label = chipLabel,
                        selected = isSelected,
                        enabled = chipEnabled,
                        isUpwardRatchet = isUpwardSlot,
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
    isUpwardRatchet: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgColor = when {
        selected && enabled -> TacticalTokens.AccentReset.copy(alpha = 0.16f)
        selected && !enabled -> TacticalTokens.AccentReset.copy(alpha = 0.10f)
        isUpwardRatchet && enabled -> TacticalTokens.AccentReady.copy(alpha = 0.12f)
        else -> TacticalTokens.BgSurface
    }
    val borderColor = when {
        selected -> TacticalTokens.AccentReset.copy(alpha = 0.55f)
        isUpwardRatchet && enabled -> TacticalTokens.AccentReady.copy(alpha = 0.45f)
        else -> TacticalTokens.BorderHairline
    }
    val textColor = when {
        selected -> TacticalTokens.AccentReset
        isUpwardRatchet && enabled -> TacticalTokens.AccentReady
        enabled -> TacticalTokens.TextSecondary
        else -> TacticalTokens.TextMuted
    }

    Box(
        modifier = modifier
            .clip(LockControlShape)
            .background(bgColor)
            .border(TacticalTokens.BorderWidth, borderColor, LockControlShape)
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
            softWrap = false,
            overflow = TextOverflow.Ellipsis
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
            .clip(LockControlShape)
            .background(TacticalTokens.BgElevated)
            .border(
                width = TacticalTokens.BorderWidth,
                color = if (isReady) TacticalTokens.AccentReady.copy(alpha = 0.45f) else TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                shape = LockControlShape
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (isReady) {
                "$labelPrefix UNLOCK READY (00:00)"
            } else {
                "$labelPrefix UNLOCK COOLDOWN: ${CooldownManager.formatRemainingTime(remainingMs)}"
            },
            color = if (isReady) TacticalTokens.AccentReady else TacticalTokens.AccentReset,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        Button(
            onClick = onConfirm,
            enabled = canConfirm && isReady,
            shape = LockControlShape,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TacticalTokens.MinTouchTarget),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
        ) {
            Text("Confirm Unlock Now")
        }
        OutlinedButton(
            onClick = onCancel,
            enabled = canCancel,
            shape = LockControlShape,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TacticalTokens.MinTouchTarget)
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
    pendingCooldowns: Map<String, PendingCooldown>,
    hasInstalledSelectedCompanions: Boolean,
    hasInstalledSelectedOemEscape: Boolean,
    isSettingsGuardEnabled: Boolean,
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
    val eligibleKeys = remember(
        specs,
        armedDurations,
        preferredDurations,
        batchDurationMs,
        hasInstalledSelectedCompanions,
        hasInstalledSelectedOemEscape,
        isSettingsGuardEnabled
    ) {
        specs.filter { spec ->
            if (!spec.isSupported) return@filter false
            if (!spec.isArmed) {
                val requiresAccessibility = spec.lockKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                    spec.lockKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD
                spec.canArm &&
                    (spec.lockKey != CooldownManager.LOCK_KEY_COMPANION_SHIELD || hasInstalledSelectedCompanions) &&
                    (spec.lockKey != CooldownManager.LOCK_KEY_OEM_ESCAPE || hasInstalledSelectedOemEscape) &&
                    (!requiresAccessibility || isSettingsGuardEnabled)
            } else {
                val resolvedTargetMs = CooldownManager.resolveLockDurationMs(spec.lockKey, batchDurationMs)
                val existingSnapMs = CooldownManager.resolveLockDurationMs(
                    spec.lockKey,
                    armedDurations[spec.lockKey]
                        ?: preferredDurations[spec.lockKey]
                        ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                )
                resolvedTargetMs > existingSnapMs
            }
        }.map { it.lockKey }.toSet()
    }
    val effectiveSelectedKeys = remember(selectedLockKeys, eligibleKeys) {
        selectedLockKeys.intersect(eligibleKeys)
    }
    val specByKey = remember(specs) { specs.associateBy { it.lockKey } }

    val selectedArmKeys = remember(effectiveSelectedKeys, specByKey) {
        effectiveSelectedKeys.filter { specByKey[it]?.isArmed == false }
    }
    val selectedRatchetKeys = remember(effectiveSelectedKeys, specByKey) {
        effectiveSelectedKeys.filter { specByKey[it]?.isArmed == true }
    }

    val adbSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_ADB)
    val installSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_INSTALL)
    val unknownSourcesSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_UNKNOWN_SOURCES)
    val appsControlSelected = effectiveSelectedKeys.contains(CooldownManager.LOCK_KEY_APPS_CONTROL)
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
    val batchLabel = CooldownManager.formatDurationShort(batchDurationMs)

    val batchMood = if (armedCount > 0) HudMood.LOCKED else HudMood.FOCUS

    TacticalCard(
        mood = batchMood,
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
            if (armedCount > 0) {
                PixelLockSprite(
                    tint = TacticalTokens.AccentLocked,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                PixelShieldSprite(
                    tint = TacticalTokens.AccentShield,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "BATCH ARM & RATCHET",
                    color = TacticalTokens.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                LockSmallTag(
                    text = "$armedCount/${specs.size} ARMED",
                    textColor = if (armedCount > 0) TacticalTokens.AccentLocked else TacticalTokens.TextSecondary,
                    bgColor = if (armedCount > 0) TacticalTokens.AccentLocked.copy(alpha = 0.14f) else TacticalTokens.BgElevated
                )
                Text(
                    text = "Arm unarmed protections or extend armed locks upward together.",
                    color = TacticalTokens.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expanded) "[HIDE]" else "[EXPAND]",
                color = if (armedCount > 0) TacticalTokens.AccentLocked else TacticalTokens.AccentShield,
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
                    .padding(
                        start = TacticalTokens.CardPadding,
                        end = TacticalTokens.CardPadding,
                        bottom = TacticalTokens.CardPadding
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(LockControlShape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, LockControlShape)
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
                            text = batchLabel,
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
                    text = if (isSettingsGuardEnabled) {
                        "Select All Safe skips ADB, Install, Sideload, Apps Control, One UI Escape, Recents, Default Apps & Private DNS (manual opt-in)."
                    } else {
                        "Select All Safe skips ADB, Install, Sideload, Apps Control, One UI Escape, Recents, Default Apps & Private DNS. Watchdog Lock & Appear-on-Top Guard skipped until FocusLock Guard Accessibility is enabled."
                    },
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
                        val resolvedTargetMs = CooldownManager.resolveLockDurationMs(
                            spec.lockKey,
                            batchDurationMs
                        )
                        val existingSnapMs = CooldownManager.resolveLockDurationMs(
                            spec.lockKey,
                            pendingCooldowns[spec.lockKey]?.durationMs
                                ?: armedDurations[spec.lockKey]
                                ?: preferredDurations[spec.lockKey]
                                ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                        )
                        val isUpgradeEligible = spec.isArmed && spec.isSupported && resolvedTargetMs > existingSnapMs
                        val missingCompanionSelection =
                            spec.lockKey == CooldownManager.LOCK_KEY_COMPANION_SHIELD &&
                                !spec.isArmed &&
                                !hasInstalledSelectedCompanions
                        val missingOemEscapeSelection =
                            spec.lockKey == CooldownManager.LOCK_KEY_OEM_ESCAPE &&
                                !spec.isArmed &&
                                !hasInstalledSelectedOemEscape
                        val missingAccessibilityGuard =
                            (spec.lockKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                                spec.lockKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD) &&
                                !spec.isArmed &&
                                !isSettingsGuardEnabled
                        val rowSelectable = eligibleKeys.contains(spec.lockKey) && !isBusy

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        isChecked && isUpgradeEligible -> Color(0xFF1A2B22)
                                        isChecked -> Color(0xFF23293A)
                                        spec.isArmed -> Color(0xFF1F161A)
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
                                    checked = if (spec.isArmed && !isUpgradeEligible) true else isChecked,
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
                                            color = if (spec.isArmed && !isUpgradeEligible) TextMuted else TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (spec.excludedFromSafeBatch && rowSelectable) {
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
                                !spec.isSupported -> {
                                    Text(
                                        text = "UNSUPPORTED",
                                        color = TextMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                isUpgradeEligible -> {
                                    Text(
                                        text = "UPGRADE ${CooldownManager.formatDurationShort(existingSnapMs)} -> ${CooldownManager.formatDurationShort(resolvedTargetMs)}",
                                        color = if (isChecked) AccentGreen else AccentAmber,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                spec.isArmed -> {
                                    Text(
                                        text = "Already >= ${CooldownManager.formatDurationShort(resolvedTargetMs)} (${CooldownManager.formatDurationShort(existingSnapMs)})",
                                        color = TextMuted,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                missingAccessibilityGuard -> {
                                    Text(
                                        text = "ENABLE ACCESSIBILITY",
                                        color = AccentAmber,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                missingCompanionSelection || missingOemEscapeSelection -> {
                                    Text(
                                        text = "SELECT APP",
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
                        text = "12h minimum enforced: Safe Mode / ADB will use 12h instead of $batchLabel.",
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

                if (appsControlSelected) {
                    BatchNoticeBox(
                        text = "Global App Control Lock selected: blocks Force Stop, Clear Data/Cache, Uninstall, and (on One UI 7) Appear on top across ALL apps.",
                        accentColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                }

                if (unknownSourcesSelected) {
                    BatchNoticeBox(
                        text = "Block APK Sideloading selected: local FocusLock APK updates wait on this cooldown while ADB is locked.",
                        accentColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }

                if (dnsHighSelected) {
                    BatchNoticeBox(
                        text = "Private DNS & VPN Lock ($batchLabel) uses DoT port 853 and blocks VPNs (confirmation required).",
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
                        text = "Global Install Lock ($batchLabel) selected: local APK updates for FocusLock will wait on this full cooldown.",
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
                    appsControlSelected ||
                    dnsHighSelected ||
                    (unknownSourcesSelected && batchDurationMs >= CooldownManager.UNKNOWN_SOURCES_CONFIRM_MIN_DURATION_MS) ||
                    (installSelected && batchDurationMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS)
                Button(
                    onClick = onArmSelected,
                    enabled = isDeviceOwner && !isBusy && effectiveSelectedKeys.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (requiresWarningColor) AccentRed else Color(0xFF2E7D32)
                    )
                ) {
                    val buttonText = when {
                        selectedArmKeys.isNotEmpty() && selectedRatchetKeys.isNotEmpty() ->
                            "Arm (${selectedArmKeys.size}) & Ratchet Up (${selectedRatchetKeys.size}) -> $batchLabel"
                        selectedRatchetKeys.isNotEmpty() ->
                            "Ratchet Up Selected (${selectedRatchetKeys.size}) -> $batchLabel"
                        selectedArmKeys.isNotEmpty() ->
                            "Arm Selected (${selectedArmKeys.size}) -> $batchLabel"
                        else -> "Select Protections to Arm or Ratchet Up"
                    }
                    Text(text = buttonText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun BatchNoticeBox(
    text: String,
    accentColor: Color,
    bgColor: Color
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LockControlShape)
            .background(bgColor)
            .border(TacticalTokens.BorderWidth, accentColor.copy(alpha = 0.35f), LockControlShape)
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
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(LockControlShape)
            .background(bgColor)
            .border(TacticalTokens.BorderWidth, textColor.copy(alpha = 0.35f), LockControlShape)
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

        is PendingArmConfirmation.SingleUnknownSources -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Block APK Sideloading ($label)?"
            val adbNote = if (confirmation.isAdbAlreadyArmed) {
                "\n\nWARNING: ADB Debugging Lock is already active — local FocusLock APK updates will wait on this $label cooldown."
            } else {
                ""
            }
            bodyText = "Sideloading APKs from Chrome/My Files is blocked immediately while Google Play Store remains open.\n\n" +
                "Local FocusLock APK updates wait on this cooldown while ADB is locked.$adbNote"
            confirmButtonText = "Block Sideloading ($label)"
        }

        is PendingArmConfirmation.SingleAppsControl -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Arm Global App Control Lock ($label)?"
            bodyText = "System-wide Android restriction (DISALLOW_APPS_CONTROL) blocking Force Stop, Clear Data/Cache, Uninstall, and (where enforced by One UI 7) toggling \"Appear on top\" across ALL apps.\n\n" +
                "Test with 30s first — malfunctioning apps cannot be force-stopped while active."
            confirmButtonText = "Lock App Control ($label)"
        }

        is PendingArmConfirmation.SingleChromeAccountGuard -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Arm Chrome & Account Lock ($label)?"
            bodyText = "Sign into all Google accounts you need BEFORE arming. Blocks adding/removing Google accounts system-wide without affecting Play Store.\n\n" +
                "Also enforces Chrome BrowserSignin=2 (forced sign-in) and IncognitoModeAvailability=1. Reversible after the $label cooldown or via Emergency Recovery Vault."
            confirmButtonText = "Lock Accounts ($label)"
        }

        is PendingArmConfirmation.SingleDns -> {
            val label = CooldownManager.formatDurationShort(confirmation.resolvedDurationMs)
            titleText = "Lock Private DNS & VPN ($label)?"
            bodyText = "Host: ${confirmation.hostname}\n\n" +
                "Private DNS uses DNS-over-TLS (port 853) and disables VPNs for $label. " +
                "Public/campus captive-portal Wi-Fi networks that block port 853 may lose internet until you switch to mobile data or the cooldown expires."
            confirmButtonText = "Lock Private DNS ($label)"
        }

        is PendingArmConfirmation.SingleRatchetUp -> {
            val fromLabel = CooldownManager.formatDurationShort(confirmation.fromDurationMs)
            val toLabel = CooldownManager.formatDurationShort(confirmation.toDurationMs)
            titleText = "Extend ${confirmation.title} from $fromLabel to $toLabel?"
            val cooldownNote = if (confirmation.cancelsActiveCooldown) {
                "\n\nThis also cancels your active unlock countdown."
            } else {
                ""
            }
            bodyText = "Your snapshotted lock duration will increase immediately from $fromLabel to $toLabel (upward only).$cooldownNote"
            confirmButtonText = "Extend to $toLabel"
        }

        is PendingArmConfirmation.BatchHighImpact -> {
            val lines = ArrayList<String>(confirmation.highImpactItems.size)
            for (item in confirmation.highImpactItems) {
                val targetLabel = CooldownManager.formatDurationShort(item.targetDurationMs)
                if (item.isRatchetUp) {
                    val prevLabel = CooldownManager.formatDurationShort(item.previousDurationMs ?: 0L)
                    val cancelNote = if (item.cancelsCooldown) " (cancels active countdown)" else ""
                    lines.add("• Extend ${item.title}: $prevLabel -> $targetLabel$cancelNote")
                } else {
                    val extra = if (item.lockKey == CooldownManager.LOCK_KEY_DNS && !confirmation.dnsHostname.isNullOrBlank()) {
                        " (${confirmation.dnsHostname})"
                    } else {
                        ""
                    }
                    lines.add("• Arm ${item.title}$extra ($targetLabel)")
                }
            }
            val combinedWarning = if (confirmation.isAdbEffective && confirmation.isInstallEffective) {
                "\n\nCRITICAL: Both ADB Debugging and Global Installs will be locked simultaneously, blocking all APK update paths until a cooldown finishes."
            } else {
                ""
            }
            val totalOps = confirmation.selectedLockKeys.size
            titleText = when {
                confirmation.ratchetCount > 0 && confirmation.armCount > 0 ->
                    "Confirm Batch Arm (${confirmation.armCount}) & Ratchet (${confirmation.ratchetCount})?"
                confirmation.ratchetCount > 0 ->
                    "Confirm Batch Ratchet Up ($totalOps locks)?"
                else ->
                    "Confirm Batch Arm ($totalOps locks)?"
            }
            bodyText = "This batch includes high-impact protections:\n\n" +
                lines.joinToString("\n") +
                "\n\nUnlocking requires waiting out each lock's full snapshotted cooldown.$combinedWarning"
            confirmButtonText = when {
                confirmation.ratchetCount > 0 && confirmation.armCount > 0 ->
                    "Arm & Extend ($totalOps)"
                confirmation.ratchetCount > 0 ->
                    "Extend Selected ($totalOps)"
                else ->
                    "Arm Selected ($totalOps)"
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
    recoveryStatus: RecoveryStatus,
    bootShieldEnabled: Boolean,
    hideBootShieldExitButton: Boolean
) {
    val privateSpaceLabel = formatPrivateSpaceStatusLabel(policyStatus)
    val userControlLabel = when {
        !policyStatus.userControlSupported -> "N/A (< API 30)"
        policyStatus.isUserControlLockArmed -> "LOCKED"
        else -> "OPEN"
    }
    val unknownSourcesLabel = when {
        !policyStatus.unknownSourcesSupported -> "N/A (< API 29)"
        policyStatus.isUnknownSourcesLockArmed -> "LOCKED"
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

    val expandedState = rememberSaveable { mutableStateOf(false) }
    val armedPolicyCount = listOf(
        policyStatus.isInstallLockArmed,
        policyStatus.isUnknownSourcesLockArmed,
        policyStatus.isUninstallLockArmed,
        bootShieldEnabled,
        policyStatus.isTimeTamperLockArmed,
        policyStatus.isUserControlLockArmed,
        policyStatus.isCompanionShieldLockArmed,
        policyStatus.isWatchdogLockArmed,
        policyStatus.isOverlayGuardLockArmed,
        policyStatus.isAssistKeyguardLockArmed,
        policyStatus.isOemEscapeLockArmed,
        policyStatus.isAppsControlLockArmed,
        policyStatus.isSafeBootLockArmed,
        policyStatus.isAdbLockArmed,
        policyStatus.isLauncherLockArmed,
        policyStatus.isDefaultAppsLockArmed,
        policyStatus.isRecentsLockArmed,
        policyStatus.isBrowserLockArmed,
        policyStatus.isChromePolicyLockArmed,
        policyStatus.isWebViewShieldLockArmed,
        policyStatus.isDnsLockArmed
    ).count { it }
    val anyPolicyArmed = armedPolicyCount > 0
    val overviewMood = if (anyPolicyArmed) HudMood.LOCKED else HudMood.FOCUS

    TacticalCard(
        mood = overviewMood,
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
            if (anyPolicyArmed) {
                PixelLockSprite(
                    tint = TacticalTokens.AccentLocked,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                PixelShieldSprite(
                    tint = TacticalTokens.AccentShield,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "VERIFIED POLICY STATUS",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = TacticalTokens.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                LockSmallTag(
                    text = "$armedPolicyCount ACTIVE",
                    textColor = if (anyPolicyArmed) TacticalTokens.AccentLocked else TacticalTokens.TextSecondary,
                    bgColor = if (anyPolicyArmed) TacticalTokens.AccentLocked.copy(alpha = 0.14f) else TacticalTokens.BgElevated
                )
            }
            Text(
                text = if (expandedState.value) "[HIDE]" else "[EXPAND]",
                color = if (anyPolicyArmed) TacticalTokens.AccentLocked else TacticalTokens.AccentShield,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
        }

        if (expandedState.value) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = TacticalTokens.CardPadding,
                        end = TacticalTokens.CardPadding,
                        bottom = TacticalTokens.CardPadding
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
        OverviewStatusLine(
            label = "Global Install Lock",
            value = if (policyStatus.isInstallLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isInstallLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Block APK Sideloading",
            value = unknownSourcesLabel,
            valueColor = if (policyStatus.isUnknownSourcesLockArmed) AccentRed else TextMuted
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
            label = "Companion Bundle Shield",
            value = if (policyStatus.isCompanionShieldLockArmed) {
                "LOCKED (${policyStatus.activeShieldedCompanionPackages.size})"
            } else {
                "OPEN"
            },
            valueColor = if (policyStatus.isCompanionShieldLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "FocusLock Guard (Accessibility)",
            value = if (policyStatus.settingsGuardAccessibilityEnabled) "ENABLED" else "OFF",
            valueColor = if (policyStatus.settingsGuardAccessibilityEnabled) AccentGreen else TextMuted
        )
        OverviewStatusLine(
            label = "Watchdog Time Lock",
            value = if (policyStatus.isWatchdogLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isWatchdogLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Appear-on-Top Guard",
            value = if (policyStatus.isOverlayGuardLockArmed) {
                if (policyStatus.overlayGuardBlockEntireScreen) "LOCKED (FULL)" else "LOCKED (APPS)"
            } else {
                "OPEN"
            },
            valueColor = if (policyStatus.isOverlayGuardLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Android 15 Assist & Shortcuts",
            value = if (policyStatus.isAssistKeyguardLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isAssistKeyguardLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "One UI 7 Escape-Hatch Shield",
            value = if (policyStatus.isOemEscapeLockArmed) {
                "LOCKED (${policyStatus.oemEscapeCandidates.count { it.isSelected && it.isActivelyHidden }})"
            } else {
                "OPEN"
            },
            valueColor = if (policyStatus.isOemEscapeLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Global App Control Lock",
            value = if (policyStatus.isAppsControlLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isAppsControlLockArmed) AccentRed else TextMuted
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
            label = "Chrome Managed Policy v2",
            value = if (policyStatus.isChromePolicyLockArmed) "LOCKED" else "OPEN",
            valueColor = if (policyStatus.isChromePolicyLockArmed) AccentRed else TextMuted
        )
        OverviewStatusLine(
            label = "Per-App WebView Shield",
            value = if (policyStatus.isWebViewShieldLockArmed) {
                "LOCKED (${policyStatus.webViewShield.syncedPackageCount} apps)"
            } else {
                "OPEN"
            },
            valueColor = if (policyStatus.isWebViewShieldLockArmed) AccentRed else TextMuted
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
            OverviewStatusLine(
                label = "Offline Emergency Recovery",
                value = if (recoveryStatus.isEnabled) "CONFIGURED" else "NOT SET",
                valueColor = if (recoveryStatus.isEnabled) TacticalTokens.AccentReady else TacticalTokens.TextMuted
            )
            Spacer(modifier = Modifier.height(2.dp))
            AnthemInlayStrip(mood = HudMood.LOCKED)
            }
        }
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
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TacticalTokens.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun EmergencyRecoveryVaultCard(
    recoveryStatus: RecoveryStatus,
    preferredGuardMs: Long,
    armedGuardMs: Long?,
    guardPendingCooldown: PendingCooldown?,
    guardCooldownRemainingMs: Long,
    isBusy: Boolean,
    onSelectGuardDuration: (Long) -> Unit,
    onOpenGenerateSetup: () -> Unit,
    onOpenEmergencyUnlock: () -> Unit,
    onOpenVerifyCurrentForDisable: () -> Unit,
    onOpenVerifyCurrentForRotate: () -> Unit,
    onStartGuardCooldown: () -> Unit,
    onCancelGuardCooldown: () -> Unit,
    onConfirmCooldownDisable: () -> Unit,
    onConfirmCooldownRotate: () -> Unit
) {
    val presets = remember { CooldownManager.presetsForLockKey(CooldownManager.LOCK_KEY_RECOVERY_KEY) }
    val resolvedPreferred = CooldownManager.resolveLockDurationMs(
        CooldownManager.LOCK_KEY_RECOVERY_KEY,
        preferredGuardMs
    )
    val effectiveGuardMs = CooldownManager.resolveLockDurationMs(
        CooldownManager.LOCK_KEY_RECOVERY_KEY,
        guardPendingCooldown?.durationMs ?: armedGuardMs ?: resolvedPreferred
    )
    val isGuardLocked = recoveryStatus.isEnabled || guardPendingCooldown != null
    val hasLongerSlot = presets.any { it.durationMs > effectiveGuardMs }

    val recoveryMood = if (recoveryStatus.isEnabled) HudMood.LOCKED else HudMood.READY

    TacticalCard(
        mood = recoveryMood,
        containerColor = TacticalTokens.BgSurface,
        borderColor = TacticalTokens.BorderHairline,
        contentPadding = PaddingValues(TacticalTokens.CardPadding)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (recoveryStatus.isEnabled) {
                            PixelLockSprite(
                                tint = TacticalTokens.AccentLocked,
                                modifier = Modifier.size(16.dp)
                            )
                        } else {
                            PixelShieldSprite(
                                tint = TacticalTokens.AccentReady,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = "Offline Emergency Recovery Vault",
                            color = if (recoveryStatus.isEnabled) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        LockSmallTag(
                            text = if (recoveryStatus.isEnabled) "ARMED" else "OPT-IN",
                            textColor = if (recoveryStatus.isEnabled) TacticalTokens.AccentLocked else TacticalTokens.AccentReady,
                            bgColor = if (recoveryStatus.isEnabled) {
                                TacticalTokens.AccentLocked.copy(alpha = 0.14f)
                            } else {
                                TacticalTokens.AccentReady.copy(alpha = 0.14f)
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "100% offline salted PBKDF2-HMAC-SHA256 recovery key stored without saving the code. Allows trusted emergency release of locks.",
                        color = TacticalTokens.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            if (recoveryStatus.isLockedOut) {
                BatchNoticeBox(
                    text = "BRUTE-FORCE LOCKOUT ACTIVE: ${CooldownManager.formatRemainingTime(recoveryStatus.lockoutRemainingMs)} remaining before next recovery attempt.",
                    accentColor = TacticalTokens.AccentLocked,
                    bgColor = TacticalTokens.AccentLocked.copy(alpha = 0.14f)
                )
            } else if (recoveryStatus.isEnabled && recoveryStatus.failedAttempts > 0) {
                Text(
                    text = "${recoveryStatus.attemptsRemainingBeforeLockout} failed attempt(s) remaining before 15m lockout.",
                    color = TacticalTokens.AccentReset,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LockControlShape)
                    .background(TacticalTokens.BgElevated)
                    .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, LockControlShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isGuardLocked) {
                            "Key Guard Locked (${CooldownManager.formatDurationShort(effectiveGuardMs)})"
                        } else {
                            "Key Removal / Rotation Guard"
                        },
                        color = if (isGuardLocked) TacticalTokens.AccentReset else TacticalTokens.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "MIN 12H",
                        color = TacticalTokens.AccentReset,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                CooldownPresetGrid(
                    presets = presets,
                    selectedDurationMs = if (isGuardLocked) effectiveGuardMs else resolvedPreferred,
                    enabled = !isBusy,
                    lockedFloorDurationMs = if (isGuardLocked) effectiveGuardMs else null,
                    onSelectDuration = onSelectGuardDuration
                )
                if (isGuardLocked && hasLongerSlot) {
                    Text(
                        text = "Tap a longer slot to extend recovery-key guard immediately (upward only).",
                        color = TacticalTokens.AccentReady,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            if (!recoveryStatus.isEnabled) {
                Button(
                    onClick = onOpenGenerateSetup,
                    enabled = !isBusy,
                    shape = LockControlShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("Generate Emergency Recovery Key")
                }
            } else {
                Button(
                    onClick = onOpenEmergencyUnlock,
                    enabled = !isBusy && !recoveryStatus.isLockedOut,
                    shape = LockControlShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget),
                    colors = ButtonDefaults.buttonColors(containerColor = TacticalTokens.AccentLocked)
                ) {
                    Text(
                        if (recoveryStatus.isLockedOut) {
                            "Emergency Unlock Locked (${CooldownManager.formatRemainingTime(recoveryStatus.lockoutRemainingMs)})"
                        } else {
                            "Use Emergency Recovery Code"
                        }
                    )
                }

                Text(
                    text = "ANTI-TAMPER KEY MANAGEMENT",
                    color = TacticalTokens.TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenVerifyCurrentForRotate,
                        enabled = !isBusy && !recoveryStatus.isLockedOut,
                        shape = LockControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TacticalTokens.MinTouchTarget)
                    ) {
                        Text("Rotate (With Key)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenVerifyCurrentForDisable,
                        enabled = !isBusy && !recoveryStatus.isLockedOut,
                        shape = LockControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TacticalTokens.MinTouchTarget)
                    ) {
                        Text("Disable (With Key)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (guardPendingCooldown == null) {
                    OutlinedButton(
                        onClick = onStartGuardCooldown,
                        enabled = !isBusy,
                        shape = LockControlShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = TacticalTokens.MinTouchTarget)
                    ) {
                        Text(
                            text = "Lost Key? Start ${CooldownManager.formatDurationShort(effectiveGuardMs)} Disable/Rotate Cooldown",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    val isReady = guardCooldownRemainingMs <= 0L
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(LockControlShape)
                            .background(TacticalTokens.BgElevated)
                            .border(
                                width = TacticalTokens.BorderWidth,
                                color = if (isReady) TacticalTokens.AccentReady.copy(alpha = 0.45f) else TacticalTokens.AccentLocked.copy(alpha = 0.45f),
                                shape = LockControlShape
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (isReady) {
                                "RECOVERY KEY COOLDOWN READY (00:00)"
                            } else {
                                "RECOVERY KEY COOLDOWN: ${CooldownManager.formatRemainingTime(guardCooldownRemainingMs)}"
                            },
                            color = if (isReady) TacticalTokens.AccentReady else TacticalTokens.AccentReset,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onConfirmCooldownRotate,
                                enabled = !isBusy && isReady,
                                shape = LockControlShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = TacticalTokens.MinTouchTarget),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF283044))
                            ) {
                                Text("Rotate Key", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                onClick = onConfirmCooldownDisable,
                                enabled = !isBusy && isReady,
                                shape = LockControlShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = TacticalTokens.MinTouchTarget),
                                colors = ButtonDefaults.buttonColors(containerColor = TacticalTokens.AccentLocked)
                            ) {
                                Text("Disable Key", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(
                            onClick = onCancelGuardCooldown,
                            enabled = !isBusy,
                            shape = LockControlShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = TacticalTokens.MinTouchTarget)
                        ) {
                            Text("Cancel Cooldown (Keep Key)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RecoveryKeySetupDialog(
    formattedKey: String,
    isRotation: Boolean,
    guardDurationMs: Long,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirmActivated: () -> Unit
) {
    val context = LocalContext.current
    val copiedState = remember { mutableStateOf(false) }
    val guardLabel = CooldownManager.formatDurationShort(guardDurationMs)

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        containerColor = BgSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = if (isRotation) "Rotate Emergency Recovery Key" else "Save Your Emergency Recovery Key",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BgSurfaceAlt)
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = formattedKey,
                        color = AccentGreen,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        if (clipboard != null) {
                            val clip = ClipData.newPlainText("FocusLock Emergency Recovery Key", formattedKey)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                clip.description.extras = PersistableBundle().apply {
                                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                            clipboard.setPrimaryClip(clip)
                            copiedState.value = true
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (copiedState.value) "Copied to Clipboard" else "Copy Code")
                }

                BatchNoticeBox(
                    text = "Save this code with a trusted person or time-locked vault. FocusLock NEVER stores the plaintext code and CANNOT display it again.",
                    accentColor = AccentAmber,
                    bgColor = Color(0xFF2B2418)
                )

                Text(
                    text = "Once activated, disabling or replacing this key without the current key requires a $guardLabel cooldown.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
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
                onClick = onConfirmActivated,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text(if (isRotation) "I Saved It — Activate New Key" else "I Saved It — Activate Recovery Key")
            }
        }
    )
}

@Composable
internal fun EmergencyRecoveryUnlockDialog(
    recoveryStatus: RecoveryStatus,
    isBusy: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onSubmit: (String, EmergencyScope) -> Unit
) {
    val keyInputState = remember { mutableStateOf("") }
    val selectedScopeState = remember { mutableStateOf(EmergencyScope.HIGH_IMPACT_ONLY) }
    val normalizedCount = EmergencyRecoveryManager.normalizeCandidateLength(keyInputState.value)

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        containerColor = BgSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = "Emergency Recovery Unlock",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Select emergency unlock scope:",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selectedScopeState.value == EmergencyScope.HIGH_IMPACT_ONLY) {
                                Color(0xFF283044)
                            } else {
                                BgSurfaceAlt
                            }
                        )
                        .clickable(enabled = !isBusy) {
                            selectedScopeState.value = EmergencyScope.HIGH_IMPACT_ONLY
                        }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Release High-Impact Locks Only",
                        color = if (selectedScopeState.value == EmergencyScope.HIGH_IMPACT_ONLY) AccentAmber else TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Releases ADB, Installs, Sideloading, Private DNS/VPN, WebView Shield, Recents, Default Apps, One UI Escape Shield, Appear-on-Top Guard & App Control Lock.",
                        color = TextSecondary,
                        fontSize = 10.sp
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selectedScopeState.value == EmergencyScope.ALL_SYSTEM_LOCKS) {
                                Color(0xFF3A1A20)
                            } else {
                                BgSurfaceAlt
                            }
                        )
                        .clickable(enabled = !isBusy) {
                            selectedScopeState.value = EmergencyScope.ALL_SYSTEM_LOCKS
                        }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Release All System Locks",
                        color = if (selectedScopeState.value == EmergencyScope.ALL_SYSTEM_LOCKS) AccentRed else TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Releases all 23 system, watchdog, overlay, assist/shortcuts, One UI escape, launcher, browser, WebView & DNS locks in dependency-safe order (never removes Device Owner or user data).",
                        color = TextSecondary,
                        fontSize = 10.sp
                    )
                }

                OutlinedTextField(
                    value = keyInputState.value,
                    onValueChange = { keyInputState.value = it },
                    label = { Text("16-char Recovery Code (XXXX-XXXX-XXXX-XXXX)", fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !isBusy && !recoveryStatus.isLockedOut,
                    modifier = Modifier.fillMaxWidth()
                )

                if (recoveryStatus.isLockedOut) {
                    BatchNoticeBox(
                        text = "Locked out for ${CooldownManager.formatRemainingTime(recoveryStatus.lockoutRemainingMs)}.",
                        accentColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                } else if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        color = AccentRed,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                } else {
                    Text(
                        text = "${recoveryStatus.attemptsRemainingBeforeLockout} attempt(s) before 15m lockout.",
                        color = TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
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
                onClick = { onSubmit(keyInputState.value, selectedScopeState.value) },
                enabled = !isBusy && !recoveryStatus.isLockedOut && normalizedCount >= 16,
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
            ) {
                Text(if (isBusy) "Verifying..." else "Execute Emergency Unlock")
            }
        }
    )
}

@Composable
internal fun RecoveryVerifyCurrentKeyDialog(
    isRotateAction: Boolean,
    recoveryStatus: RecoveryStatus,
    isBusy: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit
) {
    val currentInputState = remember { mutableStateOf("") }
    val normalizedCount = EmergencyRecoveryManager.normalizeCandidateLength(currentInputState.value)

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        containerColor = BgSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = if (isRotateAction) "Verify Current Key to Rotate" else "Verify Current Key to Disable",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isRotateAction) {
                        "Enter your current recovery key to generate a replacement key."
                    } else {
                        "Enter your current recovery key to disable Emergency Recovery immediately."
                    },
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = currentInputState.value,
                    onValueChange = { currentInputState.value = it },
                    label = { Text("Current Recovery Code", fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !isBusy && !recoveryStatus.isLockedOut,
                    modifier = Modifier.fillMaxWidth()
                )
                if (recoveryStatus.isLockedOut) {
                    BatchNoticeBox(
                        text = "Locked out for ${CooldownManager.formatRemainingTime(recoveryStatus.lockoutRemainingMs)}.",
                        accentColor = AccentRed,
                        bgColor = Color(0xFF3A1A20)
                    )
                } else if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        color = AccentRed,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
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
                onClick = { onSubmit(currentInputState.value) },
                enabled = !isBusy && !recoveryStatus.isLockedOut && normalizedCount >= 16,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRotateAction) Color(0xFF283044) else AccentRed
                )
            ) {
                Text(if (isBusy) "Verifying..." else if (isRotateAction) "Verify & Generate New" else "Verify & Disable")
            }
        }
    )
}
