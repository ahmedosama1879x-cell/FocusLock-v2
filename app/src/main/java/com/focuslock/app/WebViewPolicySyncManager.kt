package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.Immutable

@Immutable
data class WebViewShieldStatus(
    val prefEnabled: Boolean = false,
    val syncedPackageCount: Int = 0,
    val effectiveBlockRuleCount: Int = 0,
    val effectiveAllowRuleCount: Int = 0
) {
    val isArmed: Boolean
        get() = prefEnabled
}

@Immutable
data class WebViewSyncResult(
    val success: Boolean,
    val isArmed: Boolean,
    val syncedCount: Int = 0,
    val errorMessage: String? = null
)

/**
 * M8A Per-Embedder Android System WebView Shield (`webview_shield_lock`).
 *
 * Android System WebView ignores Chrome's ApplicationRestrictions and reads ONLY each
 * embedder app's own managed configuration using the `com.android.browser:` key prefix.
 */
object WebViewPolicySyncManager {

    private const val TAG = "FocusLock"

    private const val WEBVIEW_KEY_PREFIX = "com.android.browser:"
    private const val WEBVIEW_KEY_URL_BLOCKLIST = "com.android.browser:URLBlocklist"
    private const val WEBVIEW_KEY_URL_ALLOWLIST = "com.android.browser:URLAllowlist"
    private const val WEBVIEW_KEY_DOH_MODE = "com.android.browser:DnsOverHttpsMode"

