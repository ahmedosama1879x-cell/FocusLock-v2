package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import com.focuslock.app.domain.UrlBlocklistMath
import com.focuslock.app.domain.shield.ChromeRestrictionsComposer
import com.focuslock.app.domain.shield.ShieldUnionGuard

data class BrowserSearchPosture(
    val policiesLocked: Boolean = false,
    val sitesLocked: Boolean = false,
    val searchLocked: Boolean = false,
    val permanentBlocksEnabled: Boolean = false,
    val adultGameHubsEnabled: Boolean = false,
    val permanentDomains: List<String> = emptyList(),
    val activeQuickBlocks: Map<String, Long> = emptyMap(),
    val isCoreTimerArmed: Boolean = false
) {
    val activeSiteRuleCount: Int
        get() {
            val permanentCount = if (permanentBlocksEnabled) {
                permanentDomains.size + if (adultGameHubsEnabled) UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size else 0
            } else 0
            return permanentCount + activeQuickBlocks.size
        }
}

/**
 * Single coordinator for the M20.3b Browser & Search Puzzle:
 * - Piece 1: Chrome Policies Lock (`LOCK_KEY_CHROME_POLICIES`)
 * - Piece 2: Website Blocks Lock (`LOCK_KEY_WEBSITE_BLOCKS`: Permanent + Site QuickBlock)
 * - Piece 3: Explicit Search Block (`LOCK_KEY_EXPLICIT_SEARCH`)
 *
 * Uses [ChromeRestrictionsComposer] so modifying any piece never clobbers sibling pieces.
 */
object BrowserSearchPuzzleManager {
    private const val TAG = "FocusLockBrowserPuzzle"
    private val applyLock = Any()

