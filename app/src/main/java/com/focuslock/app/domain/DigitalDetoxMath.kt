package com.focuslock.app.domain

import java.util.Locale

/**
 * Availability status of a package in the Digital Detox Whitelist picker,
 * enforcing the strict Union-of-Locks invariant (`ManualShield || QuickBlock || Schedule || Detox`).
 */
enum class WhitelistPickerStatus {
    AVAILABLE,
    LOCKED_BY_SHIELDS,
    LOCKED_BY_QUICKBLOCK,
    LOCKED_BY_SCHEDULE
}

/**
 * Persistent state of a Digital Detox session (Direct-Boot reboot-recoverable via wall-clock millis).
 */
data class DigitalDetoxSessionState(
    val active: Boolean = false,
    val startTimeMs: Long = 0L,
    val endTimeMs: Long = 0L,
    val whitelistPackages: Set<String> = emptySet(),
    val allowedNotificationPackages: Set<String> = emptySet(),
    val muteNotificationsEnabled: Boolean = true,
    val mutedNotificationCount: Int = 0
)

/**
 * Pure-JVM Digital Detox Mode domain math (zero `android.*` dependencies).
 *
 * - Strict Union-of-Locks: `suspended = ManualShield || QuickBlock || Schedule || DetoxNonWhitelisted`.
 * - Zero-Brick Safety: never suspends FocusLock, Dialer, Telecom, Emergency, Clock/Alarm,
 *   Launcher, SystemUI, Settings, Play Services, `com.sec.android.*`, or [QuickBlockReconcileMath.HARD_DENYLIST].
 * - Zero-Mercy & Bounded: no on-device early cancel; additive extend capped at 24h (zero FOREVER);
 *   mid-session whitelist edits are strictly tightening-only (remove-only).
 */
object DigitalDetoxMath {

    const val FOCUSLOCK_PACKAGE = "com.focuslock.app"
    const val MIN_DURATION_MS = 15L * 60L * 1_000L
    const val MAX_DURATION_MS = 24L * 60L * 60L * 1_000L
    const val DEFAULT_DURATION_MS = 60L * 60L * 1_000L

    private const val CODEC_VERSION = "dd1"
    private const val FIELD_SEP = "|"
    private const val LIST_SEP = ","

    val CALL_AND_EMERGENCY_PACKAGES: Set<String> = setOf(
        "com.android.phone", "com.android.server.telecom", "com.android.dialer",
        "com.google.android.dialer", "com.samsung.android.dialer", "com.samsung.android.incallui",
        "com.android.incallui", "com.android.emergency", "com.samsung.android.emergency",
        "com.android.providers.telephony"
    )

    val CLOCK_AND_ALARM_PACKAGES: Set<String> = setOf(
        "com.sec.android.app.clockpackage", "com.samsung.android.app.clockpackage",
        "com.google.android.deskclock", "com.android.deskclock"
    )

    val DEFAULT_HOME_LAUNCHER_PACKAGES: Set<String> = setOf(
        "com.sec.android.app.launcher", "com.focus.launcher",
        "com.google.android.apps.nexuslauncher", "com.android.launcher3"
    )

    val STATIC_PROTECTED_PACKAGES: Set<String> =
        QuickBlockReconcileMath.HARD_DENYLIST + CALL_AND_EMERGENCY_PACKAGES +
            CLOCK_AND_ALARM_PACKAGES + setOf(FOCUSLOCK_PACKAGE)

    val ALWAYS_EXEMPT_NOTIFICATION_PACKAGES: Set<String> =
        setOf(FOCUSLOCK_PACKAGE, "android", "com.android.systemui") +
            CALL_AND_EMERGENCY_PACKAGES + CLOCK_AND_ALARM_PACKAGES

