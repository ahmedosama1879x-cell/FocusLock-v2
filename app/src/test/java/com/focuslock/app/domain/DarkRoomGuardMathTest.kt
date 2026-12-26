package com.focuslock.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkRoomGuardMathTest {

    private val chromePkg = "com.android.chrome"
    private val notebookPkg = "com.google.android.apps.labs.language.tailwind"
    private val mapsPkg = "com.google.android.apps.maps"
    private val phonePkg = "com.samsung.android.dialer"

    private val defaultConfig = DarkRoomConfig()

    private fun sample(
        tMs: Long,
        lux: Float = 5f,
        ax: Float = 9.5f,
        ay: Float = 0.5f,
        az: Float = 2.0f,
        stdDev: Float = 0.3f,
        screenInteractive: Boolean = true,
        foregroundPackage: String? = chromePkg,
        isGuardEnabled: Boolean = true,
        isInAllowedStudyWindow: Boolean = false
    ) = SensorSample(
        elapsedRealtimeMs = tMs,
        lux = lux,
        ax = ax,
        ay = ay,
        az = az,
        accelStdDevMs2 = stdDev,
        screenInteractive = screenInteractive,
        foregroundPackage = foregroundPackage,
        isGuardEnabled = isGuardEnabled,
        isInAllowedStudyWindow = isInAllowedStudyWindow
    )

    @Test
    fun flatFaceUpOnDeskAt2LuxIsRejectedAsFlatOrMoving() {
        var state = DarkRoomInternalState()
        val d1 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 1_000L, lux = 2f, ax = 0f, ay = 0f, az = 9.81f, stdDev = 0.1f),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.FLAT_OR_MOVING, d1.state)
        assertEquals(0f, d1.tiltDegFromFlatFaceUp, 0.05f)
        assertEquals(0L, d1.countdownRemainingMs)
        assertFalse(d1.shouldTriggerQuickBlock)
        assertNull(d1.updatedSession)

        state = d1.nextInternalState
        val d2 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 15_000L, lux = 2f, ax = 0f, ay = 0f, az = 9.81f, stdDev = 0.1f),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.FLAT_OR_MOVING, d2.state)
        assertFalse(d2.shouldTriggerQuickBlock)
        assertNull(d2.updatedSession)
    }

    @Test
    fun sideLyingInBedInChromeFor8SecondsTriggers30MinDarkRoomSession() {
        var state = DarkRoomInternalState()
        val start = 10_000L

        val d0 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = start, lux = 5f, ax = 9.5f, ay = 0.5f, az = 2.0f, foregroundPackage = chromePkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, d0.state)
        assertEquals(8_000L, d0.countdownRemainingMs)
        assertTrue(d0.tiltDegFromFlatFaceUp > 70f)
        assertFalse(d0.shouldTriggerQuickBlock)
        assertNull(d0.updatedSession)

        state = d0.nextInternalState
        val dMid = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = start + 5_000L, lux = 5f, ax = 9.5f, ay = 0.5f, az = 2.0f, foregroundPackage = chromePkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dMid.state)
        assertEquals(3_000L, dMid.countdownRemainingMs)
        assertFalse(dMid.shouldTriggerQuickBlock)

        state = dMid.nextInternalState
        val triggerTime = start + 8_000L
        val dTrigger = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = triggerTime, lux = 5f, ax = 9.5f, ay = 0.5f, az = 2.0f, foregroundPackage = chromePkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.TRIGGER_LOCK, dTrigger.state)
        assertEquals(0L, dTrigger.countdownRemainingMs)
        assertTrue(dTrigger.shouldTriggerQuickBlock)

        val session = dTrigger.updatedSession
        assertNotNull(session)
        assertEquals(QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.id, session!!.profileId)
        assertEquals(setOf(chromePkg, notebookPkg), session.packages)
        assertEquals(triggerTime, session.startedAtElapsedMs)
        assertEquals(triggerTime + 30L * 60L * 1_000L, session.endsAtElapsedMs)
        assertEquals(QuickBlockSource.DARK_ROOM_GUARD, session.source)
    }

    @Test
    fun proppedUpInBedInNotebookLmFor8SecondsTriggers30MinSession() {
        var state = DarkRoomInternalState()
        val start = 20_000L

        val d0 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = start, lux = 12f, ax = 0f, ay = 6.9f, az = 6.9f, foregroundPackage = notebookPkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, d0.state)
        assertEquals(45f, d0.tiltDegFromFlatFaceUp, 0.5f)
        assertFalse(d0.shouldTriggerQuickBlock)

        state = d0.nextInternalState
        val triggerTime = start + 8_000L
        val dTrigger = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = triggerTime, lux = 12f, ax = 0f, ay = 6.9f, az = 6.9f, foregroundPackage = notebookPkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.TRIGGER_LOCK, dTrigger.state)
        assertTrue(dTrigger.shouldTriggerQuickBlock)
        val session = dTrigger.updatedSession!!
        assertEquals(QuickBlockSource.DARK_ROOM_GUARD, session.source)
        assertEquals(setOf(chromePkg, notebookPkg), session.packages)
        assertEquals(triggerTime + 30L * 60L * 1_000L, session.endsAtElapsedMs)
    }

    @Test
    fun briefDipBelow14LuxFollowedBy25LuxResetsDebounceCleanly() {
        var state = DarkRoomInternalState()

        val d0 = DarkRoomGuardEvaluator.step(state, sample(tMs = 1_000L, lux = 8f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, d0.state)
        assertEquals(8_000L, d0.countdownRemainingMs)

        state = d0.nextInternalState
        val d4s = DarkRoomGuardEvaluator.step(state, sample(tMs = 5_000L, lux = 8f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, d4s.state)
        assertEquals(4_000L, d4s.countdownRemainingMs)

        // Bright sample >= 22 lx must clear dark latch and reset debounce.
        state = d4s.nextInternalState
        val dBright = DarkRoomGuardEvaluator.step(state, sample(tMs = 6_000L, lux = 25f), null, defaultConfig)
        assertEquals(DarkRoomState.BRIGHT, dBright.state)
        assertEquals(0L, dBright.countdownRemainingMs)
        assertFalse(dBright.shouldTriggerQuickBlock)

        // Returning to dark must start a fresh 8s countdown (not resume from 4s).
        state = dBright.nextInternalState
        val dDarkAgain = DarkRoomGuardEvaluator.step(state, sample(tMs = 7_000L, lux = 8f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dDarkAgain.state)
        assertEquals(8_000L, dDarkAgain.countdownRemainingMs)
        assertFalse(dDarkAgain.shouldTriggerQuickBlock)
    }

    @Test
    fun hysteresisBand16LuxStaysDarkUntilAtLeast22Lux() {
        var state = DarkRoomInternalState()

        // First enter darkness below 14 lx.
        val dDark = DarkRoomGuardEvaluator.step(state, sample(tMs = 1_000L, lux = 10f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dDark.state)
        assertTrue(dDark.nextInternalState.isDarkLatched)

        // 16 lx is inside [14, 22) hysteresis band: must remain dark and keep counting down.
        state = dDark.nextInternalState
        val dBand1 = DarkRoomGuardEvaluator.step(state, sample(tMs = 5_000L, lux = 16f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dBand1.state)
        assertEquals(4_000L, dBand1.countdownRemainingMs)
        assertTrue(dBand1.nextInternalState.isDarkLatched)

        // 21.9 lx is still below 22 lx: stays dark.
        state = dBand1.nextInternalState
        val dBand2 = DarkRoomGuardEvaluator.step(state, sample(tMs = 7_000L, lux = 21.9f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dBand2.state)
        assertEquals(2_000L, dBand2.countdownRemainingMs)

        // 22.0 lx reaches exitLuxThreshold: clears darkness immediately.
        state = dBand2.nextInternalState
        val dClear = DarkRoomGuardEvaluator.step(state, sample(tMs = 8_000L, lux = 22.0f), null, defaultConfig)
        assertEquals(DarkRoomState.BRIGHT, dClear.state)
        assertFalse(dClear.nextInternalState.isDarkLatched)
        assertEquals(0L, dClear.countdownRemainingMs)

        // Once bright, 16 lx must NOT re-enter darkness (since 16 >= enterLuxThreshold 14).
        state = dClear.nextInternalState
        val dStillBright = DarkRoomGuardEvaluator.step(state, sample(tMs = 9_000L, lux = 16f), null, defaultConfig)
        assertEquals(DarkRoomState.BRIGHT, dStillBright.state)
        assertFalse(dStillBright.nextInternalState.isDarkLatched)
    }

    @Test
    fun walkingHighMotionVarianceAt5LuxIsRejected() {
        var state = DarkRoomInternalState()
        val d0 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 1_000L, lux = 5f, stdDev = 4.0f),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.FLAT_OR_MOVING, d0.state)
        assertFalse(d0.shouldTriggerQuickBlock)
        assertNull(d0.updatedSession)

        state = d0.nextInternalState
        val dLater = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 20_000L, lux = 5f, stdDev = 4.0f),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.FLAT_OR_MOVING, dLater.state)
        assertFalse(dLater.shouldTriggerQuickBlock)
    }

    @Test
    fun screenInteractiveFalseImmediatelyReturnsScreenOffAndClearsCountdown() {
        var state = DarkRoomInternalState()

        val dArmed = DarkRoomGuardEvaluator.step(state, sample(tMs = 1_000L, lux = 5f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dArmed.state)

        state = dArmed.nextInternalState
        val dMid = DarkRoomGuardEvaluator.step(state, sample(tMs = 6_000L, lux = 5f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dMid.state)
        assertEquals(3_000L, dMid.countdownRemainingMs)

        // Screen turns off -> immediate SCREEN_OFF and countdown cleared.
        state = dMid.nextInternalState
        val dOff = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 7_000L, lux = 5f, screenInteractive = false),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.SCREEN_OFF, dOff.state)
        assertEquals(0L, dOff.countdownRemainingMs)
        assertFalse(dOff.shouldTriggerQuickBlock)
        assertNull(dOff.nextInternalState.darkConditionStartedMs)

        // Screen turns back on in dark -> countdown restarts from full 8s.
        state = dOff.nextInternalState
        val dResume = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 9_000L, lux = 5f, screenInteractive = true),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dResume.state)
        assertEquals(8_000L, dResume.countdownRemainingMs)
        assertFalse(dResume.shouldTriggerQuickBlock)
    }

    @Test
    fun extendOnlyLockNeverShortensExistingLongerQuickBlockSession() {
        val minute = 60L * 1_000L
        val existingLongSession = QuickBlockEngine.startOrExtend(
            existing = null,
            profileId = QuickBlockProfile.DEFAULT_LOOPHOLE_PROFILE.id,
            packages = setOf(chromePkg, notebookPkg, "com.android.vending"),
            nowElapsedMs = 1_000L,
            requestedDurationMs = 120L * minute, // 2 hours
            source = QuickBlockSource.MANUAL
        )

        var state = DarkRoomInternalState()
        val d0 = DarkRoomGuardEvaluator.step(state, sample(tMs = 10_000L, lux = 4f), existingLongSession, defaultConfig)
        state = d0.nextInternalState
        val dTrigger = DarkRoomGuardEvaluator.step(state, sample(tMs = 18_000L, lux = 4f), existingLongSession, defaultConfig)

        assertEquals(DarkRoomState.TRIGGER_LOCK, dTrigger.state)
        assertTrue(dTrigger.shouldTriggerQuickBlock)
        val updated = dTrigger.updatedSession!!
        // Existing 2-hour session ends much later than 18_000 + 30 min; must not be shortened.
        assertEquals(existingLongSession.endsAtElapsedMs, updated.endsAtElapsedMs)
        assertTrue(updated.packages.containsAll(setOf(chromePkg, notebookPkg, "com.android.vending")))
        assertEquals(QuickBlockSource.DARK_ROOM_GUARD, updated.source)
    }

    @Test
    fun nonTargetForegroundAppDoesNotTrigger() {
        var state = DarkRoomInternalState()

        val dPhone1 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 1_000L, lux = 3f, foregroundPackage = phonePkg),
            existingSession = null,
            config = defaultConfig
        )
        assertFalse(dPhone1.shouldTriggerQuickBlock)
        assertNull(dPhone1.updatedSession)

        state = dPhone1.nextInternalState
        val dMaps2 = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 20_000L, lux = 3f, foregroundPackage = mapsPkg),
            existingSession = null,
            config = defaultConfig
        )
        assertFalse(dMaps2.shouldTriggerQuickBlock)
        assertNull(dMaps2.updatedSession)
        assertFalse(dMaps2.state == DarkRoomState.TRIGGER_LOCK)

        // Switching to Chrome after Maps must start a fresh 8s countdown rather than instant-triggering.
        state = dMaps2.nextInternalState
        val dChromeStart = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 21_000L, lux = 3f, foregroundPackage = chromePkg),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dChromeStart.state)
        assertEquals(8_000L, dChromeStart.countdownRemainingMs)
        assertFalse(dChromeStart.shouldTriggerQuickBlock)
    }

    @Test
    fun zeroVectorAndNonFiniteAccelerometerDoNotProduceNaN() {
        val zeroTilt = computeTiltDegFromFlatFaceUp(0f, 0f, 0f)
        assertFalse(zeroTilt.isNaN())
        assertEquals(0f, zeroTilt, 0.001f)

        val tinyTilt = computeTiltDegFromFlatFaceUp(1e-6f, -1e-6f, 1e-6f)
        assertFalse(tinyTilt.isNaN())
        assertEquals(0f, tinyTilt, 0.001f)

        val nanTilt = computeTiltDegFromFlatFaceUp(Float.NaN, 0f, 9.81f)
        assertFalse(nanTilt.isNaN())
        assertEquals(0f, nanTilt, 0.001f)

        assertEquals(90f, computeTiltDegFromFlatFaceUp(9.81f, 0f, 0f), 0.05f)
        assertEquals(180f, computeTiltDegFromFlatFaceUp(0f, 0f, -9.81f), 0.05f)

        val decision = DarkRoomGuardEvaluator.step(
            prevState = DarkRoomInternalState(),
            sample = sample(tMs = 1_000L, lux = 2f, ax = 0f, ay = 0f, az = 0f),
            existingSession = null,
            config = defaultConfig
        )
        assertFalse(decision.tiltDegFromFlatFaceUp.isNaN())
        assertEquals(DarkRoomState.FLAT_OR_MOVING, decision.state)
        assertFalse(decision.shouldTriggerQuickBlock)
    }

    @Test
    fun regressiveTimestampIsIgnoredAndCooldownSuppressesImmediateRetrigger() {
        var state = DarkRoomInternalState()
        val d0 = DarkRoomGuardEvaluator.step(state, sample(tMs = 10_000L, lux = 4f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, d0.state)
        assertEquals(8_000L, d0.countdownRemainingMs)

        // Regressive timestamp (< 10_000L) must be ignored without mutating state.
        state = d0.nextInternalState
        val dRegressive = DarkRoomGuardEvaluator.step(state, sample(tMs = 5_000L, lux = 100f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dRegressive.state)
        assertEquals(8_000L, dRegressive.countdownRemainingMs)
        assertEquals(state, dRegressive.nextInternalState)
        assertFalse(dRegressive.shouldTriggerQuickBlock)

        // Trigger at 18_000L -> enters cooldown until 18_000 + 300_000 = 318_000L.
        val dTrigger = DarkRoomGuardEvaluator.step(state, sample(tMs = 18_000L, lux = 4f), null, defaultConfig)
        assertEquals(DarkRoomState.TRIGGER_LOCK, dTrigger.state)
        assertTrue(dTrigger.shouldTriggerQuickBlock)

        state = dTrigger.nextInternalState
        val dCooldown = DarkRoomGuardEvaluator.step(state, sample(tMs = 60_000L, lux = 4f), dTrigger.updatedSession, defaultConfig)
        assertEquals(DarkRoomState.COOLDOWN, dCooldown.state)
        assertFalse(dCooldown.shouldTriggerQuickBlock)

        // After cooldown elapses, guard can arm countdown again.
        state = dCooldown.nextInternalState
        val dPostCooldown = DarkRoomGuardEvaluator.step(state, sample(tMs = 318_000L, lux = 4f), dTrigger.updatedSession, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dPostCooldown.state)
        assertEquals(8_000L, dPostCooldown.countdownRemainingMs)
    }

    @Test
    fun disabledOrAllowedStudyWindowReturnsDisabledAndClearsCountdown() {
        var state = DarkRoomInternalState()
        val dArmed = DarkRoomGuardEvaluator.step(state, sample(tMs = 1_000L, lux = 4f), null, defaultConfig)
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, dArmed.state)

        state = dArmed.nextInternalState
        val dStudy = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 5_000L, lux = 4f, isInAllowedStudyWindow = true),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.DISABLED, dStudy.state)
        assertEquals(0L, dStudy.countdownRemainingMs)
        assertFalse(dStudy.shouldTriggerQuickBlock)

        state = dStudy.nextInternalState
        val dDisabled = DarkRoomGuardEvaluator.step(
            prevState = state,
            sample = sample(tMs = 6_000L, lux = 4f, isGuardEnabled = false),
            existingSession = null,
            config = defaultConfig
        )
        assertEquals(DarkRoomState.DISABLED, dDisabled.state)
        assertFalse(dDisabled.shouldTriggerQuickBlock)
    }

    @Test
    fun unitNormExactEnterLuxAndExactMinTiltBoundaries() {
        // Unit vector (norm == 1.0f) must compute 90 degrees, not collapse to 0f
        assertEquals(90f, computeTiltDegFromFlatFaceUp(1f, 0f, 0f), 0.01f)

        // Exact enterLuxThreshold (14f) when not latched dark remains BRIGHT (strict <)
        val config = DarkRoomConfig(enterLuxThreshold = 14f, minHandheldTiltDeg = 90f)
        val atEnterLux = DarkRoomGuardEvaluator.step(
            prevState = DarkRoomInternalState(),
            sample = sample(tMs = 1_000L, lux = 14f, ax = 9.81f, ay = 0f, az = 0f),
            existingSession = null,
            config = config
        )
        assertEquals(DarkRoomState.BRIGHT, atEnterLux.state)

        // Exact minHandheldTiltDeg (90.0f) qualifies as handheld (>=) -> ARMED_COUNTDOWN
        val atExactTilt = DarkRoomGuardEvaluator.step(
            prevState = DarkRoomInternalState(),
            sample = sample(tMs = 2_000L, lux = 5f, ax = 9.81f, ay = 0f, az = 0f),
            existingSession = null,
            config = config
        )
        assertEquals(DarkRoomState.ARMED_COUNTDOWN, atExactTilt.state)
    }

    @Test
    fun calibratedGalaxyA14DefaultsAre2LuxEnterAnd6LuxExit() {
        assertEquals(2.0f, DarkRoomGuardMath.DEFAULT_ENTER_LUX, 0.001f)
        assertEquals(6.0f, DarkRoomGuardMath.DEFAULT_EXIT_LUX, 0.001f)
        val cfg = DarkRoomLuxConfig()
        assertEquals(2.0f, cfg.enterLux, 0.001f)
        assertEquals(6.0f, cfg.exitLux, 0.001f)
    }

    @Test
    fun flatBlanketZeroLuxWithZeroNewCallbacksTriggersAfterDwell() {
        var state = DarkRoomLuxState()
        val cfg = DarkRoomLuxConfig() // enter=2.0f, exit=6.0f, dwell=8_000L

        val d0 = DarkRoomGuardMath.evaluateTick(
            prev = state,
            nowElapsedMs = 1_000L,
            freshLux = 0.0f,
            screenOn = true,
            isArmed = true,
            config = cfg
        )
        assertEquals(DarkRoomLuxPhase.DWELLING, d0.phase)
        assertEquals(0.0f, d0.effectiveLux!!, 0.001f)
        assertEquals(8_000L, d0.dwellRemainingMs)
        assertFalse(d0.shouldEnforceGuard)
        assertFalse(d0.enteredGuardNow)

        // STK33512 emits zero callbacks while flat at 0.0 lx -> freshLux = null retains last-seen 0.0f
        state = d0.nextState
        val dMid = DarkRoomGuardMath.evaluateTick(
            prev = state,
            nowElapsedMs = 5_000L,
            freshLux = null,
            screenOn = true,
            isArmed = true,
            config = cfg
        )
        assertEquals(DarkRoomLuxPhase.DWELLING, dMid.phase)
        assertEquals(0.0f, dMid.effectiveLux!!, 0.001f)
        assertEquals(4_000L, dMid.dwellRemainingMs)
        assertFalse(dMid.shouldEnforceGuard)

        state = dMid.nextState
        val dTrigger = DarkRoomGuardMath.evaluateTick(
            prev = state,
            nowElapsedMs = 9_000L,
            freshLux = null,
            screenOn = true,
            isArmed = true,
            config = cfg
        )
        assertEquals(DarkRoomLuxPhase.DARK_TRIGGERED, dTrigger.phase)
        assertEquals(0.0f, dTrigger.effectiveLux!!, 0.001f)
        assertEquals(0L, dTrigger.dwellRemainingMs)
        assertTrue(dTrigger.shouldEnforceGuard)
        assertTrue(dTrigger.enteredGuardNow)
    }

    @Test
    fun darkRoomOneLuxEntersFiveLuxStaysLatchedAndSevenLuxExitsCleanly() {
        var state = DarkRoomLuxState()
        val cfg = DarkRoomLuxConfig()

        // 1.0 lx dark room -> starts dwell and triggers at 8s
        val d0 = DarkRoomGuardMath.evaluateTick(state, 10_000L, freshLux = 1.0f, screenOn = true, isArmed = true, config = cfg)
        assertEquals(DarkRoomLuxPhase.DWELLING, d0.phase)
        assertTrue(d0.nextState.isDarkLatched)

        state = d0.nextState
        val dTriggered = DarkRoomGuardMath.evaluateTick(state, 18_000L, freshLux = 1.0f, screenOn = true, isArmed = true, config = cfg)
        assertEquals(DarkRoomLuxPhase.DARK_TRIGGERED, dTriggered.phase)
        assertTrue(dTriggered.shouldEnforceGuard)
        assertTrue(dTriggered.enteredGuardNow)

        // 5.0 lx stays latched (hysteresis below exitLux 6.0 lx)
        state = dTriggered.nextState
        val dHysteresis = DarkRoomGuardMath.evaluateTick(state, 20_000L, freshLux = 5.0f, screenOn = true, isArmed = true, config = cfg)
        assertEquals(DarkRoomLuxPhase.DARK_TRIGGERED, dHysteresis.phase)
        assertTrue(dHysteresis.shouldEnforceGuard)
        assertFalse(dHysteresis.enteredGuardNow)
        assertTrue(dHysteresis.nextState.isDarkLatched)

        // 7.0 lx desk floor >= 6.0 lx -> exits cleanly
        state = dHysteresis.nextState
        val dExit = DarkRoomGuardMath.evaluateTick(state, 22_000L, freshLux = 7.0f, screenOn = true, isArmed = true, config = cfg)
        assertEquals(DarkRoomLuxPhase.BRIGHT, dExit.phase)
        assertFalse(dExit.shouldEnforceGuard)
        assertFalse(dExit.nextState.isDarkLatched)

        // Once bright, 5.0 lx (> 2.0 lx) must NOT re-enter dark room
        state = dExit.nextState
        val dStillBright = DarkRoomGuardMath.evaluateTick(state, 24_000L, freshLux = 5.0f, screenOn = true, isArmed = true, config = cfg)
        assertEquals(DarkRoomLuxPhase.BRIGHT, dStillBright.phase)
        assertFalse(dStillBright.shouldEnforceGuard)
        assertFalse(dStillBright.nextState.isDarkLatched)
    }

    @Test
    fun darkRoomToggleRespectsCardCooldownCoreTimerOrGatingAndEmergencyClear() {
        // Unlocked: can freely disable
        assertEquals(
            ShieldMutationDecision.ALLOW,
            DarkRoomGuardMath.evaluateArmedToggle(
                currentlyArmed = true,
                requestedArmed = false,
                cardCooldownLockArmed = false,
                coreTimerArmed = false
            )
        )
        // Per-card CooldownManager timer locked: blocks disarm
        assertEquals(
            ShieldMutationDecision.REJECT_LOCKED,
            DarkRoomGuardMath.evaluateArmedToggle(
                currentlyArmed = true,
                requestedArmed = false,
                cardCooldownLockArmed = true,
                coreTimerArmed = false
            )
        )
        // COCKPIT Core Timer locked: blocks disarm
        assertEquals(
            ShieldMutationDecision.REJECT_LOCKED,
            DarkRoomGuardMath.evaluateArmedToggle(
                currentlyArmed = true,
                requestedArmed = false,
                cardCooldownLockArmed = false,
                coreTimerArmed = true
            )
        )
        // Upward-only tighten (enabling while locked) is allowed
        assertEquals(
            ShieldMutationDecision.ALLOW,
            DarkRoomGuardMath.evaluateArmedToggle(
                currentlyArmed = false,
                requestedArmed = true,
                cardCooldownLockArmed = true,
                coreTimerArmed = true
            )
        )
        // Emergency Recovery teardown always allows disarm
        assertEquals(
            ShieldMutationDecision.ALLOW,
            DarkRoomGuardMath.evaluateArmedToggle(
                currentlyArmed = true,
                requestedArmed = false,
                cardCooldownLockArmed = true,
                coreTimerArmed = true,
                forceEmergencyClear = true
            )
        )
    }

    @Test
    fun layer1DistractionAppGateBlocksBenignAndNonMonitoredAppsEvenIfInMonitoredSet() {
        val benignPackages = listOf(
            "com.focus.launcher",
            "com.sec.android.app.launcher",
            "com.samsung.android.dialer",
            "com.android.phone",
            "com.sec.android.app.camera",
            "com.sec.android.app.clockpackage",
            "com.android.settings",
            "com.focuslock.app"
        )
        // Even if benign packages are erroneously present in monitoredPackages, Layer 1 MUST reject them
        val cfg = DarkRoomGuardConfig(
            monitoredPackages = (benignPackages + "com.google.android.youtube").toSet(),
            nightWindowEnabled = false
        )
        for (pkg in benignPackages) {
            assertFalse(DarkRoomGuardMath.isEligibleDistractionPackage(pkg, cfg.monitoredPackages))
            val d = DarkRoomGuardMath.evaluateGuardedTick(
                prev = DarkRoomGuardState(),
                nowElapsedMs = 10_000L,
                freshLux = 0.0f,
                screenOn = true,
                isArmed = true,
                foregroundPackage = pkg,
                localMinuteOfDay = 23 * 60,
                config = cfg
            )
            assertEquals(DarkRoomGuardPhase.NON_DISTRACTION_APP, d.phase)
            assertFalse(d.enteredWarningNow)
            assertFalse(d.shouldEnforceNow)
        }
        // Unselected third-party app also does not accumulate dwell
        val dOther = DarkRoomGuardMath.evaluateGuardedTick(
            prev = DarkRoomGuardState(),
            nowElapsedMs = 10_000L,
            freshLux = 0.0f,
            screenOn = true,
            isArmed = true,
            foregroundPackage = "com.example.reader",
            localMinuteOfDay = 23 * 60,
            config = cfg
        )
        assertEquals(DarkRoomGuardPhase.NON_DISTRACTION_APP, dOther.phase)

        // Monitored distraction app accumulates dwell
        val dYoutube = DarkRoomGuardMath.evaluateGuardedTick(
            prev = DarkRoomGuardState(),
            nowElapsedMs = 10_000L,
            freshLux = 0.0f,
            screenOn = true,
            isArmed = true,
            foregroundPackage = "com.google.android.youtube",
            localMinuteOfDay = 23 * 60,
            config = cfg
        )
        assertEquals(DarkRoomGuardPhase.DWELLING, dYoutube.phase)
        assertEquals(20_000L, dYoutube.dwellRemainingMs)
    }

    @Test
    fun layer2Requires20sDwellThen10sWarningAndEnforcesOnlyOnUncancelledExpiry() {
        val cfg = DarkRoomGuardConfig(
            monitoredPackages = setOf("com.instagram.android"),
            nightWindowEnabled = true
        )
        var st = DarkRoomGuardState()
        val nightMin = 23 * 60 + 30

        // t=1s: enters dwell (20s remaining)
        val d0 = DarkRoomGuardMath.evaluateGuardedTick(st, 1_000L, 1.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.DWELLING, d0.phase)
        assertEquals(20_000L, d0.dwellRemainingMs)
        assertFalse(d0.enteredWarningNow)
        assertFalse(d0.shouldEnforceNow)
        st = d0.nextState

        // t=15s: still dwelling via last-seen lux hold (freshLux = null)
        val dMid = DarkRoomGuardMath.evaluateGuardedTick(st, 15_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.DWELLING, dMid.phase)
        assertEquals(6_000L, dMid.dwellRemainingMs)
        assertFalse(dMid.enteredWarningNow)
        st = dMid.nextState

        // t=21s (20s elapsed): enters 10s WARNING phase, still does NOT enforce yet
        val dWarn = DarkRoomGuardMath.evaluateGuardedTick(st, 21_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dWarn.phase)
        assertTrue(dWarn.enteredWarningNow)
        assertFalse(dWarn.shouldEnforceNow)
        assertEquals(10_000L, dWarn.warningRemainingMs)
        st = dWarn.nextState

        // t=26s: 5s left in warning
        val dWarnMid = DarkRoomGuardMath.evaluateGuardedTick(st, 26_000L, 4.5f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dWarnMid.phase)
        assertFalse(dWarnMid.enteredWarningNow)
        assertFalse(dWarnMid.shouldEnforceNow)
        assertEquals(5_000L, dWarnMid.warningRemainingMs)
        st = dWarnMid.nextState

        // t=31s (10s warning expired uncancelled): ENFORCED fires once
        val dEnforce = DarkRoomGuardMath.evaluateGuardedTick(st, 31_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.ENFORCED, dEnforce.phase)
        assertTrue(dEnforce.shouldEnforceNow)
        assertEquals("com.instagram.android", dEnforce.triggerPackage)
        st = dEnforce.nextState

        // Subsequent dark tick stays ENFORCED without re-firing
        val dStay = DarkRoomGuardMath.evaluateGuardedTick(st, 35_000L, 1.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.ENFORCED, dStay.phase)
        assertFalse(dStay.shouldEnforceNow)
        st = dStay.nextState

        // Bright light (>= 6.0 lx) clears cleanly and flags clearedByLightNow
        val dBright = DarkRoomGuardMath.evaluateGuardedTick(st, 36_000L, 7.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.BRIGHT, dBright.phase)
        assertTrue(dBright.clearedByLightNow)
    }

    @Test
    fun layer2AccidentalCancelAbortsWarningWithoutEnforcementAndSuppressesImmediateRetrigger() {
        val cfg = DarkRoomGuardConfig(
            monitoredPackages = setOf("com.instagram.android"),
            nightWindowEnabled = true
        )
        var st = DarkRoomGuardState()
        val nightMin = 2 * 60 // 02:00 AM

        st = DarkRoomGuardMath.evaluateGuardedTick(st, 1_000L, 0.5f, true, true, "com.instagram.android", nightMin, cfg).nextState
        val dWarn = DarkRoomGuardMath.evaluateGuardedTick(st, 21_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dWarn.phase)
        assertTrue(dWarn.enteredWarningNow)

        // User taps "Accidental / Cancel" at t=24s
        val (cancelledState, didCancel) = DarkRoomGuardMath.cancelWarning(dWarn.nextState, 24_000L, cfg)
        assertTrue(didCancel)
        assertEquals(DarkRoomGuardPhase.CANCELLED_COOLDOWN, cancelledState.phase)

        // Even at t=40s (past old 31s deadline), enforcement MUST NOT fire
        val dSuppressed = DarkRoomGuardMath.evaluateGuardedTick(cancelledState, 40_000L, 0.5f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.CANCELLED_COOLDOWN, dSuppressed.phase)
        assertFalse(dSuppressed.shouldEnforceNow)
        assertFalse(dSuppressed.enteredWarningNow)
    }

    @Test
    fun layer3NightWindow2200To0600GatesEnforcementAndRespectsToggleOff() {
        assertFalse(DarkRoomGuardMath.isWithinNightWindow(21 * 60 + 59))
        assertTrue(DarkRoomGuardMath.isWithinNightWindow(22 * 60))
        assertTrue(DarkRoomGuardMath.isWithinNightWindow(23 * 60 + 59))
        assertTrue(DarkRoomGuardMath.isWithinNightWindow(0))
        assertTrue(DarkRoomGuardMath.isWithinNightWindow(5 * 60 + 59))
        assertFalse(DarkRoomGuardMath.isWithinNightWindow(6 * 60))
        assertFalse(DarkRoomGuardMath.isWithinNightWindow(14 * 60))

        val nightOnCfg = DarkRoomGuardConfig(monitoredPackages = setOf("com.youtube"), nightWindowEnabled = true)
        val daytimeBlocked = DarkRoomGuardMath.evaluateGuardedTick(
            DarkRoomGuardState(), 1_000L, 0.0f, true, true, "com.youtube", 14 * 60, nightOnCfg
        )
        assertEquals(DarkRoomGuardPhase.OUTSIDE_NIGHT_WINDOW, daytimeBlocked.phase)
        assertFalse(daytimeBlocked.shouldEnforceNow)

        val nightOffCfg = nightOnCfg.copy(nightWindowEnabled = false)
        val daytimeAllowed = DarkRoomGuardMath.evaluateGuardedTick(
            DarkRoomGuardState(), 1_000L, 0.0f, true, true, "com.youtube", 14 * 60, nightOffCfg
        )
        assertEquals(DarkRoomGuardPhase.DWELLING, daytimeAllowed.phase)
    }

    @Test
    fun enforcedGrayscaleLockIsUpwardOnlyAtLeast1HourAndPreservesLongerLocks() {
        val oneHour = 60L * 60L * 1_000L
        val sixHours = 6L * oneHour

        // Unlocked -> locks for 1h
        assertEquals(oneHour, DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(false, null, null))
        // Shorter existing 30s lock -> ratchets up to 1h
        assertEquals(oneHour, DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(true, 30_000L, null))
        // Longer existing 6h lock -> preserves 6h (never shortens)
        assertEquals(sixHours, DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(true, sixHours, null))
        // Pending cooldown for 24h -> preserves 24h
        assertEquals(24L * oneHour, DarkRoomGuardMath.computeEnforcedGrayscaleLockDurationMs(true, oneHour, 24L * oneHour))
    }

    @Test
    fun m18dLightToCancelRequiresTwoConsecutiveSecondsAtOrAboveExitLuxDuringWarning() {
        val cfg = DarkRoomGuardConfig(monitoredPackages = setOf("com.instagram.android"), nightWindowEnabled = true)
        var st = DarkRoomGuardState()
        val nightMin = 23 * 60 + 15

        st = DarkRoomGuardMath.evaluateGuardedTick(st, 1_000L, 1.0f, true, true, "com.instagram.android", nightMin, cfg).nextState
        val dWarn = DarkRoomGuardMath.evaluateGuardedTick(st, 21_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dWarn.phase)
        assertTrue(dWarn.enteredWarningNow)
        st = dWarn.nextState

        // Ambient light returns at t=22s (within 3s brief-dip window): 0s elapsed -> still WARNING
        val dLight0 = DarkRoomGuardMath.evaluateGuardedTick(st, 22_000L, 10.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dLight0.phase)
        assertFalse(dLight0.abortedWarningByLightNow)
        assertFalse(dLight0.shouldEnforceNow)
        assertEquals(2_000L, dLight0.lightCancelRemainingMs)
        st = dLight0.nextState

        // t=23s with steady-bright null callback (STK33512 last-seen lux hold): 1s elapsed -> still WARNING
        val dLight1 = DarkRoomGuardMath.evaluateGuardedTick(st, 23_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dLight1.phase)
        assertFalse(dLight1.abortedWarningByLightNow)
        assertEquals(1_000L, dLight1.lightCancelRemainingMs)
        st = dLight1.nextState

        // t=24s (2 consecutive seconds >= exitLux): aborts WARNING cleanly as brief-dip light recovery
        val dLight2 = DarkRoomGuardMath.evaluateGuardedTick(st, 24_000L, null, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.BRIGHT, dLight2.phase)
        assertTrue(dLight2.abortedWarningByLightNow)
        assertTrue(dLight2.clearedByLightNow)
        assertTrue(dLight2.isBriefDipRecovery)
        assertFalse(dLight2.shouldEnforceNow)
    }

    @Test
    fun m18dNoFreeCancelInDarkAndBriefLightFlickerUnderTwoSecondsStillEnforces() {
        assertFalse(DarkRoomGuardMath.canCancelWarningByLight(null, 6.0f))
        assertFalse(DarkRoomGuardMath.canCancelWarningByLight(Float.NaN, 6.0f))
        assertFalse(DarkRoomGuardMath.canCancelWarningByLight(0.0f, 6.0f))
        assertFalse(DarkRoomGuardMath.canCancelWarningByLight(5.9f, 6.0f))
        assertTrue(DarkRoomGuardMath.canCancelWarningByLight(6.0f, 6.0f))

        val cfg = DarkRoomGuardConfig(monitoredPackages = setOf("com.instagram.android"), nightWindowEnabled = true)
        var st = DarkRoomGuardState()
        val nightMin = 1 * 60

        st = DarkRoomGuardMath.evaluateGuardedTick(st, 1_000L, 0.5f, true, true, "com.instagram.android", nightMin, cfg).nextState
        st = DarkRoomGuardMath.evaluateGuardedTick(st, 21_000L, null, true, true, "com.instagram.android", nightMin, cfg).nextState

        // 1-second light flash (< 2s) at t=25s..26s followed by dark at t=26.5s MUST NOT cancel or reset deadline
        st = DarkRoomGuardMath.evaluateGuardedTick(st, 25_000L, 12.0f, true, true, "com.instagram.android", nightMin, cfg).nextState
        st = DarkRoomGuardMath.evaluateGuardedTick(st, 26_000L, 12.0f, true, true, "com.instagram.android", nightMin, cfg).nextState
        val dBackDark = DarkRoomGuardMath.evaluateGuardedTick(st, 26_500L, 1.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.WARNING, dBackDark.phase)
        assertFalse(dBackDark.abortedWarningByLightNow)
        assertEquals(4_500L, dBackDark.warningRemainingMs)
        assertNull(dBackDark.nextState.lightRecoverySinceElapsedMs)

        // Original 10s deadline (t=31s) enforces cleanly in dark
        val dEnforce = DarkRoomGuardMath.evaluateGuardedTick(dBackDark.nextState, 31_000L, 1.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.ENFORCED, dEnforce.phase)
        assertTrue(dEnforce.shouldEnforceNow)
    }

    @Test
    fun m18dLateLightRecoveryDuringWarningAbortsCleanlyWithoutBriefDipFlag() {
        val cfg = DarkRoomGuardConfig(monitoredPackages = setOf("com.instagram.android"), nightWindowEnabled = true)
        var st = DarkRoomGuardState()
        val nightMin = 23 * 60

        st = DarkRoomGuardMath.evaluateGuardedTick(st, 1_000L, 0.5f, true, true, "com.instagram.android", nightMin, cfg).nextState
        st = DarkRoomGuardMath.evaluateGuardedTick(st, 21_000L, null, true, true, "com.instagram.android", nightMin, cfg).nextState
        // Stays dark for 5s into warning (> 3s brief-dip window), then lamp turns on for 2s
        st = DarkRoomGuardMath.evaluateGuardedTick(st, 26_000L, 15.0f, true, true, "com.instagram.android", nightMin, cfg).nextState
        val dAbort = DarkRoomGuardMath.evaluateGuardedTick(st, 28_000L, 15.0f, true, true, "com.instagram.android", nightMin, cfg)
        assertEquals(DarkRoomGuardPhase.BRIGHT, dAbort.phase)
        assertTrue(dAbort.abortedWarningByLightNow)
        assertFalse(dAbort.isBriefDipRecovery)
        assertFalse(dAbort.shouldEnforceNow)
    }

    @Test
    fun m18dTimerLockEnforcesAddOnlyDistractionAppsMutationGuard() {
        val yt = "com.google.android.youtube"
        val ig = "com.instagram.android"
        val reddit = "com.reddit.frontpage"

        // Unlocked: adding and removing both succeed
        val unlockedRemove = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(setOf(yt, ig), setOf(yt), isTimerLocked = false)
        assertTrue(unlockedRemove.allowed)
        assertEquals(setOf(yt), unlockedRemove.resultingPackages)
        assertTrue(unlockedRemove.blockedRemovals.isEmpty())

        // Locked: adding a new app succeeds immediately
        val lockedAdd = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(setOf(yt), setOf(yt, ig), isTimerLocked = true)
        assertTrue(lockedAdd.allowed)
        assertEquals(setOf(yt, ig), lockedAdd.resultingPackages)
        assertTrue(lockedAdd.blockedRemovals.isEmpty())

        // Locked: removing an existing app is blocked and existing apps are preserved
        val lockedRemove = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(setOf(yt, ig), setOf(yt), isTimerLocked = true)
        assertFalse(lockedRemove.allowed)
        assertEquals(setOf(yt, ig), lockedRemove.resultingPackages)
        assertEquals(setOf(ig), lockedRemove.blockedRemovals)

        // Locked: mixed add + remove preserves existing apps while flagging blocked removal
        val lockedMixed = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(setOf(yt, ig), setOf(yt, reddit), isTimerLocked = true)
        assertFalse(lockedMixed.allowed)
        assertEquals(setOf(yt, ig, reddit), lockedMixed.resultingPackages)
        assertEquals(setOf(ig), lockedMixed.blockedRemovals)

        // Emergency clear overrides lock cleanly
        val emergencyRemove = DarkRoomGuardMath.evaluateMonitoredPackagesMutation(setOf(yt, ig), emptySet(), isTimerLocked = true, forceEmergencyClear = true)
        assertTrue(emergencyRemove.allowed)
        assertTrue(emergencyRemove.resultingPackages.isEmpty())
    }

    @Test
    fun m18dTimerLockEnforcesTighteningOnlySubToggleRules() {
        // "Block distraction apps in QuickBlock (15m)": ON allowed while locked, OFF blocked while locked
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateQuickBlockSubToggle(false, true, isTimerLocked = true))
        assertEquals(ShieldMutationDecision.REJECT_LOCKED, DarkRoomGuardMath.evaluateQuickBlockSubToggle(true, false, isTimerLocked = true))
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateQuickBlockSubToggle(true, false, isTimerLocked = false))
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateQuickBlockSubToggle(true, false, isTimerLocked = true, forceEmergencyClear = true))

        // "NIGHT WINDOW (22:00–06:00)": OFF (tightening to 24/7) allowed while locked, ON (loosening) blocked while locked
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateNightWindowSubToggle(true, false, isTimerLocked = true))
        assertEquals(ShieldMutationDecision.REJECT_LOCKED, DarkRoomGuardMath.evaluateNightWindowSubToggle(false, true, isTimerLocked = true))
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateNightWindowSubToggle(false, true, isTimerLocked = false))
        assertEquals(ShieldMutationDecision.ALLOW, DarkRoomGuardMath.evaluateNightWindowSubToggle(false, true, isTimerLocked = true, forceEmergencyClear = true))
    }
}
