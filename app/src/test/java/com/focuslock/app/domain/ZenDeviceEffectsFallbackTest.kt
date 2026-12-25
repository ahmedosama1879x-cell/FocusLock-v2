package com.focuslock.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZenDeviceEffectsFallbackTest {

    @Test
    fun deviceEffectsCapableRequiresApi35AndNoArgBuilderAndSetter() {
        assertTrue(
            ZenRulePolicyMath.isDeviceEffectsCapable(
                apiLevel = 35,
                hasNoArgBuilderConstructor = true,
                hasRuleDeviceEffectsSetter = true
            )
        )
        // Samsung One UI 7 Android 15 ROM missing no-arg ZenDeviceEffects$Builder()
        assertFalse(
            ZenRulePolicyMath.isDeviceEffectsCapable(
                apiLevel = 35,
                hasNoArgBuilderConstructor = false,
                hasRuleDeviceEffectsSetter = true
            )
        )
        assertFalse(
            ZenRulePolicyMath.isDeviceEffectsCapable(
                apiLevel = 35,
                hasNoArgBuilderConstructor = true,
                hasRuleDeviceEffectsSetter = false
            )
        )
        // Pre-API 35 always unsupported
        assertFalse(
            ZenRulePolicyMath.isDeviceEffectsCapable(
                apiLevel = 34,
                hasNoArgBuilderConstructor = true,
                hasRuleDeviceEffectsSetter = true
            )
        )
    }

    @Test
    fun resolveFallbackEffectsClearsUnsupportedEffectsAndPreservesSafetyInvariants() {
        val requested = ZenEffectSpec(
            grayscale = true,
            dimWallpaper = true,
            nightMode = true,
            suppressAmbientDisplay = true,
            allowAlarms = false,
            allowEmergency = false
        )

        val unsupportedFallback = ZenRulePolicyMath.resolveFallbackEffects(
            spec = requested,
            deviceEffectsSupported = false
        )
        assertTrue(unsupportedFallback.grayscale)
        assertFalse(unsupportedFallback.dimWallpaper)
        assertFalse(unsupportedFallback.nightMode)
        assertFalse(unsupportedFallback.suppressAmbientDisplay)
        assertTrue(unsupportedFallback.allowAlarms)
        assertTrue(unsupportedFallback.allowEmergency)

        val supported = ZenRulePolicyMath.resolveFallbackEffects(
            spec = requested,
            deviceEffectsSupported = true
        )
        assertTrue(supported.grayscale)
        assertTrue(supported.dimWallpaper)
        assertTrue(supported.nightMode)
        assertTrue(supported.suppressAmbientDisplay)
        assertTrue(supported.allowAlarms)
        assertTrue(supported.allowEmergency)
    }
}
