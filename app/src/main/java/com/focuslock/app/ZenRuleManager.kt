package com.focuslock.app

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.Condition
import android.service.notification.ZenDeviceEffects
import android.service.notification.ZenPolicy
import android.util.Log
import com.focuslock.app.domain.CoreTimerToggleDecision
import com.focuslock.app.domain.ResetTimerMath
import com.focuslock.app.domain.ZenEffectSpec
import com.focuslock.app.domain.ZenEvaluationResult
import com.focuslock.app.domain.ZenInterruptionTier
import com.focuslock.app.domain.ZenRulePolicyMath
import com.focuslock.app.domain.ZenWindowSpec
import java.time.DayOfWeek
import java.time.ZonedDateTime

enum class ZenRuleStatus {
    APPLIED,
    CLEARED,
    UNSUPPORTED_API,
    PERMISSION_REQUIRED,
    SERVICE_UNAVAILABLE,
    UPDATE_FAILED,
    SECURITY_ERROR,
    ILLEGAL_ARGUMENT,
    CORE_TIMER_LOCKED,
    UNEXPECTED_ERROR
}

data class ZenRuleOperationResult(
    val success: Boolean,
    val status: ZenRuleStatus,
    val ruleId: String?,
    val isActive: Boolean,
    val evaluation: ZenEvaluationResult?,
    val message: String
)

data class GrayscaleOperationResult(
    val success: Boolean,
    val isEnabled: Boolean,
    val message: String,
    val missingWriteSecureSettings: Boolean = false
)

/**
 * Direct-Boot-safe Zen DND (API 29+ standard AutomaticZenRule + guarded API 35 ZenDeviceEffects)
 * and Samsung Colour Correction Grayscale manager.
 *
 * - Delegates schedule evaluation, effect union, and safety normalization (`allowAlarms = true`,
 *   `allowEmergency = true`) strictly to [ZenRulePolicyMath].
 * - Drives Grayscale directly via `Settings.Secure` (`accessibility_display_daltonizer = 0`,
 *   `accessibility_display_daltonizer_enabled = 1/0`) matching Samsung One UI Colour correction.
 * - Guards `ZenDeviceEffects.Builder()` via reflection + `LinkageError` fallback so Samsung One UI 7
 *   devices without the stock no-arg `ZenDeviceEffects$Builder` constructor never crash.
 * - Enforces upward-only Core-Timer lock gating via [ResetTimerMath.evaluateCoreTimerLockedToggle].
 */
object ZenRuleManager {

    const val TAG = "FocusLockZenRule"

    const val SECURE_KEY_DALTONIZER = "accessibility_display_daltonizer"
    const val SECURE_KEY_DALTONIZER_ENABLED = "accessibility_display_daltonizer_enabled"
    const val DALTONIZER_MODE_GRAYSCALE = 0

    const val DND_ACCESS_NEEDED_MESSAGE =
        "DND policy access needed (manifest slice pending) — Greyscale works independently"

    private const val RULE_NAME = "FocusLock Zen Shield"
    private const val CONDITION_URI_STRING = "condition://com.focuslock.app/zen/focus_shield"
    private const val DE_PREFS_NAME = "focuslock_zen_rule_de"
    private const val DE_KEY_RULE_ID = "managed_zen_rule_id_v1"

    private val managerLock = Any()

    @Volatile
    private var cachedZenDeviceEffectsSupported: Boolean? = null