    fun getPosture(context: Context, nowMs: Long = System.currentTimeMillis()): BrowserSearchPosture {
        val c = context.applicationContext
        val policiesLocked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            c, CooldownManager.LOCK_KEY_CHROME_POLICIES
        )
        val sitesCardLocked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            c, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS
        )
        val searchLocked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            c, CooldownManager.LOCK_KEY_EXPLICIT_SEARCH
        )
        val permanentEnabled = WatchdogPreferences.isWebsiteBlocksPermanentEnabledDirectBoot(c)
        val hubsEnabled = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(c)
        val customDomains = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(c)
        val quickBlocks = SiteQuickBlockStore.readActive(c, nowMs)
        val sitesLocked = sitesCardLocked || quickBlocks.isNotEmpty()
        return BrowserSearchPosture(
            policiesLocked = policiesLocked,
            sitesLocked = sitesLocked,
            searchLocked = searchLocked,
            permanentBlocksEnabled = permanentEnabled,
            adultGameHubsEnabled = hubsEnabled,
            permanentDomains = customDomains,
            activeQuickBlocks = quickBlocks,
            isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(c)
        )
    }

    /** Re-composes and applies Chrome's managed restrictions Bundle without clobbering sibling pieces. */
    fun applyChromeRestrictions(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(c)) return "FocusLock is not Device Owner." to true
        val dpm = c.getSystemService(DevicePolicyManager::class.java)
            ?: return "DevicePolicyManager unavailable." to true
        val admin = AppSuspensionManager.getAdminComponent(c)
        val policiesArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            c, CooldownManager.LOCK_KEY_CHROME_POLICIES
        )
        val permanentEnabled = WatchdogPreferences.isWebsiteBlocksPermanentEnabledDirectBoot(c)
        val hubsEnabled = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(c)
        val permanentDomains = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(c)
        val activeQuickBlocks = SiteQuickBlockStore.readActive(c, nowMs)

        val composed = ChromeRestrictionsComposer.compose(
            ChromeRestrictionsComposer.Input(
                chromePoliciesArmed = policiesArmed,
                permanentBlocksEnabled = permanentEnabled,
                adultGameHubsEnabled = hubsEnabled,
                permanentDomains = permanentDomains,
                quickBlockEntries = activeQuickBlocks,
                nowMs = nowMs
            )
        )
        clearAppsControlIfSafe(c, dpm, admin)
        return pushChromeBundle(c, dpm, admin, composed)
    }

    fun setPermanentBlocksEnabled(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        val current = WatchdogPreferences.isWebsiteBlocksPermanentEnabledDirectBoot(c)
        val locked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
        val core = WatchdogPreferences.isCoreTimerArmedDirectBoot(c)
        if (ShieldCardLockMath.evaluateToggle(current, enabled, locked, core, forceEmergencyClear) ==
            ShieldMutationDecision.REJECT_LOCKED
        ) {
            return "Permanent Website Blocks locked (${ShieldCardLockMath.lockReasonLabel(locked, core)})." to true
        }
        WatchdogPreferences.setWebsiteBlocksPermanentEnabledDirectBoot(c, enabled)
        if (!enabled && forceEmergencyClear) {
            WatchdogPreferences.setAdultGameHubsEnabledDirectBoot(c, false)
        }
        val (_, isErr) = applyChromeRestrictions(c)
        if (isErr) return "Failed updating Chrome URLBlocklist." to true
        val label = if (enabled) "Permanent Website Blocks enabled." else "Permanent Website Blocks disabled."
        return label to false
    }

    fun setAdultGameHubsPreset(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        val current = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(c)
        val locked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
        val core = WatchdogPreferences.isCoreTimerArmedDirectBoot(c)
        if (ShieldCardLockMath.evaluateToggle(current, enabled, locked, core, forceEmergencyClear) ==
            ShieldMutationDecision.REJECT_LOCKED
        ) {
            return "Adult-Game Hubs preset is locked (${ShieldCardLockMath.lockReasonLabel(locked, core)})." to true
        }
        WatchdogPreferences.setAdultGameHubsEnabledDirectBoot(c, enabled)
        if (enabled) WatchdogPreferences.setWebsiteBlocksPermanentEnabledDirectBoot(c, true)
        val (_, isErr) = applyChromeRestrictions(c)
        if (isErr) return "Failed pushing Adult-Game Hubs to Chrome." to true
        val msg = if (enabled) {
            "Adult-Game Hubs ON (${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} domains)."
        } else {
            "Adult-Game Hubs OFF."
        }
        return msg to false
    }

    fun addPermanentDomain(context: Context, rawEntry: String): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        val check = UrlBlocklistMath.normalizeAndValidateEntry(rawEntry)
        val normalized = check.normalized
            ?: return (check.errorMessage ?: "Invalid domain or URL pattern.") to true
        val existing = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(c)
        if (existing.any { it.equals(normalized, ignoreCase = true) }) {
            return "'$normalized' is already blocked." to true
        }
        if (existing.size >= UrlBlocklistMath.DEFAULT_MAX_ENTRIES) {
            return "Permanent domain limit reached (${UrlBlocklistMath.DEFAULT_MAX_ENTRIES})." to true
        }
        WatchdogPreferences.setCustomUrlBlocklistDirectBoot(c, existing + normalized)
        WatchdogPreferences.setWebsiteBlocksPermanentEnabledDirectBoot(c, true)
        val (_, isErr) = applyChromeRestrictions(c)
        if (isErr) return "Failed pushing '$normalized' to Chrome." to true
        return "Blocked '$normalized' permanently." to false
    }

    fun removePermanentDomain(
        context: Context,
        entry: String,
        forceEmergencyClear: Boolean = false
    ): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        val locked = WatchdogPreferences.isShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS)
        val core = WatchdogPreferences.isCoreTimerArmedDirectBoot(c)
        if (!ShieldCardLockMath.canRemoveUrlRule(locked, core, forceEmergencyClear)) {
            return "Removals are locked (${ShieldCardLockMath.lockReasonLabel(locked, core)})." to true
        }
        val existing = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(c)
        val next = existing.filterNot { it.equals(entry.trim(), ignoreCase = true) }
        WatchdogPreferences.setCustomUrlBlocklistDirectBoot(c, next)
        val (_, isErr) = applyChromeRestrictions(c)
        if (isErr) return "Failed updating Chrome URLBlocklist." to true
        return "Removed '${entry.trim()}'." to false
    }

    fun addOrExtendSiteQuickBlock(
        context: Context,
        rawInput: String,
        addedDurationMs: Long
    ): Pair<String, Boolean> = synchronized(applyLock) {
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        val update = SiteQuickBlockStore.addOrExtend(c, rawInput, addedDurationMs, now)
        if (!update.success || update.normalizedDomain == null) {
            return (update.errorMessage ?: "Invalid website or duration.") to true
        }
        val (_, isErr) = applyChromeRestrictions(c, now)
        if (isErr) return "Saved timer, but Chrome apply failed." to true
        CooldownManager.notifyLockStateChanged()
        val durLabel = CooldownManager.formatDurationShort(addedDurationMs)
        return "QuickBlocked ${update.normalizedDomain} (+$durLabel)." to false
    }

    fun onSiteQuickBlockExpireAlarm(context: Context) {
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        SiteQuickBlockStore.pruneExpiredAndSyncAlarm(c, now)
        applyChromeRestrictions(c, now)
        CooldownManager.notifyLockStateChanged()
    }

    fun reconcile(context: Context) {
        val c = context.applicationContext
        val now = System.currentTimeMillis()
        val pruned = SiteQuickBlockStore.pruneExpiredAndSyncAlarm(c, now)
        ContentShieldManager.refreshArmedCache(c)
        val p = getPosture(c, now)
        if (pruned || p.policiesLocked || p.permanentBlocksEnabled || p.activeQuickBlocks.isNotEmpty()) {
            applyChromeRestrictions(c, now)
        }
    }

    fun emergencyClearAll(context: Context) = synchronized(applyLock) {
        val c = context.applicationContext
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_CHROME_POLICIES, false)
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_WEBSITE_BLOCKS, false)
        WatchdogPreferences.setShieldCardLockArmedDirectBoot(c, CooldownManager.LOCK_KEY_EXPLICIT_SEARCH, false)
        WatchdogPreferences.setWebsiteBlocksPermanentEnabledDirectBoot(c, false)
        WatchdogPreferences.setAdultGameHubsEnabledDirectBoot(c, false)
        WatchdogPreferences.setCustomUrlBlocklistDirectBoot(c, emptyList())
        SiteQuickBlockStore.clearAll(c)
        ContentShieldManager.clearCaptiveLeaseForEmergency(c)
        ContentShieldManager.refreshArmedCache(c)
        applyChromeRestrictions(c)
        CooldownManager.notifyLockStateChanged()
    }

    private fun pushChromeBundle(
        c: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        composed: ChromeRestrictionsComposer.ComposedRestrictions
    ): Pair<String, Boolean> {
        return runCatching {
            val current = dpm.getApplicationRestrictions(admin, ChromeRestrictionsComposer.CHROME_PACKAGE)
            val next = Bundle(current ?: Bundle())
            for (k in ChromeRestrictionsComposer.MANAGED_POLICY_KEYS) next.remove(k)
            for (k in ChromeRestrictionsComposer.FORBIDDEN_KEYS) next.remove(k)
            next.remove(ChromeRestrictionsComposer.KEY_URL_BLOCKLIST)
            for ((k, v) in composed.policies) {
                when (v) {
                    is Boolean -> next.putBoolean(k, v)
                    is Int -> next.putInt(k, v)
                    else -> next.putString(k, v.toString())
                }
            }
            dpm.setApplicationRestrictions(admin, ChromeRestrictionsComposer.CHROME_PACKAGE, next)
            syncChromeUserControlProtection(c, dpm, admin, protect = composed.hasAnyRestrictions)
            val count = composed.urlBlocklistEntries.size
            val msg = if (composed.hasAnyRestrictions) {
                "Chrome updated (${composed.policies.size} policies, $count blocked URLs)."
            } else {
                "Chrome policies & URLBlocklist cleared."
            }
            msg to false
        }.getOrElse { err ->
            Log.w(TAG, "applyChromeRestrictions failed", err)
            "Chrome restrictions update failed: ${err.localizedMessage ?: err.javaClass.simpleName}" to true
        }
    }

    private fun syncChromeUserControlProtection(
        c: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        protect: Boolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val legacyChromeLock = WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(c) ||
            WatchdogPreferences.isBrowserLockEnabledDirectBoot(c)
        val shouldProtect = protect || legacyChromeLock
        runCatching {
            val current = dpm.getUserControlDisabledPackages(admin).orEmpty()
            val updated = LinkedHashSet<String>(current)
            updated.add(c.packageName)
            if (shouldProtect) updated.add(ChromeRestrictionsComposer.CHROME_PACKAGE)
            else updated.remove(ChromeRestrictionsComposer.CHROME_PACKAGE)
            if (updated != current.toSet()) {
                dpm.setUserControlDisabledPackages(admin, updated.toList())
            }
        }.onFailure { Log.w(TAG, "Chrome user-control union sync failed", it) }
    }

    private fun clearAppsControlIfSafe(c: Context, dpm: DevicePolicyManager, admin: ComponentName) {
        val appsLock = WatchdogPreferences.isAppsControlLockEnabledDirectBoot(c)
        if (!ShieldUnionGuard.canClearAppsControl(appsLock)) return
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL) }
    }
}
