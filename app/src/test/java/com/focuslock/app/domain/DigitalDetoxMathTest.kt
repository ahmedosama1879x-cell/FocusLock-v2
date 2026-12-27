package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DigitalDetoxMathTest {

    private val minMs = 60L * 1_000L
    private val hourMs = 60L * minMs

    @Test
    fun strictUnionOfLocks_excludesHigherLockedAppsFromDockPickerAndAutoUnblock() {
        val whitelist = setOf("com.whatsapp", "com.instagram.android", "com.reddit.frontpage", "com.spotify.music")
        val manualShields = setOf("com.instagram.android")
        val quickBlock = setOf("com.reddit.frontpage")
        val schedule = setOf("com.spotify.music")

        val effectiveDock = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelistPackages = whitelist,
            manualSuspendedPackages = manualShields,
            quickBlockActivePackages = quickBlock,
            scheduleActivePackages = schedule
        )
        assertEquals(setOf("com.whatsapp"), effectiveDock)

        assertEquals(
            WhitelistPickerStatus.AVAILABLE,
            DigitalDetoxMath.computeWhitelistPickerStatus("com.whatsapp", manualShields, quickBlock, schedule)
        )
        assertEquals(
            WhitelistPickerStatus.LOCKED_BY_SHIELDS,
            DigitalDetoxMath.computeWhitelistPickerStatus("com.instagram.android", manualShields, quickBlock, schedule)
        )
        assertEquals(
            WhitelistPickerStatus.LOCKED_BY_QUICKBLOCK,
            DigitalDetoxMath.computeWhitelistPickerStatus("com.reddit.frontpage", manualShields, quickBlock, schedule)
        )
        assertEquals(
            WhitelistPickerStatus.LOCKED_BY_SCHEDULE,
            DigitalDetoxMath.computeWhitelistPickerStatus("com.spotify.music", manualShields, quickBlock, schedule)
        )

        val appliedDetox = setOf("com.instagram.android", "com.reddit.frontpage", "com.spotify.music", "com.tiktok.app")
        val autoUnblock = DigitalDetoxMath.computeDetoxAutoUnblockTargets(
            appliedDetoxPackages = appliedDetox,
            manualSuspendedPackages = manualShields,
            quickBlockActivePackages = quickBlock,
            scheduleActivePackages = schedule
        )
        assertEquals(setOf("com.tiktok.app"), autoUnblock)
    }

    @Test
    fun darkRoomGuardDuringDetox_removesWhitelistedDistractionAppAndRestoresOnQuickBlockExpiry() {
        val whitelist = setOf("com.whatsapp", "com.google.android.youtube")
        val noManual = emptySet<String>()
        val noSchedule = emptySet<String>()

        // 1. Before Dark-Room triggers: YouTube is whitelisted and launchable on the Detox Dock
        val dockBefore = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelistPackages = whitelist,
            manualSuspendedPackages = noManual,
            quickBlockActivePackages = emptySet(),
            scheduleActivePackages = noSchedule
        )
        assertEquals(setOf("com.whatsapp", "com.google.android.youtube"), dockBefore)

        // 2. Dark-Room triggers 15m QuickBlock on YouTube -> immediately stripped from launchable dock
        val quickBlockFromDarkRoom = setOf("com.google.android.youtube")
        val dockDuringDarkRoomBlock = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelistPackages = whitelist,
            manualSuspendedPackages = noManual,
            quickBlockActivePackages = quickBlockFromDarkRoom,
            scheduleActivePackages = noSchedule
        )
        assertEquals(setOf("com.whatsapp"), dockDuringDarkRoomBlock)
        assertEquals(
            WhitelistPickerStatus.LOCKED_BY_QUICKBLOCK,
            DigitalDetoxMath.computeWhitelistPickerStatus(
                "com.google.android.youtube", noManual, quickBlockFromDarkRoom, noSchedule
            )
        )

        // 3. 15m QuickBlock expires while Detox is still active -> YouTube automatically returns to Detox Dock
        val dockAfterQuickBlockExpiry = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
            whitelistPackages = whitelist,
            manualSuspendedPackages = noManual,
            quickBlockActivePackages = emptySet(),
            scheduleActivePackages = noSchedule
        )
        assertEquals(setOf("com.whatsapp", "com.google.android.youtube"), dockAfterQuickBlockExpiry)
    }

    @Test
    fun zeroTapExpiry_unsuspendsOnlyExclusivelyDetoxOwnedPackages() {
        val appliedByDetox = setOf(
            "com.twitter.android",
            "com.zhiliaoapp.musically",
            "com.instagram.android",
            "com.reddit.frontpage",
            "com.android.chrome"
        )
        val autoUnblock = DigitalDetoxMath.computeDetoxAutoUnblockTargets(
            appliedDetoxPackages = appliedByDetox,
            manualSuspendedPackages = setOf("com.instagram.android"),
            quickBlockActivePackages = setOf("com.reddit.frontpage"),
            scheduleActivePackages = emptySet(),
            extraExternalLockedPackages = setOf("com.android.chrome")
        )
        assertEquals(setOf("com.twitter.android", "com.zhiliaoapp.musically"), autoUnblock)
    }

    @Test
    fun computeDetoxTargetsToSuspend_neverSuspendsProtectedSystemOrWhitelistedApps() {
        val installed = setOf(
            "com.focuslock.app",
            "com.sec.android.app.launcher",
            "com.sec.android.app.clockpackage",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.android.settings",
            "com.android.systemui",
            "com.google.android.gms",
            "com.google.android.googlequicksearchbox",
            "com.android.vending",
            "com.whatsapp",
            "com.instagram.android",
            "com.twitter.android"
        )
        val targets = DigitalDetoxMath.computeDetoxTargetsToSuspend(
            installedUserPackages = installed,
            protectedPackages = setOf("com.custom.ime"),
            whitelistPackages = setOf("com.whatsapp")
        )
        assertEquals(setOf("com.instagram.android", "com.twitter.android"), targets)
    }

    @Test
    fun extendDetoxEndMs_isTrulyAdditiveAndClampedAt24Hours() {
        val t0 = 1_700_000_000_000L
        val oneHourEnd = t0 + hourMs

        // 1h + 30m = 1h30m
        val extended = DigitalDetoxMath.extendDetoxEndMs(oneHourEnd, t0, 30L * minMs)
        assertEquals(t0 + 90L * minMs, extended)

        // Mid-session extend at t0 + 10m (50m left): 50m + 30m = 80m left (end = t0 + 90m)
        val midExtended = DigitalDetoxMath.extendDetoxEndMs(oneHourEnd, t0 + 10L * minMs, 30L * minMs)
        assertEquals(t0 + 90L * minMs, midExtended)

        // Clamped at nowMs + 24h (zero FOREVER)
        val capped = DigitalDetoxMath.extendDetoxEndMs(oneHourEnd, t0, 30L * hourMs)
        assertEquals(t0 + 24L * hourMs, capped)
    }

    @Test
    fun midSessionWhitelistEdit_isStrictlyTighteningOnlyWhileActive() {
        val initial = setOf("com.whatsapp", "com.spotify.music", "com.notion.id")

        // Active: removing Spotify is allowed, adding Instagram is ignored
        val activeEdit = DigitalDetoxMath.applyMidSessionWhitelistEdit(
            currentWhitelist = initial,
            proposedWhitelist = setOf("com.whatsapp", "com.notion.id", "com.instagram.android"),
            isSessionActive = true
        )
        assertEquals(setOf("com.whatsapp", "com.notion.id"), activeEdit)

        // Idle: full additions and removals are allowed
        val idleEdit = DigitalDetoxMath.applyMidSessionWhitelistEdit(
            currentWhitelist = initial,
            proposedWhitelist = setOf("com.whatsapp", "com.instagram.android"),
            isSessionActive = false
        )
        assertEquals(setOf("com.whatsapp", "com.instagram.android"), idleEdit)
    }

    @Test
    fun customNotificationMute_exemptsCallsAlarmsFocusLockAndCustomAllowedAndStopsOnExpiry() {
        val allowedNotifs = setOf("com.whatsapp", "org.telegram.messenger")

        // Always exempt while active
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.focuslock.app",
                allowedNotificationPackages = allowedNotifs
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.samsung.android.incallui",
                allowedNotificationPackages = allowedNotifs
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.sec.android.app.clockpackage",
                allowedNotificationPackages = allowedNotifs
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.whatsapp",
                allowedNotificationPackages = allowedNotifs
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.random.app",
                allowedNotificationPackages = allowedNotifs, isCriticalOngoing = true
            )
        )

        // Mutes non-allowed app while active and enabled
        assertTrue(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = true, pkg = "com.instagram.android",
                allowedNotificationPackages = allowedNotifs
            )
        )

        // Stops muting immediately when Detox expires or mute disabled
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = false, muteEnabled = true, pkg = "com.instagram.android",
                allowedNotificationPackages = allowedNotifs
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldMuteNotification(
                detoxActive = true, muteEnabled = false, pkg = "com.instagram.android",
                allowedNotificationPackages = allowedNotifs
            )
        )
    }

    @Test
    fun foregroundRedirect_protectsCallsAlarmsDarkRoomWarningAndAllowedWhitelistApps() {
        val effectiveWhitelist = setOf("com.whatsapp")
        val launchers = DigitalDetoxMath.DEFAULT_HOME_LAUNCHER_PACKAGES
        val applied = setOf("com.instagram.android")

        // Home launcher and non-whitelisted apps redirect to Detox overlay
        assertTrue(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.sec.android.app.launcher",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = false, isKeyguardLocked = false, isUserApp = false
            )
        )
        assertTrue(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.instagram.android",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = false, isKeyguardLocked = false, isUserApp = true
            )
        )

        // Never interrupts allowed whitelist app, FocusLock, incoming call, alarm, or Dark-Room warning
        assertFalse(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.whatsapp",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = false, isKeyguardLocked = false, isUserApp = true
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.samsung.android.incallui",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = false, isKeyguardLocked = false, isUserApp = false
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.sec.android.app.clockpackage",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = false, isKeyguardLocked = false, isUserApp = false
            )
        )
        assertFalse(
            DigitalDetoxMath.shouldRedirectForegroundToDetoxOverlay(
                detoxActive = true, foregroundPackage = "com.sec.android.app.launcher",
                effectiveWhitelistPackages = effectiveWhitelist, homeLauncherPackages = launchers,
                exemptPackages = emptySet(), appliedDetoxPackages = applied,
                isDarkRoomWarningActive = true, isKeyguardLocked = false, isUserApp = false
            )
        )
    }

    @Test
    fun codecRoundTrip_survivesRebootAndHandlesCorruptInput() {
        val original = DigitalDetoxSessionState(
            active = true,
            startTimeMs = 1_700_000_000_000L,
            endTimeMs = 1_700_007_200_000L,
            whitelistPackages = setOf("com.whatsapp", "com.spotify.music"),
            allowedNotificationPackages = setOf("com.whatsapp", "org.telegram.messenger"),
            muteNotificationsEnabled = true,
            mutedNotificationCount = 17
        )
        val encoded = DigitalDetoxMath.encodeSessionState(original)
        val decoded = DigitalDetoxMath.decodeSessionState(encoded)
        assertEquals(original, decoded)
        assertTrue(DigitalDetoxMath.isActiveAt(decoded, 1_700_003_600_000L))
        assertFalse(DigitalDetoxMath.isActiveAt(decoded, 1_700_007_200_000L))
        assertEquals("01:00:00", DigitalDetoxMath.formatHhMmSs(3_600_000L))

        val corrupt = DigitalDetoxMath.decodeSessionState("bad|payload")
        assertFalse(corrupt.active)
        assertEquals(0, corrupt.mutedNotificationCount)
    }
}