    fun isApiSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun isZenDeviceEffectsSupported(): Boolean {
        cachedZenDeviceEffectsSupported?.let { return it }
        val apiLevel = Build.VERSION.SDK_INT
        var hasNoArgBuilder = false
        var hasRuleSetter = false
        if (apiLevel >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                val effectsClass = Class.forName("android.service.notification.ZenDeviceEffects")
                val builderClass = Class.forName("android.service.notification.ZenDeviceEffects\$Builder")
                builderClass.getDeclaredConstructor()
                hasNoArgBuilder = true
                AutomaticZenRule::class.java.getMethod("setDeviceEffects", effectsClass)
                hasRuleSetter = true
            } catch (_: LinkageError) {
                hasNoArgBuilder = false
                hasRuleSetter = false
            } catch (_: Throwable) {
                hasNoArgBuilder = false
                hasRuleSetter = false
            }
        }
        val supported = ZenRulePolicyMath.isDeviceEffectsCapable(
            apiLevel = apiLevel,
            hasNoArgBuilderConstructor = hasNoArgBuilder,
            hasRuleDeviceEffectsSetter = hasRuleSetter
        )
        cachedZenDeviceEffectsSupported = supported
        return supported
    }

    fun hasNotificationPolicyAccess(context: Context): Boolean {
        return try {
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return false
            nm.isNotificationPolicyAccessGranted
        } catch (e: SecurityException) {
            Log.w(TAG, "isNotificationPolicyAccessGranted threw SecurityException", e)
            false
        } catch (t: Throwable) {
            Log.w(TAG, "isNotificationPolicyAccessGranted threw unexpected error", t)
            false
        }
    }

    fun getManagedRuleId(context: Context): String? = synchronized(managerLock) {
        readRuleIdLocked(context.applicationContext)
    }

    fun isZenActive(context: Context): Boolean {
        val appContext = context.applicationContext
        return WatchdogPreferences.isZenShieldEnabledDirectBoot(appContext) || getManagedRuleId(appContext) != null
    }

    fun isGrayscaleObservedOn(context: Context): Boolean {
        return runCatching {
            val cr = context.applicationContext.contentResolver
            val enabled = Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 0) == 1
            val mode = Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER, -1) == DALTONIZER_MODE_GRAYSCALE
            enabled && mode
        }.getOrDefault(false)
    }

    /**
     * Toggles Samsung One UI Colour Correction Grayscale directly via `Settings.Secure`,
     * verifying readback and enforcing Monotonic Core Timer upward-only lock gating.
     */
    fun setGrayscaleEnabled(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): GrayscaleOperationResult {
        val appContext = context.applicationContext
        synchronized(managerLock) {
            val currentlyEnabled = WatchdogPreferences.isGrayscaleEnabledDirectBoot(appContext) ||
                isGrayscaleObservedOn(appContext)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val decision = ResetTimerMath.evaluateCoreTimerLockedToggle(
                currentlyEnabled = currentlyEnabled,
                requestedEnabled = enabled,
                coreTimerArmed = coreTimerArmed,
                forceEmergencyClear = forceEmergencyClear
            )
            if (decision == CoreTimerToggleDecision.REJECT_CORE_TIMER_LOCKED) {
                return GrayscaleOperationResult(
                    success = false,
                    isEnabled = true,
                    message = "Grayscale is LOCKED ON until the Monotonic Core Timer expires."
                )
            }

            return try {
                val cr = appContext.contentResolver
                if (enabled) {
                    Settings.Secure.putInt(cr, SECURE_KEY_DALTONIZER, DALTONIZER_MODE_GRAYSCALE)
                    Settings.Secure.putInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 1)
                    val verifiedEnabled = Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 0) == 1
                    val verifiedMode = Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER, -1) == DALTONIZER_MODE_GRAYSCALE
                    if (!verifiedEnabled || !verifiedMode) {
                        return GrayscaleOperationResult(
                            success = false,
                            isEnabled = isGrayscaleObservedOn(appContext),
                            message = "Greyscale readback failed (enabled=$verifiedEnabled, modeOk=$verifiedMode)."
                        )
                    }
                    WatchdogPreferences.setGrayscaleEnabledDirectBoot(appContext, true)
                    GrayscaleOperationResult(
                        success = true,
                        isEnabled = true,
                        message = if (coreTimerArmed) {
                            "Greyscale ON (LOCKED ON until Core Timer expires)."
                        } else {
                            "Greyscale ON via Colour correction."
                        }
                    )
                } else {
                    Settings.Secure.putInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 0)
                    WatchdogPreferences.setGrayscaleEnabledDirectBoot(appContext, false)
                    val observedOff = Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 0) == 0
                    GrayscaleOperationResult(
                        success = observedOff,
                        isEnabled = !observedOff,
                        message = if (observedOff) {
                            "Greyscale OFF."
                        } else {
                            "Greyscale disable did not verify."
                        }
                    )
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "setGrayscaleEnabled($enabled) missing WRITE_SECURE_SETTINGS", e)
                if (!enabled && forceEmergencyClear) {
                    WatchdogPreferences.setGrayscaleEnabledDirectBoot(appContext, false)
                }
                GrayscaleOperationResult(
                    success = false,
                    isEnabled = isGrayscaleObservedOn(appContext),
                    message = "WRITE_SECURE_SETTINGS required: adb shell pm grant ${appContext.packageName} android.permission.WRITE_SECURE_SETTINGS",
                    missingWriteSecureSettings = true
                )
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "setGrayscaleEnabled($enabled) threw IllegalArgumentException", e)
                GrayscaleOperationResult(
                    success = false,
                    isEnabled = isGrayscaleObservedOn(appContext),
                    message = e.localizedMessage ?: "Invalid Colour correction setting."
                )
            } catch (t: Throwable) {
                Log.e(TAG, "setGrayscaleEnabled($enabled) threw unexpected error", t)
                GrayscaleOperationResult(
                    success = false,
                    isEnabled = isGrayscaleObservedOn(appContext),
                    message = "Greyscale failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
                )
            }
        }
    }

    /**
     * Re-asserts Colour Correction Grayscale (`accessibility_display_daltonizer = 0`,
     * `accessibility_display_daltonizer_enabled = 1`) whenever Grayscale is desired ON
     * and the Monotonic Core Timer is armed.
     */
    fun reconcileGrayscaleIfLocked(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!WatchdogPreferences.isGrayscaleEnabledDirectBoot(appContext)) return false
        if (!WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)) return false
        return runCatching {
            val cr = appContext.contentResolver
            Settings.Secure.putInt(cr, SECURE_KEY_DALTONIZER, DALTONIZER_MODE_GRAYSCALE)
            Settings.Secure.putInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 1)
            Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER_ENABLED, 0) == 1 &&
                Settings.Secure.getInt(cr, SECURE_KEY_DALTONIZER, -1) == DALTONIZER_MODE_GRAYSCALE
        }.onFailure { err ->
            Log.w(TAG, "reconcileGrayscaleIfLocked failed", err)
        }.getOrDefault(false)
    }

    /**
     * Evaluates [windows] at [now] via [ZenRulePolicyMath.evaluate] and syncs FocusLock's
     * managed API 35 [AutomaticZenRule] + [ZenDeviceEffects].
     */
    fun syncSchedule(
        context: Context,
        windows: List<ZenWindowSpec>,
        now: ZonedDateTime = ZonedDateTime.now()
    ): ZenRuleOperationResult {
        val nowMinuteOfDay = now.hour * 60 + now.minute
        return syncScheduleAt(context, windows, now.dayOfWeek, nowMinuteOfDay)
    }

    fun syncScheduleAt(
        context: Context,
        windows: List<ZenWindowSpec>,
        dayOfWeek: DayOfWeek,
        nowMinuteOfDay: Int
    ): ZenRuleOperationResult {
        val evaluation = try {
            ZenRulePolicyMath.evaluate(windows, dayOfWeek, nowMinuteOfDay)
        } catch (e: IllegalArgumentException) {
            return failureResult(ZenRuleStatus.ILLEGAL_ARGUMENT, e.message ?: "Invalid schedule time.")
        }
        return applyEvaluation(context, evaluation)
    }

    /**
     * Applies a precomputed [ZenEvaluationResult] to FocusLock's managed API 35 [AutomaticZenRule]
     * with normalized [ZenDeviceEffects] (`allowAlarms = true`, `allowEmergency = true`).
     */
    fun applyEvaluation(
        context: Context,
        evaluation: ZenEvaluationResult
    ): ZenRuleOperationResult {
        val appContext = context.applicationContext
        val normalizedEffects = ZenRulePolicyMath.normalizeEffects(evaluation.effectiveEffects)
        val baseEvaluation = evaluation.copy(effectiveEffects = normalizedEffects)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return failureResult(
                status = ZenRuleStatus.UNSUPPORTED_API,
                message = "Managed AutomaticZenRule requires Android 10 (API 29)+.",
                evaluation = baseEvaluation
            )
        }

        val nm = runCatching { appContext.getSystemService(NotificationManager::class.java) }.getOrNull()
            ?: return failureResult(ZenRuleStatus.SERVICE_UNAVAILABLE, "NotificationManager unavailable.", baseEvaluation)

        if (!isPolicyAccessGrantedSafe(nm)) {
            Log.w(TAG, "applyEvaluation: Notification Policy access not granted")
            return failureResult(
                status = ZenRuleStatus.PERMISSION_REQUIRED,
                message = DND_ACCESS_NEEDED_MESSAGE,
                evaluation = baseEvaluation
            )
        }

        val safeEffects = ZenRulePolicyMath.resolveFallbackEffects(
            spec = normalizedEffects,
            deviceEffectsSupported = isZenDeviceEffectsSupported()
        )
        val safeEvaluation = evaluation.copy(effectiveEffects = safeEffects)

        synchronized(managerLock) {
            return try {
                val conditionUri = Uri.parse(CONDITION_URI_STRING)
                val rule = buildStandardZenRule(appContext, safeEvaluation, safeEffects, conditionUri)
                val existingId = resolveExistingRuleIdLocked(appContext, nm, conditionUri)
                val ruleId = if (existingId != null) {
                    val updated = nm.updateAutomaticZenRule(existingId, rule)
                    if (!updated) {
                        return failureResult(
                            status = ZenRuleStatus.UPDATE_FAILED,
                            message = "NotificationManager.updateAutomaticZenRule returned false.",
                            ruleId = existingId,
                            evaluation = safeEvaluation
                        )
                    }
                    existingId
                } else {
                    val createdId = nm.addAutomaticZenRule(rule)
                    if (createdId.isNullOrBlank()) {
                        return failureResult(
                            status = ZenRuleStatus.UPDATE_FAILED,
                            message = "NotificationManager.addAutomaticZenRule returned null.",
                            evaluation = safeEvaluation
                        )
                    }
                    writeRuleIdLocked(appContext, createdId)
                    createdId
                }

                val conditionState = if (safeEvaluation.isActive) Condition.STATE_TRUE else Condition.STATE_FALSE
                val summary = if (safeEvaluation.isActive) {
                    "FocusLock Zen active (alarms allowed)"
                } else {
                    "FocusLock Zen idle"
                }
                nm.setAutomaticZenRuleState(ruleId, Condition(conditionUri, summary, conditionState))
                WatchdogPreferences.setZenShieldEnabledDirectBoot(appContext, safeEvaluation.isActive)

                ZenRuleOperationResult(
                    success = true,
                    status = ZenRuleStatus.APPLIED,
                    ruleId = ruleId,
                    isActive = safeEvaluation.isActive,
                    evaluation = safeEvaluation,
                    message = summary
                )
            } catch (e: SecurityException) {
                Log.e(TAG, "applyEvaluation threw SecurityException", e)
                failureResult(ZenRuleStatus.SECURITY_ERROR, e.message ?: "SecurityException updating Zen rule.", evaluation = safeEvaluation)
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "applyEvaluation threw IllegalArgumentException", e)
                failureResult(ZenRuleStatus.ILLEGAL_ARGUMENT, e.message ?: "IllegalArgumentException updating Zen rule.", evaluation = safeEvaluation)
            } catch (t: Throwable) {
                Log.e(TAG, "applyEvaluation threw unexpected error", t)
                failureResult(
                    ZenRuleStatus.UNEXPECTED_ERROR,
                    "Zen sync failed: ${t.localizedMessage ?: t.javaClass.simpleName}",
                    evaluation = safeEvaluation
                )
            }
        }
    }

    /**
     * Deactivates and removes FocusLock's managed [AutomaticZenRule], enforcing
     * Monotonic Core Timer upward-only lock gating unless [forceEmergencyClear] is true.
     */
    fun clearManagedRule(
        context: Context,
        forceEmergencyClear: Boolean = false
    ): ZenRuleOperationResult {
        val appContext = context.applicationContext
        val currentlyEnabled = isZenActive(appContext)
        val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
        val decision = ResetTimerMath.evaluateCoreTimerLockedToggle(
            currentlyEnabled = currentlyEnabled,
            requestedEnabled = false,
            coreTimerArmed = coreTimerArmed,
            forceEmergencyClear = forceEmergencyClear
        )
        if (decision == CoreTimerToggleDecision.REJECT_CORE_TIMER_LOCKED) {
            return failureResult(
                ZenRuleStatus.CORE_TIMER_LOCKED,
                "Zen DND is LOCKED ON until the Monotonic Core Timer expires."
            )
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            WatchdogPreferences.setZenShieldEnabledDirectBoot(appContext, false)
            return failureResult(ZenRuleStatus.UNSUPPORTED_API, "Managed AutomaticZenRule requires Android 10 (API 29)+.")
        }
        val nm = runCatching { appContext.getSystemService(NotificationManager::class.java) }.getOrNull()
            ?: return failureResult(ZenRuleStatus.SERVICE_UNAVAILABLE, "NotificationManager unavailable.")
        if (!isPolicyAccessGrantedSafe(nm)) {
            if (forceEmergencyClear) {
                synchronized(managerLock) { writeRuleIdLocked(appContext, null) }
                WatchdogPreferences.setZenShieldEnabledDirectBoot(appContext, false)
            }
            return failureResult(
                ZenRuleStatus.PERMISSION_REQUIRED,
                DND_ACCESS_NEEDED_MESSAGE
            )
        }

        synchronized(managerLock) {
            return try {
                val conditionUri = Uri.parse(CONDITION_URI_STRING)
                val existingId = resolveExistingRuleIdLocked(appContext, nm, conditionUri)
                if (existingId != null) {
                    nm.setAutomaticZenRuleState(
                        existingId,
                        Condition(conditionUri, "FocusLock Zen cleared", Condition.STATE_FALSE)
                    )
                    nm.removeAutomaticZenRule(existingId)
                }
                writeRuleIdLocked(appContext, null)
                WatchdogPreferences.setZenShieldEnabledDirectBoot(appContext, false)
                ZenRuleOperationResult(
                    success = true,
                    status = ZenRuleStatus.CLEARED,
                    ruleId = existingId,
                    isActive = false,
                    evaluation = null,
                    message = if (existingId != null) "Managed Zen rule cleared." else "Zen shield OFF."
                )
            } catch (e: SecurityException) {
                Log.e(TAG, "clearManagedRule threw SecurityException", e)
                failureResult(ZenRuleStatus.SECURITY_ERROR, e.message ?: "SecurityException clearing Zen rule.")
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "clearManagedRule threw IllegalArgumentException", e)
                failureResult(ZenRuleStatus.ILLEGAL_ARGUMENT, e.message ?: "IllegalArgumentException clearing Zen rule.")
            } catch (t: Throwable) {
                Log.e(TAG, "clearManagedRule threw unexpected error", t)
                failureResult(
                    ZenRuleStatus.UNEXPECTED_ERROR,
                    "Zen clear failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
                )
            }
        }
    }

    private fun buildStandardZenRule(
        appContext: Context,
        evaluation: ZenEvaluationResult,
        effects: ZenEffectSpec,
        conditionUri: Uri
    ): AutomaticZenRule {
        val normalized = ZenRulePolicyMath.normalizeEffects(effects)
        val interruptionFilter = mapInterruptionFilter(evaluation.isActive, evaluation.effectiveInterruptionTier)
        val zenPolicy = buildZenPolicy(evaluation.isActive, evaluation.effectiveInterruptionTier, normalized)
        val configActivity = ComponentName(appContext, MainActivity::class.java)

        val rule = AutomaticZenRule(
            RULE_NAME,
            null,
            configActivity,
            conditionUri,
            zenPolicy,
            interruptionFilter,
            true
        )

        if (isZenDeviceEffectsSupported()) {
            val deviceEffects = tryBuildZenDeviceEffects(evaluation, normalized)
            if (deviceEffects != null) {
                tryAttachZenDeviceEffects(rule, deviceEffects)
            }
        }
        return rule
    }

    private fun tryBuildZenDeviceEffects(
        evaluation: ZenEvaluationResult,
        normalized: ZenEffectSpec
    ): ZenDeviceEffects? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !isZenDeviceEffectsSupported()) {
            return null
        }
        return try {
            ZenDeviceEffects.Builder()
                .setShouldDisplayGrayscale(evaluation.isActive && normalized.grayscale)
                .setShouldDimWallpaper(evaluation.isActive && normalized.dimWallpaper)
                .setShouldUseNightMode(evaluation.isActive && normalized.nightMode)
                .setShouldSuppressAmbientDisplay(evaluation.isActive && normalized.suppressAmbientDisplay)
                .build()
        } catch (_: LinkageError) {
            cachedZenDeviceEffectsSupported = false
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun tryAttachZenDeviceEffects(
        rule: AutomaticZenRule,
        deviceEffects: ZenDeviceEffects
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
        return try {
            rule.deviceEffects = deviceEffects
            true
        } catch (_: LinkageError) {
            cachedZenDeviceEffectsSupported = false
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun mapInterruptionFilter(isActive: Boolean, tier: ZenInterruptionTier): Int {
        if (!isActive) return NotificationManager.INTERRUPTION_FILTER_ALL
        return when (tier) {
            // Preserve alarms & emergency calls even under strictest tier (allowAlarms/allowEmergency invariant).
            ZenInterruptionTier.NONE -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            ZenInterruptionTier.ALARMS_ONLY -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            ZenInterruptionTier.PRIORITY_ONLY -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            ZenInterruptionTier.ALL -> NotificationManager.INTERRUPTION_FILTER_ALL
        }
    }

    private fun buildZenPolicy(
        isActive: Boolean,
        tier: ZenInterruptionTier,
        normalizedEffects: ZenEffectSpec
    ): ZenPolicy {
        val builder = ZenPolicy.Builder()
        if (!isActive || tier == ZenInterruptionTier.ALL) {
            builder.allowAllSounds()
        } else if (tier == ZenInterruptionTier.PRIORITY_ONLY) {
            builder.disallowAllSounds()
                .allowCalls(ZenPolicy.PEOPLE_TYPE_STARRED)
                .allowRepeatCallers(true)
        } else {
            builder.disallowAllSounds()
        }
        // Hard safety invariant from ZenRulePolicyMath.normalizeEffects: never suppress alarms.
        builder.allowAlarms(normalizedEffects.allowAlarms)
        return builder.build()
    }

    private fun resolveExistingRuleIdLocked(
        appContext: Context,
        nm: NotificationManager,
        conditionUri: Uri
    ): String? {
        val storedId = readRuleIdLocked(appContext)
        if (storedId != null && nm.getAutomaticZenRule(storedId) != null) {
            return storedId
        }
        val matched = nm.getAutomaticZenRules().entries.firstOrNull { (_, rule) ->
            rule.conditionId == conditionUri
        }?.key
        if (matched != null) {
            writeRuleIdLocked(appContext, matched)
        }
        return matched
    }

    private fun isPolicyAccessGrantedSafe(nm: NotificationManager): Boolean = try {
        nm.isNotificationPolicyAccessGranted
    } catch (e: SecurityException) {
        Log.w(TAG, "isNotificationPolicyAccessGranted threw SecurityException", e)
        false
    } catch (t: Throwable) {
        Log.w(TAG, "isNotificationPolicyAccessGranted threw unexpected error", t)
        false
    }

    private fun failureResult(
        status: ZenRuleStatus,
        message: String,
        evaluation: ZenEvaluationResult? = null,
        ruleId: String? = null
    ): ZenRuleOperationResult = ZenRuleOperationResult(false, status, ruleId, false, evaluation, message)

    private fun getDeviceProtectedPrefs(appContext: Context): SharedPreferences =
        appContext.createDeviceProtectedStorageContext().getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)

    private fun readRuleIdLocked(appContext: Context): String? =
        getDeviceProtectedPrefs(appContext).getString(DE_KEY_RULE_ID, null)?.trim()?.takeIf { it.isNotEmpty() }

    private fun writeRuleIdLocked(appContext: Context, ruleId: String?): Boolean {
        val editor = getDeviceProtectedPrefs(appContext).edit()
        if (ruleId == null) editor.remove(DE_KEY_RULE_ID) else editor.putString(DE_KEY_RULE_ID, ruleId)
        val ok = editor.commit()
        if (!ok) Log.e(TAG, "Failed to commit managed Zen rule ID to Direct-Boot storage")
        return ok
    }
}
