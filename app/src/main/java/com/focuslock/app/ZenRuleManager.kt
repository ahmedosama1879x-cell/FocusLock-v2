package com.focuslock.app

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.service.notification.ZenDeviceEffects
import android.service.notification.ZenPolicy
import android.util.Log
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
    ILLEGAL_ARGUMENT
}

data class ZenRuleOperationResult(
    val success: Boolean,
    val status: ZenRuleStatus,
    val ruleId: String?,
    val isActive: Boolean,
    val evaluation: ZenEvaluationResult?,
    val message: String
)

/**
 * Direct-Boot-safe Android 15 (API 35) Zen & Grayscale rule manager.
 *
 * Delegates schedule evaluation, effect union, and safety normalization (`allowAlarms = true`,
 * `allowEmergency = true`) strictly to [ZenRulePolicyMath], and guards all API 35
 * [AutomaticZenRule] / [ZenDeviceEffects] calls by `Build.VERSION.SDK_INT >= 35` and
 * [NotificationManager.isNotificationPolicyAccessGranted].
 */
object ZenRuleManager {

    const val TAG = "FocusLockZenRule"

    private const val RULE_NAME = "FocusLock Zen Shield"
    private const val CONDITION_URI_STRING = "condition://com.focuslock.app/zen/focus_shield"
    private const val DE_PREFS_NAME = "focuslock_zen_rule_de"
    private const val DE_KEY_RULE_ID = "managed_zen_rule_id_v1"

    private val managerLock = Any()

    fun isApiSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    fun hasNotificationPolicyAccess(context: Context): Boolean {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return false
        return try {
            nm.isNotificationPolicyAccessGranted
        } catch (e: SecurityException) {
            Log.w(TAG, "isNotificationPolicyAccessGranted threw SecurityException", e)
            false
        }
    }

    fun getManagedRuleId(context: Context): String? = synchronized(managerLock) {
        readRuleIdLocked(context.applicationContext)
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
        val safeEffects = ZenRulePolicyMath.normalizeEffects(evaluation.effectiveEffects)
        val safeEvaluation = evaluation.copy(effectiveEffects = safeEffects)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return failureResult(
                status = ZenRuleStatus.UNSUPPORTED_API,
                message = "ZenDeviceEffects and managed AutomaticZenRule require Android 15 (API 35)+.",
                evaluation = safeEvaluation
            )
        }

        val nm = appContext.getSystemService(NotificationManager::class.java)
            ?: return failureResult(ZenRuleStatus.SERVICE_UNAVAILABLE, "NotificationManager unavailable.", safeEvaluation)

        if (!isPolicyAccessGrantedSafe(nm)) {
            Log.w(TAG, "applyEvaluation: Notification Policy access not granted")
            return failureResult(
                status = ZenRuleStatus.PERMISSION_REQUIRED,
                message = "Do Not Disturb access (Notification Policy) is required to apply Zen rules.",
                evaluation = safeEvaluation
            )
        }

        synchronized(managerLock) {
            return try {
                val conditionUri = Uri.parse(CONDITION_URI_STRING)
                val rule = buildApi35Rule(safeEvaluation, safeEffects, conditionUri)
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
                    "FocusLock Zen active (${safeEvaluation.activeWindowIds.size} window(s))"
                } else {
                    "FocusLock Zen idle"
                }
                nm.setAutomaticZenRuleState(ruleId, Condition(conditionUri, summary, conditionState))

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
            }
        }
    }

    /**
     * Deactivates and removes FocusLock's managed API 35 [AutomaticZenRule].
     */
    fun clearManagedRule(context: Context): ZenRuleOperationResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return failureResult(ZenRuleStatus.UNSUPPORTED_API, "Managed AutomaticZenRule requires Android 15 (API 35)+.")
        }
        val nm = appContext.getSystemService(NotificationManager::class.java)
            ?: return failureResult(ZenRuleStatus.SERVICE_UNAVAILABLE, "NotificationManager unavailable.")
        if (!isPolicyAccessGrantedSafe(nm)) {
            return failureResult(ZenRuleStatus.PERMISSION_REQUIRED, "Do Not Disturb access is required to clear Zen rule.")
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
                ZenRuleOperationResult(
                    success = true,
                    status = ZenRuleStatus.CLEARED,
                    ruleId = existingId,
                    isActive = false,
                    evaluation = null,
                    message = if (existingId != null) "Managed Zen rule removed." else "No managed Zen rule to remove."
                )
            } catch (e: SecurityException) {
                Log.e(TAG, "clearManagedRule threw SecurityException", e)
                failureResult(ZenRuleStatus.SECURITY_ERROR, e.message ?: "SecurityException clearing Zen rule.")
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "clearManagedRule threw IllegalArgumentException", e)
                failureResult(ZenRuleStatus.ILLEGAL_ARGUMENT, e.message ?: "IllegalArgumentException clearing Zen rule.")
            }
        }
    }

    private fun buildApi35Rule(
        evaluation: ZenEvaluationResult,
        effects: ZenEffectSpec,
        conditionUri: Uri
    ): AutomaticZenRule {
        val normalized = ZenRulePolicyMath.normalizeEffects(effects)
        val deviceEffects = ZenDeviceEffects.Builder()
            .setShouldDisplayGrayscale(evaluation.isActive && normalized.grayscale)
            .setShouldDimWallpaper(evaluation.isActive && normalized.dimWallpaper)
            .setShouldUseNightMode(evaluation.isActive && normalized.nightMode)
            .setShouldSuppressAmbientDisplay(evaluation.isActive && normalized.suppressAmbientDisplay)
            .build()

        val interruptionFilter = mapInterruptionFilter(evaluation.isActive, evaluation.effectiveInterruptionTier)
        val zenPolicy = buildZenPolicy(evaluation.isActive, evaluation.effectiveInterruptionTier, normalized)
        val triggerDesc = if (evaluation.isActive) {
            "Active FocusLock Zen schedule"
        } else {
            "Scheduled by FocusLock"
        }

        return AutomaticZenRule.Builder(RULE_NAME, conditionUri)
            .setType(AutomaticZenRule.TYPE_MANAGED)
            .setInterruptionFilter(interruptionFilter)
            .setZenPolicy(zenPolicy)
            .setDeviceEffects(deviceEffects)
            .setEnabled(true)
            .setTriggerDescription(triggerDesc)
            .setManualInvocationAllowed(false)
            .build()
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