    val ALWAYS_EXEMPT_FOREGROUND_PACKAGES: Set<String> = setOf(
        FOCUSLOCK_PACKAGE, "android", "com.android.systemui", "com.android.settings",
        "com.android.settings.intelligence", "com.samsung.android.settings.intelligence",
        "com.samsung.accessibility", "com.sec.android.emergencylauncher",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller", "com.samsung.android.honeyboard"
    ) + CALL_AND_EMERGENCY_PACKAGES + CLOCK_AND_ALARM_PACKAGES

    /**
     * Explicit allow-to-suspend carve-out of user-facing Samsung media/browser apps that share
     * the `com.sec.android.*` prefix (plus Samsung Video). Core `com.sec.android.*` system
     * packages (One UI Home, Clock, Camera, Emergency Launcher, daemons) stay strictly protected.
     */
    val SUSPENDABLE_SAMSUNG_MEDIA_BROWSER_PACKAGES: Set<String> = setOf(
        "com.sec.android.gallery3d",
        "com.sec.android.app.music",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.videoplayer",
        "com.samsung.android.video",
        "com.sec.android.app.myfiles",
        "com.sec.android.app.samsungapps"
    )

    fun isSuspendableSamsungMediaOrBrowser(pkg: String): Boolean =
        SUSPENDABLE_SAMSUNG_MEDIA_BROWSER_PACKAGES.contains(pkg.trim())

