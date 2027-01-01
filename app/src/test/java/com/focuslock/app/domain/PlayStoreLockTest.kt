package com.focuslock.app.domain

import com.focuslock.app.domain.PlayStoreLockMath.PlayUpdateWindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class PlayStoreLockTest {

    private val zone = ZoneId.of("Africa/Cairo")

    @Test
    fun deterministicHiddenDaySelectionIsStableAndVariesAcrossWeeksAndSeeds() {
        val seedA = 0x51A7_90F2_3344_1122L
        val seedB = 0x19C3_8811_7766_5544L

        val day1 = PlayStoreLockMath.computeHiddenDayOfWeek(seedA, 2027, 1, 0)
        val day1Repeat = PlayStoreLockMath.computeHiddenDayOfWeek(seedA, 2027, 1, 0)
        assertEquals(day1, day1Repeat)
        assertTrue(day1 in 1..7)

        val daysAcrossWeeks = (1..20).map { week ->
            val d = PlayStoreLockMath.computeHiddenDayOfWeek(seedA, 2027, week, 0)
            assertTrue("Week $week day out of range: $d", d in 1..7)
            d
        }.toSet()
        assertTrue("Expected hidden day to vary across ISO weeks", daysAcrossWeeks.size >= 3)

        val seedDiffers = (1..12).any { week ->
            PlayStoreLockMath.computeHiddenDayOfWeek(seedA, 2027, week, 0) !=
                PlayStoreLockMath.computeHiddenDayOfWeek(seedB, 2027, week, 0)
        }
        assertTrue("Different secret seeds should yield different weekly schedules", seedDiffers)
    }

    @Test
    fun offlineTriggerIncrementsRetryDoesNotMarkWeekCompleteAndRollsRemainingDay() {
        val seed = 987654321L
        val weekYear = 2027
        val week = 2
        val targetDow = PlayStoreLockMath.computeHiddenDayOfWeek(seed, weekYear, week, 0)
        val nonSundayDow = if (targetDow == 7) 3 else targetDow
        val triggerDate = PlayStoreLockMath.dateForIsoWeek(weekYear, week, nonSundayDow)
        val triggerTime = triggerDate.atTime(2, 30).atZone(zone)

        val initial = PlayUpdateWindowState(secretSeed = seed, autoUpdateWindowEnabled = true)
        val result = PlayStoreLockMath.evaluateWindow(
            state = initial,
            now = triggerTime,
            isOnline = false,
            triggeredByStartAlarm = true
        )

        assertFalse(result.windowOpenedNow)
        assertEquals("", result.updatedState.completedIsoWeekKey)
        assertEquals(1, result.updatedState.retryCount)
        assertEquals(0L, result.updatedState.windowActiveUntilEpochMs)
        assertNull(result.nextEndAlarmEpochMs)
        assertNotNull(result.nextStartAlarmEpochMs)

        val scheduledDate = Instant.ofEpochMilli(result.nextStartAlarmEpochMs!!).atZone(zone).toLocalDate()
        assertEquals(PlayStoreLockMath.isoWeekKey(triggerDate), PlayStoreLockMath.isoWeekKey(scheduledDate))
        assertTrue(scheduledDate.isAfter(triggerDate))
        assertEquals(2, Instant.ofEpochMilli(result.nextStartAlarmEpochMs!!).atZone(zone).hour)
        assertEquals(30, Instant.ofEpochMilli(result.nextStartAlarmEpochMs!!).atZone(zone).minute)
    }

    @Test
    fun sundayOfflineTriggerRollsToNextNightAt0230() {
        val seed = 112233445566L
        val sunday = PlayStoreLockMath.dateForIsoWeek(2027, 2, 7)
        val triggerTime = sunday.atTime(2, 30).atZone(zone)

        val result = PlayStoreLockMath.evaluateWindow(
            state = PlayUpdateWindowState(secretSeed = seed, autoUpdateWindowEnabled = true),
            now = triggerTime,
            isOnline = false,
            triggeredByStartAlarm = true
        )

        assertFalse(result.windowOpenedNow)
        assertEquals("", result.updatedState.completedIsoWeekKey)
        assertEquals(1, result.updatedState.retryCount)
        assertNotNull(result.nextStartAlarmEpochMs)

        val nextStart = Instant.ofEpochMilli(result.nextStartAlarmEpochMs!!).atZone(zone)
        assertEquals(sunday.plusDays(1), nextStart.toLocalDate())
        assertEquals(2, nextStart.hour)
        assertEquals(30, nextStart.minute)
    }

    @Test
    fun missedBootReconcileSelfHealsAndAdvancesRetryWithoutOpeningOutsideWindow() {
        val seed = 424242L
        val weekYear = 2027
        val week = 3
        val targetDow = PlayStoreLockMath.computeHiddenDayOfWeek(seed, weekYear, week, 0)
        val targetDate = PlayStoreLockMath.dateForIsoWeek(weekYear, week, targetDow)
        val bootedLate = targetDate.atTime(10, 0).atZone(zone)

        val result = PlayStoreLockMath.evaluateWindow(
            state = PlayUpdateWindowState(secretSeed = seed, autoUpdateWindowEnabled = true),
            now = bootedLate,
            isOnline = true,
            triggeredByStartAlarm = false
        )

        assertFalse(result.windowOpenedNow)
        assertEquals("", result.updatedState.completedIsoWeekKey)
        assertTrue(result.updatedState.retryCount >= 1)
        assertNotNull(result.nextStartAlarmEpochMs)
        assertTrue(result.nextStartAlarmEpochMs!! > bootedLate.toInstant().toEpochMilli())
    }

    @Test
    fun onlineLoosenWindowEnforcementAndFullRelockAt0430() {
        val seed = 777888999L
        val day = PlayStoreLockMath.dateForIsoWeek(2027, 4, 2)
        val at0230 = day.atTime(2, 30).atZone(zone)
        val at0430 = day.atTime(4, 30).atZone(zone)

        val opened = PlayStoreLockMath.evaluateWindow(
            state = PlayUpdateWindowState(secretSeed = seed, retryCount = 2, autoUpdateWindowEnabled = true),
            now = at0230,
            isOnline = true,
            triggeredByStartAlarm = true
        )

        assertTrue(opened.windowOpenedNow)
        assertEquals(PlayStoreLockMath.isoWeekKey(day), opened.updatedState.completedIsoWeekKey)
        assertEquals(0, opened.updatedState.retryCount)
        assertEquals(at0430.toInstant().toEpochMilli(), opened.updatedState.windowActiveUntilEpochMs)
        assertEquals(at0430.toInstant().toEpochMilli(), opened.nextEndAlarmEpochMs)

        val inWindowNow = PlayStoreLockMath.isWindowActive(
            at0230.plusMinutes(45).toInstant().toEpochMilli(),
            opened.updatedState.windowActiveUntilEpochMs
        )
        assertTrue(inWindowNow)

        val loosenPlan = PlayStoreLockMath.enforcementPlan(
            lockArmed = true,
            inAutoUpdateWindow = inWindowNow,
            globalInstallLockArmed = true
        )
        assertFalse(loosenPlan.hidePlayStore)
        assertTrue(loosenPlan.temporarilyLiftInstallApps)
        assertFalse(loosenPlan.restoreInstallApps)

        val after0430 = PlayStoreLockMath.evaluateWindow(
            state = opened.updatedState,
            now = at0430,
            isOnline = true,
            triggeredByStartAlarm = false
        )
        assertFalse(after0430.windowOpenedNow)
        assertEquals(0L, after0430.updatedState.windowActiveUntilEpochMs)
        assertNotNull(after0430.nextStartAlarmEpochMs)

        val relockedWithGlobalInstall = PlayStoreLockMath.enforcementPlan(
            lockArmed = true,
            inAutoUpdateWindow = PlayStoreLockMath.isWindowActive(
                at0430.toInstant().toEpochMilli(),
                after0430.updatedState.windowActiveUntilEpochMs
            ),
            globalInstallLockArmed = true
        )
        assertTrue(relockedWithGlobalInstall.hidePlayStore)
        assertFalse(relockedWithGlobalInstall.temporarilyLiftInstallApps)
        assertTrue(relockedWithGlobalInstall.restoreInstallApps)

        val relockedWithoutGlobalInstall = PlayStoreLockMath.enforcementPlan(
            lockArmed = true,
            inAutoUpdateWindow = false,
            globalInstallLockArmed = false
        )
        assertTrue(relockedWithoutGlobalInstall.hidePlayStore)
        assertFalse(relockedWithoutGlobalInstall.temporarilyLiftInstallApps)
        assertFalse(relockedWithoutGlobalInstall.restoreInstallApps)

        val unlockedPlan = PlayStoreLockMath.enforcementPlan(
            lockArmed = false,
            inAutoUpdateWindow = false,
            globalInstallLockArmed = true
        )
        assertFalse(unlockedPlan.hidePlayStore)
        assertFalse(unlockedPlan.temporarilyLiftInstallApps)
        assertTrue(unlockedPlan.restoreInstallApps)
    }

    @Test
    fun timerLockUpwardOnlyAdditiveExtendInvariants() {
        val now = 1_000_000L
        val oneHour = 3_600_000L
        val sevenDays = 7L * 24L * oneHour
        val extended = CooldownMath.computeAdditiveEndMs(
            existingEndMs = now + oneHour,
            nowMs = now,
            addedDurationMs = oneHour,
            maxDurationMs = sevenDays
        )
        assertEquals(now + 2 * oneHour, extended)

        val capped = CooldownMath.computeAdditiveEndMs(
            existingEndMs = now + sevenDays - 1_000L,
            nowMs = now,
            addedDurationMs = oneHour,
            maxDurationMs = sevenDays
        )
        assertEquals(now + sevenDays, capped)

        val dial = ShieldCardLockMath.resolveTimerDialSyncState(
            isLocked = true,
            armedDurationMs = oneHour,
            preferredDurationMs = 30_000L,
            pendingCooldownDurationMs = null,
            availableSlotDurationsMs = listOf(30_000L, oneHour, 6 * oneHour, sevenDays)
        )
        assertEquals(oneHour, dial.activeSlotDurationMs)
        assertTrue(dial.hasLongerSlot)
    }

    @Test
    fun isoWeekKeyFormatsAcrossYearBoundary() {
        val dec31 = LocalDate.of(2026, 12, 31)
        val jan1 = LocalDate.of(2027, 1, 1)
        assertEquals("2026-W53", PlayStoreLockMath.isoWeekKey(dec31))
        assertEquals("2026-W53", PlayStoreLockMath.isoWeekKey(jan1))
        assertEquals("2027-W01", PlayStoreLockMath.isoWeekKey(LocalDate.of(2027, 1, 4)))
        assertTrue(ZonedDateTime.of(2027, 1, 4, 2, 30, 0, 0, zone).let(PlayStoreLockMath::isInsideDailyWindow))
        assertTrue(ZonedDateTime.of(2027, 1, 4, 4, 29, 59, 0, zone).let(PlayStoreLockMath::isInsideDailyWindow))
        assertFalse(ZonedDateTime.of(2027, 1, 4, 4, 30, 0, 0, zone).let(PlayStoreLockMath::isInsideDailyWindow))
    }

    @Test
    fun toggleOnOffAndFailureReportingResult() {
        val toggledOn = PlayStoreLockMath.buildApplyResult(
            lockArmed = true,
            inAutoUpdateWindow = false,
            applied = true,
            hiddenNow = true
        )
        assertTrue(toggledOn.applied)
        assertTrue(toggledOn.hiddenNow)
        assertEquals("Play Store HIDDEN", toggledOn.message)
        assertNull(toggledOn.errorDetail)

        val toggledOff = PlayStoreLockMath.buildApplyResult(
            lockArmed = false,
            inAutoUpdateWindow = false,
            applied = true,
            hiddenNow = false
        )
        assertTrue(toggledOff.applied)
        assertFalse(toggledOff.hiddenNow)
        assertEquals("Google Play Lock OFF.", toggledOff.message)
        assertNull(toggledOff.errorDetail)

        val failedFalse = PlayStoreLockMath.buildApplyResult(
            lockArmed = true,
            inAutoUpdateWindow = false,
            applied = false,
            hiddenNow = false
        )
        assertFalse(failedFalse.applied)
        assertFalse(failedFalse.hiddenNow)
        assertNotNull(failedFalse.errorDetail)
        assertTrue(failedFalse.errorDetail!!.contains("com.android.vending"))

        val failedException = PlayStoreLockMath.buildApplyResult(
            lockArmed = true,
            inAutoUpdateWindow = false,
            applied = false,
            hiddenNow = false,
            errorDetail = "SecurityException: not device owner"
        )
        assertFalse(failedException.applied)
        assertEquals("SecurityException: not device owner", failedException.errorDetail)
        assertEquals("SecurityException: not device owner", failedException.message)
    }

    @Test
    fun userControlDisabledPackagesPreservesSelfAndOtherEntries() {
        val selfPkg = "com.focuslock.app"
        val otherPkg = "com.example.other"

        val lockedPlan = PlayStoreLockMath.enforcementPlan(lockArmed = true, inAutoUpdateWindow = false)
        assertTrue(lockedPlan.protectPlayStoreUserControl)

        val windowPlan = PlayStoreLockMath.enforcementPlan(lockArmed = true, inAutoUpdateWindow = true)
        assertFalse(windowPlan.protectPlayStoreUserControl)

        val unlockedPlan = PlayStoreLockMath.enforcementPlan(lockArmed = false, inAutoUpdateWindow = false)
        assertFalse(unlockedPlan.protectPlayStoreUserControl)

        val protectedList = PlayStoreLockMath.computeUserControlDisabledPackages(
            existing = listOf(otherPkg),
            selfPackage = selfPkg,
            protectPlayStore = true
        )
        assertTrue(selfPkg in protectedList)
        assertTrue(otherPkg in protectedList)
        assertTrue(PlayStoreLockMath.PLAY_STORE_PACKAGE in protectedList)

        val unprotectedList = PlayStoreLockMath.computeUserControlDisabledPackages(
            existing = protectedList,
            selfPackage = selfPkg,
            protectPlayStore = false
        )
        assertTrue(selfPkg in unprotectedList)
        assertTrue(otherPkg in unprotectedList)
        assertFalse(PlayStoreLockMath.PLAY_STORE_PACKAGE in unprotectedList)
    }
}