    val WEBVIEW_HARD_DENYLIST: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.phone",
        "com.android.providers.downloads",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.google.android.gms.supervision",
        "com.google.android.partnersetup",
        // Google / Play core
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard",
        "com.google.android.gm",
        "com.google.android.safetycore",
        "com.google.android.contactkeys",
        "com.google.android.tts",
        // Browsers / WebView APKs
        BrowserDnsPolicyManager.CHROME_PACKAGE,
        "com.android.webview",
        "com.google.android.webview",
        // Samsung / System core
        "com.sec.android.app.samsungapps",
        "com.osp.app.signin",
        "com.samsung.android.lool",
        "com.wssyncmldm",
        "com.sec.android.soagent",
        "com.sec.imsservice",
        "com.google.android.ims",
        "com.samsung.android.honeyboard",
        "com.sec.android.app.launcher",
        "com.android.settings",
        "com.google.android.captiveportallogin",
        "com.android.captiveportallogin",
        // Self / Companion default
        "com.focuslock.app",
        "com.focus.launcher"
    )

    private val syncLock = Any()

    internal fun isExcludedFromWebViewSync(pkg: String, selfPkg: String): Boolean {
        return pkg.isBlank() || pkg == selfPkg || WEBVIEW_HARD_DENYLIST.contains(pkg)
    }

    internal fun isChromeOnlyRule(rule: String): Boolean {
        val trimmed = rule.trim()
        return trimmed.startsWith("chrome://", ignoreCase = true) ||
            trimmed.startsWith("chrome:", ignoreCase = true)
    }

    internal fun buildEffectiveWebViewBlocklist(config: ChromePolicyConfig): List<String> {
        val merged = LinkedHashSet<String>(BrowserDnsPolicyManager.MAX_CHROME_URL_RULES.coerceAtMost(256))
        if (config.allowlistOnlyMode) {
            merged.add("*")
            for (schemeRule in BrowserDnsPolicyManager.NON_HTTP_BLOCKED_SCHEMES) {
                if (merged.size >= BrowserDnsPolicyManager.MAX_CHROME_URL_RULES) break
                merged.add(schemeRule)
            }
            return merged.toList()
        }
        for (rule in BrowserDnsPolicyManager.SHARED_ANTI_BYPASS_URL_BLOCKLIST) {
            if (merged.size >= BrowserDnsPolicyManager.MAX_CHROME_URL_RULES) break
            if (!isChromeOnlyRule(rule)) {
                merged.add(rule)
            }
        }
        for (rule in config.urlBlocklist) {
            if (merged.size >= BrowserDnsPolicyManager.MAX_CHROME_URL_RULES) break
            val normalized = BrowserDnsPolicyManager.normalizeChromeBlocklistRule(rule) ?: continue
            if (!isChromeOnlyRule(normalized)) {
                merged.add(normalized)
            }
        }
        return merged.toList()
    }

    internal fun buildEffectiveWebViewAllowlist(config: ChromePolicyConfig): List<String> {
        val out = LinkedHashSet<String>(config.urlAllowlist.size)
        for (rule in config.urlAllowlist) {
            if (out.size >= BrowserDnsPolicyManager.MAX_CHROME_URL_RULES) break
            val normalized = BrowserDnsPolicyManager.normalizeSingleChromeUrlRule(rule) ?: continue
            if (!isChromeOnlyRule(normalized)) {
                out.add(normalized)
            }
        }
        return out.toList()
    }

    fun isWebViewShieldLockedOrCoolingDown(context: Context): Boolean {
        return WatchdogPreferences.isWebViewShieldLockedOrCoolingDownDirectBoot(
            context.applicationContext
        )
    }

    fun getWebViewShieldStatus(context: Context): WebViewShieldStatus {
        val appContext = context.applicationContext
        val prefEnabled = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext)
        val synced = WatchdogPreferences.getWebViewShieldSyncedPackagesDirectBoot(appContext)
        val selfPkg = appContext.packageName
        val cfg = BrowserDnsPolicyManager.loadChromePolicyConfig(appContext)
        val blockCount = buildEffectiveWebViewBlocklist(cfg).size
        val allowCount = buildEffectiveWebViewAllowlist(cfg).size
        return WebViewShieldStatus(
            prefEnabled = prefEnabled,
            syncedPackageCount = synced.count { !isExcludedFromWebViewSync(it, selfPkg) },
            effectiveBlockRuleCount = blockCount,
            effectiveAllowRuleCount = allowCount
        )
    }

    private fun discoverTargetPackages(appContext: Context, pm: PackageManager): Set<String> {
        val selfPkg = appContext.packageName
        val targets = LinkedHashSet<String>()
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())

        for (appInfo in installed) {
            val pkg = appInfo.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (isExcludedFromWebViewSync(pkg, selfPkg)) {
                continue
            }
            if ((appInfo.flags and ApplicationInfo.FLAG_INSTALLED) == 0) continue
            val isUserApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0
            val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isUserApp || isUpdatedSystem) {
                targets.add(pkg)
            }
        }

        return targets
    }

    fun syncWebViewPolicies(context: Context): WebViewSyncResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return WebViewSyncResult(
                success = false,
                isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                errorMessage = "DevicePolicyManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return WebViewSyncResult(
                success = false,
                isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val pm = appContext.packageManager
        val selfPkg = appContext.packageName

        synchronized(syncLock) {
            val config = BrowserDnsPolicyManager.loadChromePolicyConfig(appContext)
            val blocklist = buildEffectiveWebViewBlocklist(config)
            val allowlist = buildEffectiveWebViewAllowlist(config)
            val blocklistJson = BrowserDnsPolicyManager.encodeJsonStringArray(blocklist)
            val allowlistJson = if (allowlist.isNotEmpty()) {
                BrowserDnsPolicyManager.encodeJsonStringArray(allowlist)
            } else {
                null
            }
            val targets = LinkedHashSet<String>(discoverTargetPackages(appContext, pm))
            // Keep previously synced eligible installed apps up to date even if flags changed
            for (prevPkg in WatchdogPreferences.getWebViewShieldSyncedPackagesDirectBoot(appContext)) {
                if (prevPkg != selfPkg && prevPkg != BrowserDnsPolicyManager.CHROME_PACKAGE &&
                    WEBVIEW_HARD_DENYLIST.contains(prevPkg) &&
                    BrowserDnsPolicyManager.isPackageInstalled(pm, prevPkg)
                ) {
                    // Legacy cleanup: strip only our WebView keys (RMW) from now-denylisted hosts (e.g. Play Store)
                    runCatching {
                        val existing = dpm.getApplicationRestrictions(admin, prevPkg)
                        if (existing != null && !existing.isEmpty) {
                            val cleaned = Bundle(existing)
                            val stale = cleaned.keySet().filter { it.startsWith(WEBVIEW_KEY_PREFIX) }
                            if (stale.isNotEmpty()) {
                                stale.forEach { cleaned.remove(it) }
                                dpm.setApplicationRestrictions(admin, prevPkg, cleaned)
                            }
                        }
                    }.onFailure { Log.w(TAG, "WebViewPolicySyncManager: legacy cleanup failed for $prevPkg", it) }
                }
                if (!isExcludedFromWebViewSync(prevPkg, selfPkg) &&
                    BrowserDnsPolicyManager.isPackageInstalled(pm, prevPkg)
                ) {
                    targets.add(prevPkg)
                }
            }

            if (targets.isEmpty()) {
                return WebViewSyncResult(
                    success = false,
                    isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                    errorMessage = "No eligible WebView host apps found on this device."
                )
            }

            val succeeded = LinkedHashSet<String>()
            var failCount = 0
            for (pkg in targets) {
                val ok = runCatching {
                    val merged = dpm.getApplicationRestrictions(admin, pkg)?.let { Bundle(it) } ?: Bundle()
                    merged.putString(WEBVIEW_KEY_URL_BLOCKLIST, blocklistJson)
                    if (allowlistJson != null) {
                        merged.putString(WEBVIEW_KEY_URL_ALLOWLIST, allowlistJson)
                    } else {
                        merged.remove(WEBVIEW_KEY_URL_ALLOWLIST)
                    }
                    merged.putString(WEBVIEW_KEY_DOH_MODE, "off")
                    dpm.setApplicationRestrictions(admin, pkg, merged)
                }.onFailure { err ->
                    Log.w(TAG, "WebViewPolicySyncManager: setApplicationRestrictions failed for $pkg", err)
                }.isSuccess
                if (ok) {
                    succeeded.add(pkg)
                } else {
                    failCount++
                }
            }

            if (succeeded.isEmpty()) {
                return WebViewSyncResult(
                    success = false,
                    isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                    errorMessage = "Android rejected WebView application restrictions for all ${targets.size} target app(s)."
                )
            }

            WatchdogPreferences.addWebViewShieldSyncedPackagesDirectBoot(appContext, succeeded)
            WatchdogPreferences.setWebViewShieldLockEnabledDirectBoot(appContext, true)
            Log.i(
                TAG,
                "WebViewPolicySyncManager synced ${succeeded.size}/${targets.size} apps (failed=$failCount, blockRules=${blocklist.size}, allowRules=${allowlist.size})"
            )
            return WebViewSyncResult(
                success = true,
                isArmed = true,
                syncedCount = succeeded.size
            )
        }
    }

    fun setWebViewShieldLock(context: Context, enabled: Boolean): WebViewSyncResult {
        if (enabled) {
            return syncWebViewPolicies(context)
        }
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return WebViewSyncResult(
                success = false,
                isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                errorMessage = "DevicePolicyManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return WebViewSyncResult(
                success = false,
                isArmed = WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext),
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val pm = appContext.packageManager
        val selfPkg = appContext.packageName

        synchronized(syncLock) {
            val tracked = WatchdogPreferences.getWebViewShieldSyncedPackagesDirectBoot(appContext)
            val cleared = HashSet<String>()
            val failed = LinkedHashSet<String>()
            for (pkg in tracked) {
                // Never wipe Google Chrome (managed by chrome_policy_lock) or FocusLock itself
                if (pkg == BrowserDnsPolicyManager.CHROME_PACKAGE || pkg == selfPkg) {
                    continue
                }
                if (!BrowserDnsPolicyManager.isPackageInstalled(pm, pkg)) {
                    cleared.add(pkg)
                    continue
                }
                val ok = runCatching {
                    val existing = dpm.getApplicationRestrictions(admin, pkg)
                    if (existing != null && !existing.isEmpty) {
                        val cleaned = Bundle(existing)
                        val keysToRemove = cleaned.keySet().filter { it.startsWith(WEBVIEW_KEY_PREFIX) }
                        if (keysToRemove.isNotEmpty()) {
                            for (key in keysToRemove) {
                                cleaned.remove(key)
                            }
                            dpm.setApplicationRestrictions(admin, pkg, cleaned)
                        }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "WebViewPolicySyncManager: failed clearing restrictions for $pkg", err)
                }.isSuccess
                if (ok) {
                    cleared.add(pkg)
                } else {
                    failed.add(pkg)
                }
            }

            if (failed.isEmpty()) {
                WatchdogPreferences.clearWebViewShieldSyncedPackagesDirectBoot(appContext)
                WatchdogPreferences.setWebViewShieldLockEnabledDirectBoot(appContext, false)
                Log.i(TAG, "WebViewPolicySyncManager(false): cleared restrictions on ${cleared.size} tracked app(s)")
                return WebViewSyncResult(
                    success = true,
                    isArmed = false,
                    syncedCount = cleared.size
                )
            } else {
                WatchdogPreferences.setWebViewShieldSyncedPackagesDirectBoot(appContext, failed)
                WatchdogPreferences.setWebViewShieldLockEnabledDirectBoot(appContext, false)
                Log.w(
                    TAG,
                    "WebViewPolicySyncManager(false): cleared ${cleared.size}, failed=${failed.joinToString(", ")}"
                )
                return WebViewSyncResult(
                    success = false,
                    isArmed = false,
                    syncedCount = cleared.size,
                    errorMessage = "Failed clearing WebView restrictions on ${failed.size} app(s): ${failed.take(3).joinToString(", ")}"
                )
            }
        }
    }
}