    fun isProtectedPackage(pkg: String, extraProtectedPackages: Set<String> = emptySet()): Boolean {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith("com.sec.android.") && !isSuspendableSamsungMediaOrBrowser(trimmed)) return true
        if (STATIC_PROTECTED_PACKAGES.contains(trimmed)) return true
        return extraProtectedPackages.any { it.trim() == trimmed }
    }

    fun isActiveAt(state: DigitalDetoxSessionState, nowMs: Long): Boolean =
        state.active && state.endTimeMs > nowMs

    fun remainingMs(state: DigitalDetoxSessionState, nowMs: Long): Long {
        if (!state.active || state.endTimeMs <= nowMs) return 0L
        val effectiveNow = if (state.startTimeMs > 0L && nowMs < state.startTimeMs) state.startTimeMs else nowMs
        return (state.endTimeMs - effectiveNow).coerceIn(0L, MAX_DURATION_MS)
    }

    fun clampInitialDurationMs(durationMs: Long): Long =
        durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)

    /** Returns all non-protected user packages NOT in [whitelistPackages] that Detox should suspend. */
    fun computeDetoxTargetsToSuspend(
        installedUserPackages: Set<String>,
        protectedPackages: Set<String>,
        whitelistPackages: Set<String>
    ): Set<String> {
        val normalizedProtected = normalizeSet(protectedPackages)
        val normalizedWhitelist = normalizeSet(whitelistPackages)
        val targets = LinkedHashSet<String>()
        for (raw in installedUserPackages) {
            val pkg = raw.trim()
            if (pkg.isEmpty() || isProtectedPackage(pkg, normalizedProtected) || pkg in normalizedWhitelist) continue
            targets.add(pkg)
        }
        return targets
    }

    /** Strips any package currently locked by Manual Shields, QuickBlock, or Schedules from the Detox Dock. */
    fun computeEffectiveWhitelistDockPackages(
        whitelistPackages: Set<String>,
        manualSuspendedPackages: Set<String>,
        quickBlockActivePackages: Set<String>,
        scheduleActivePackages: Set<String>
    ): Set<String> {
        val blockedByHigherLocks = normalizeSet(manualSuspendedPackages) +
            normalizeSet(quickBlockActivePackages) + normalizeSet(scheduleActivePackages)
        val dock = LinkedHashSet<String>()
        for (raw in whitelistPackages) {
            val pkg = raw.trim()
            if (pkg.isNotEmpty() && pkg !in blockedByHigherLocks) dock.add(pkg)
        }
        return dock
    }

    /** Returns picker availability status for [pkg] so locked apps are clearly badged and disabled. */
    fun computeWhitelistPickerStatus(
        pkg: String,
        manualSuspendedPackages: Set<String>,
        quickBlockActivePackages: Set<String>,
        scheduleActivePackages: Set<String>
    ): WhitelistPickerStatus {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return WhitelistPickerStatus.AVAILABLE
        return when {
            containsNormalized(manualSuspendedPackages, trimmed) -> WhitelistPickerStatus.LOCKED_BY_SHIELDS
            containsNormalized(quickBlockActivePackages, trimmed) -> WhitelistPickerStatus.LOCKED_BY_QUICKBLOCK
            containsNormalized(scheduleActivePackages, trimmed) -> WhitelistPickerStatus.LOCKED_BY_SCHEDULE
            else -> WhitelistPickerStatus.AVAILABLE
        }
    }

    /** On Detox expiry (`endTimeMs <= nowMs`), returns ONLY packages not owned by any other active lock. */
    fun computeDetoxAutoUnblockTargets(
        appliedDetoxPackages: Set<String>,
        manualSuspendedPackages: Set<String>,
        quickBlockActivePackages: Set<String>,
        scheduleActivePackages: Set<String>,
        extraExternalLockedPackages: Set<String> = emptySet(),
        protectedPackages: Set<String> = emptySet()
    ): Set<String> {
        val heldExternally = normalizeSet(manualSuspendedPackages) +
            normalizeSet(quickBlockActivePackages) +
            normalizeSet(scheduleActivePackages) +
            normalizeSet(extraExternalLockedPackages)
        val normalizedProtected = normalizeSet(protectedPackages)
        val targets = LinkedHashSet<String>()
        for (raw in appliedDetoxPackages) {
            val pkg = raw.trim()
            if (pkg.isEmpty() || pkg in heldExternally || isProtectedPackage(pkg, normalizedProtected)) continue
            targets.add(pkg)
        }
        return targets
    }

    /** Upward-only, truly additive deadline extend: `min(max(currentEndMs, nowMs) + max(deltaMs, 0), nowMs + 24h)`. */
    fun extendDetoxEndMs(currentEndMs: Long, nowMs: Long, deltaMs: Long): Long {
        val safeNow = nowMs.coerceAtLeast(0L)
        val cap = safeAdd(safeNow, MAX_DURATION_MS)
        val base = maxOf(currentEndMs, safeNow)
        val candidate = safeAdd(base, deltaMs.coerceAtLeast(0L))
        return candidate.coerceAtMost(cap).coerceAtLeast(base.coerceAtMost(cap))
    }

    /** Tightening-only mid-session whitelist edit: remove allowed while active; new additions ignored. */
    fun applyMidSessionWhitelistEdit(
        currentWhitelist: Set<String>,
        proposedWhitelist: Set<String>,
        isSessionActive: Boolean
    ): Set<String> {
        val normalizedProposed = normalizeSet(proposedWhitelist)
        if (!isSessionActive) return normalizedProposed
        return normalizeSet(currentWhitelist).filterTo(LinkedHashSet()) { it in normalizedProposed }
    }

    /** Evaluates whether a notification posted by [pkg] should be muted right now. */
    fun shouldMuteNotification(
        detoxActive: Boolean,
        muteEnabled: Boolean,
        pkg: String,
        allowedNotificationPackages: Set<String>,
        alwaysExemptPackages: Set<String> = ALWAYS_EXEMPT_NOTIFICATION_PACKAGES,
        isCriticalOngoing: Boolean = false
    ): Boolean {
        if (!detoxActive || !muteEnabled || isCriticalOngoing) return false
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return false
        if (containsNormalized(alwaysExemptPackages, trimmed)) return false
        if (containsNormalized(allowedNotificationPackages, trimmed)) return false
        return true
    }

    /** Decides whether AccessibilityService should bring `DigitalDetoxOverlayActivity` to front. */
    fun shouldRedirectForegroundToDetoxOverlay(
        detoxActive: Boolean,
        foregroundPackage: String,
        effectiveWhitelistPackages: Set<String>,
        homeLauncherPackages: Set<String>,
        exemptPackages: Set<String>,
        appliedDetoxPackages: Set<String>,
        isDarkRoomWarningActive: Boolean,
        isKeyguardLocked: Boolean,
        isUserApp: Boolean
    ): Boolean {
        if (!detoxActive || isDarkRoomWarningActive || isKeyguardLocked) return false
        val pkg = foregroundPackage.trim()
        if (pkg.isEmpty() || pkg == FOCUSLOCK_PACKAGE) return false
        if (containsNormalized(ALWAYS_EXEMPT_FOREGROUND_PACKAGES, pkg)) return false
        if (containsNormalized(exemptPackages, pkg)) return false
        if (containsNormalized(effectiveWhitelistPackages, pkg)) return false
        return containsNormalized(homeLauncherPackages, pkg) ||
            containsNormalized(appliedDetoxPackages, pkg) ||
            isUserApp
    }

    fun formatHhMmSs(remainingMs: Long): String {
        val totalSec = ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3_600L, (totalSec % 3_600L) / 60L, totalSec % 60L)
    }

    /** Deterministic Direct-Boot string encoder for [DigitalDetoxSessionState]. */
    fun encodeSessionState(state: DigitalDetoxSessionState): String = listOf(
        CODEC_VERSION,
        if (state.active) "1" else "0",
        state.startTimeMs.coerceAtLeast(0L).toString(),
        state.endTimeMs.coerceAtLeast(0L).toString(),
        if (state.muteNotificationsEnabled) "1" else "0",
        state.mutedNotificationCount.coerceAtLeast(0).toString(),
        encodePackageSet(state.whitelistPackages),
        encodePackageSet(state.allowedNotificationPackages)
    ).joinToString(FIELD_SEP)

    /** Deterministic Direct-Boot string decoder for [DigitalDetoxSessionState]. */
    fun decodeSessionState(raw: String?): DigitalDetoxSessionState {
        if (raw.isNullOrBlank()) return DigitalDetoxSessionState()
        val parts = raw.split(FIELD_SEP)
        if (parts.size < 8 || parts[0] != CODEC_VERSION) return DigitalDetoxSessionState()
        val endMs = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return DigitalDetoxSessionState(
            active = parts[1] == "1" && endMs > 0L,
            startTimeMs = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            endTimeMs = endMs,
            whitelistPackages = decodePackageSet(parts[6]),
            allowedNotificationPackages = decodePackageSet(parts[7]),
            muteNotificationsEnabled = parts[4] != "0",
            mutedNotificationCount = parts[5].toIntOrNull()?.coerceAtLeast(0) ?: 0
        )
    }

    private fun encodePackageSet(packages: Set<String>): String =
        normalizeSet(packages)
            .filter { !it.contains(FIELD_SEP) && !it.contains(LIST_SEP) && !it.contains('\n') }
            .sorted()
            .joinToString(LIST_SEP)

    private fun decodePackageSet(csv: String): Set<String> =
        if (csv.isBlank()) emptySet()
        else csv.split(LIST_SEP).mapNotNullTo(LinkedHashSet()) { it.trim().takeIf { s -> s.isNotEmpty() } }

    private fun normalizeSet(packages: Set<String>): Set<String> =
        if (packages.isEmpty()) emptySet()
        else packages.mapNotNullTo(LinkedHashSet(packages.size)) { it.trim().takeIf { s -> s.isNotEmpty() } }

    private fun containsNormalized(packages: Set<String>, target: String): Boolean =
        packages.isNotEmpty() && (packages.contains(target) || packages.any { it.trim() == target })

    private fun safeAdd(a: Long, b: Long): Long =
        if (b > 0L && a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
