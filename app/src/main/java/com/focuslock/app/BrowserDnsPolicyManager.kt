package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.compose.runtime.Immutable
import com.focuslock.app.domain.ChromeDownloadPolicySpec
import com.focuslock.app.domain.SelfUpdateVerifyMath
import com.focuslock.app.domain.ShieldCardLockMath
import com.focuslock.app.domain.ShieldMutationDecision
import com.focuslock.app.domain.UrlBlocklistMath
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Immutable
data class HistoryAccountabilityLockState(
    val isPolicyArmed: Boolean = false,
    val isCoreTimerArmed: Boolean = false,
    val coreTimerRemainingMs: Long = 0L,
    val isCardLockArmed: Boolean = false
) {
    val isEffectivelyLocked: Boolean
        get() = ShieldCardLockMath.isEffectivelyLocked(isCardLockArmed, isCoreTimerArmed)

    val isLockedOn: Boolean get() = isPolicyArmed && isEffectivelyLocked
}

@Immutable
data class CustomUrlBlocklistState(
    val adultGameHubsEnabled: Boolean = false,
    val customEntries: List<String> = emptyList(),
    val isCoreTimerArmed: Boolean = false,
    val isCardLockArmed: Boolean = false
) {
    val isEffectivelyLocked: Boolean
        get() = ShieldCardLockMath.isEffectivelyLocked(isCardLockArmed, isCoreTimerArmed)

    val isPresetLockedOn: Boolean get() = adultGameHubsEnabled && isEffectivelyLocked
    val effectiveRuleCount: Int
        get() = UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = emptyList(),
            presetEnabled = adultGameHubsEnabled,
            customEntries = customEntries
        ).size
}

@Immutable
data class ChromePolicyConfig(
    val forceSafeSearch: Boolean = true,
    val youtubeRestrictMode: Int = BrowserDnsPolicyManager.YOUTUBE_RESTRICT_MODERATE,
    val allowlistOnlyMode: Boolean = false,
    val urlBlocklist: List<String> = emptyList(),
    val urlAllowlist: List<String> = emptyList()
)

@Immutable
data class BulkRuleParseResult(
    val mergedRules: List<String>,
    val addedCount: Int,
    val duplicateCount: Int,
    val rejectedCount: Int,
    val truncatedCount: Int
)

@Immutable
data class DotHostnameValidation(
    val isValid: Boolean,
    val normalizedHost: String,
    val errorMessage: String? = null
)

@Immutable
data class DiscoveredBrowserApp(
    val packageName: String,
    val label: String,
    val isSuspended: Boolean
)

@Immutable
data class BrowserDnsStatus(
    val activeBrowserDisplay: String = "Unset / Resolver",
    val activeBrowserPackage: String? = null,
    val chromeInstalled: Boolean = false,
    val chromeInstalledAndReady: Boolean = false,
    val browserLockPrefEnabled: Boolean = false,
    val browserOwnedSuspendedPackages: Set<String> = emptySet(),
    val discoveredSecondaryBrowsers: List<DiscoveredBrowserApp> = emptyList(),
    val suspendedSecondaryBrowserLabels: List<String> = emptyList(),
    val chromeRestrictionsActive: Boolean = false,
    val chromePolicyConfig: ChromePolicyConfig = ChromePolicyConfig(),
    val dnsLockSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
    val configuredDnsHost: String = WatchdogPreferences.DEFAULT_DNS_PROVIDER_HOSTNAME,
    val livePrivateDnsMode: Int = 0,
    val livePrivateDnsHost: String? = null,
    val privateDnsOwnRestricted: Boolean = false,
    val privateDnsRestricted: Boolean = false,
    val vpnOwnRestricted: Boolean = false,
    val vpnRestricted: Boolean = false,
    val networkResetOwnRestricted: Boolean = false,
    val networkResetRestricted: Boolean = false
) {
    val isBrowserLockArmed: Boolean
        get() = (browserLockPrefEnabled && chromeInstalledAndReady) ||
            browserOwnedSuspendedPackages.isNotEmpty()

    val isChromePolicyLockArmed: Boolean
        get() = chromeRestrictionsActive

    val isDnsLockArmed: Boolean
        get() = dnsLockSupported &&
            (privateDnsOwnRestricted || privateDnsRestricted || vpnOwnRestricted || vpnRestricted ||
                networkResetOwnRestricted || networkResetRestricted)
}

@Immutable
data class BrowserDnsMutationResult(
    val success: Boolean,
    val isArmed: Boolean,
    val errorMessage: String? = null,
    val noticeMessage: String? = null
)

object BrowserDnsPolicyManager {

    private const val TAG = "FocusLock"
    const val CHROME_PACKAGE = "com.android.chrome"
    const val MAX_CHROME_URL_RULES = 1000

    const val YOUTUBE_RESTRICT_OFF = 0
    const val YOUTUBE_RESTRICT_MODERATE = 1
    const val YOUTUBE_RESTRICT_STRICT = 2

    const val DNS_HOST_ADGUARD_FAMILY = WatchdogPreferences.DEFAULT_DNS_PROVIDER_HOSTNAME
    const val DNS_HOST_CLOUDFLARE_FAMILY = "family.cloudflare-dns.com"

    private const val FIELD_FORCE_SAFE_SEARCH = "forceSafeSearch"
    private const val FIELD_YOUTUBE_RESTRICT_MODE = "youtubeRestrictMode"
    private const val FIELD_ALLOWLIST_ONLY_MODE = "allowlistOnlyMode"
    private const val FIELD_URL_BLOCKLIST = "urlBlocklist"
    private const val FIELD_URL_ALLOWLIST = "urlAllowlist"

    private const val CHROME_PREF_INCOGNITO_MODE = "IncognitoModeAvailability"
    private const val CHROME_PREF_DOH_MODE = "DnsOverHttpsMode"
    private const val CHROME_PREF_SAFE_SEARCH = "ForceGoogleSafeSearch"
    private const val CHROME_PREF_YOUTUBE_RESTRICT = "ForceYouTubeRestrict"
    private const val CHROME_PREF_URL_BLOCKLIST = "URLBlocklist"
    private const val CHROME_PREF_URL_ALLOWLIST = "URLAllowlist"
    private const val CHROME_PREF_SAFE_SITES_FILTER = "SafeSitesFilterBehavior"
    private const val CHROME_PREF_DSP_ENABLED = "DefaultSearchProviderEnabled"
    private const val CHROME_PREF_DSP_NAME = "DefaultSearchProviderName"
    private const val CHROME_PREF_DSP_KEYWORD = "DefaultSearchProviderKeyword"
    private const val CHROME_PREF_DSP_SEARCH_URL = "DefaultSearchProviderSearchURL"
    private const val CHROME_PREF_PROXY_SETTINGS = "ProxySettings"
    private const val CHROME_PREF_TRANSLATE_ENABLED = "TranslateEnabled"
    private const val CHROME_PREF_TRANSLATOR_API_ALLOWED = "TranslatorAPIAllowed"
    private const val CHROME_PREF_NTP_SUGGESTIONS = "NTPContentSuggestionsEnabled"
    private const val CHROME_PREF_SEARCH_SUGGEST = "SearchSuggestEnabled"
    private const val CHROME_PREF_SAFE_BROWSING_LEVEL = "SafeBrowsingProtectionLevel"
    private const val CHROME_PREF_HTTPS_ONLY_MODE = "HttpsOnlyMode"
    private const val CHROME_PREF_DOWNLOAD_RESTRICTIONS = "DownloadRestrictions"
    private const val CHROME_PREF_EXEMPT_DOMAIN_FILETYPE_PAIRS =
        "ExemptDomainFileTypePairsFromFileTypeDownloadWarnings"
    private const val CHROME_PREF_DEFAULT_POPUPS = "DefaultPopupsSetting"
    private const val CHROME_PREF_BUILTIN_DNS_CLIENT = "BuiltInDnsClientEnabled"
    private const val CHROME_PREF_SYNC_DISABLED = "SyncDisabled"
    private const val CHROME_PREF_BROWSER_SIGNIN = "BrowserSignin"
    private const val CHROME_PREF_SAVING_HISTORY_DISABLED = "SavingBrowserHistoryDisabled"
    private const val CHROME_PREF_ALLOW_DELETING_HISTORY = "AllowDeletingBrowserHistory"
    private const val CHROME_PREF_GUEST_MODE_ENABLED = "BrowserGuestModeEnabled"

    private const val CHROME_PROXY_DIRECT_JSON = """{"ProxyMode":"direct"}"""

    internal val NON_HTTP_BLOCKED_SCHEMES: List<String> = listOf(
        "view-source:*",
        "file:*",
        "filesystem:*",
        "javascript:*"
    )

    internal val SHARED_ANTI_BYPASS_URL_BLOCKLIST: List<String> = listOf(
        // Translation & archive proxies
        "translate.goog",
        "translate.google.com",
        "translate.googleusercontent.com",
        "webcache.googleusercontent.com",
        "web.archive.org",
        "archive.org",
        "archive.today",
        "archive.ph",
        "archive.is",
        "archive.md",
        // Unfiltered alternative search engines
        "bing.com",
        "duckduckgo.com",
        "yandex.com",
        "yandex.ru",
        "search.brave.com",
        "search.yahoo.com",
        "startpage.com",
        "qwant.com",
        "ecosia.org",
        "baidu.com",
        // Non-HTTP schemes
        "view-source:*",
        "file:*",
        "filesystem:*",
        "javascript:*"
    )

    internal val CHROME_ONLY_INTERNAL_URL_BLOCKLIST: List<String> = listOf(
        "chrome://flags",
        "chrome://inspect",
        "chrome://net-internals",
        "chrome://net-export",
        "chrome://download-internals",
        "chrome://chrome-urls"
    )

    val HISTORY_ACCOUNTABILITY_URL_BLOCKLIST: List<String> = listOf(
        "myactivity.google.com",
        "activitycontrols.google.com",
        "myaccount.google.com/activitycontrols",
        "myaccount.google.com/data-and-privacy",
        "chrome://history",
        "chrome://settings/clearBrowserData"
    )

    private val HISTORY_ACCOUNTABILITY_CORE_URLS: List<String> = listOf(
        "myactivity.google.com",
        "activitycontrols.google.com"
    )

    private val HISTORY_ACCOUNTABILITY_PROTECTED_URLS: Set<String> = setOf(
        "accounts.google.com",
        "myaccount.google.com/security"
    )

    private val DNS_LABEL_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val SCHEME_PREFIX_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")

    private val BROWSER_DISCOVERY_PROBES = listOf(
        "https://example.com",
        "http://example.com",
        "https://www.example.invalid/",
        "http://www.example.invalid/"
    )

    private val NON_BROWSER_EXCLUSIONS = setOf(
        CHROME_PACKAGE,
        "com.focus.launcher",
        "com.sec.android.app.launcher",
        "com.sec.android.emergencylauncher",
        "android",
        "com.android.intentresolver",
        "com.android.settings",
        "com.android.systemui",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.samsung.android.emergency",
        "com.google.android.gms",
        "com.android.vending",
        "com.android.webview",
        "com.google.android.webview",
        "com.android.captiveportallogin",
        "com.google.android.captiveportallogin",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller"
    )

    private val chromePolicyLock = Any()

    internal fun queryIntentActivitiesCompat(
        pm: PackageManager,
        intent: Intent,
        flags: Int
    ): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, flags)
            }
        }.getOrDefault(emptyList())
    }

    internal fun resolveActivityCompat(
        pm: PackageManager,
        intent: Intent,
        flags: Int
    ): ResolveInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, flags)
            }
        }.getOrNull()
    }

    internal fun getApplicationInfoCompat(
        pm: PackageManager,
        packageName: String,
        flags: Int = 0
    ): ApplicationInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, flags)
            }
        }.getOrNull()
    }

    internal fun isPackageInstalledAndEnabled(pm: PackageManager, packageName: String): Boolean {
        val appInfo = getApplicationInfoCompat(pm, packageName, 0) ?: return false
        return (appInfo.flags and ApplicationInfo.FLAG_INSTALLED) != 0 && appInfo.enabled
    }

    internal fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        val appInfo = getApplicationInfoCompat(pm, packageName, 0) ?: return false
        return (appInfo.flags and ApplicationInfo.FLAG_INSTALLED) != 0
    }

    internal fun isPackageHiddenOrSuspended(
        dpm: DevicePolicyManager?,
        admin: ComponentName?,
        packageName: String
    ): Pair<Boolean, Boolean> {
        if (dpm == null || admin == null) return false to false
        val hidden = runCatching { dpm.isApplicationHidden(admin, packageName) }.getOrDefault(false)
        val suspended = runCatching { dpm.isPackageSuspended(admin, packageName) }.getOrDefault(false)
        return hidden to suspended
    }

    internal fun resolveDefaultAppDisplay(
        pm: PackageManager,
        intent: Intent
    ): Pair<String, String?> {
        val resolved = resolveActivityCompat(pm, intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?: return "Unset / Resolver" to null
        val ai = resolved.activityInfo ?: return "Unset / Resolver" to null
        val pkg = ai.packageName?.takeIf { it.isNotBlank() }
            ?: return "Unset / Resolver" to null
        if (pkg == "android" ||
            pkg == "com.android.intentresolver" ||
            ai.name.endsWith("ResolverActivity")
        ) {
            return "Unset / Resolver" to null
        }
        val appLabel = runCatching {
            ai.applicationInfo?.let { pm.getApplicationLabel(it)?.toString()?.trim() }
                ?.takeIf { it.isNotEmpty() }
                ?: resolved.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: pkg
        return "$appLabel ($pkg)" to pkg
    }

    private fun buildBrowserViewIntent(url: String): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
    }

    private fun getEssentialBrowserDiscoveryExclusions(context: Context): Set<String> {
        val appContext = context.applicationContext
        val excluded = HashSet<String>(NON_BROWSER_EXCLUSIONS.size + 16)
        excluded.addAll(NON_BROWSER_EXCLUSIONS)
        excluded.add(appContext.packageName)

        runCatching {
            WebView.getCurrentWebViewPackage()?.packageName
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }

        runCatching {
            val defaultIme = Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            defaultIme?.let { ComponentName.unflattenFromString(it)?.packageName }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }

        runCatching {
            val imm = appContext.getSystemService(InputMethodManager::class.java)
            imm?.enabledInputMethodList?.forEach { info ->
                info.packageName?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }
            }
        }

        runCatching {
            val tm = appContext.getSystemService(TelecomManager::class.java)
            tm?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tm?.systemDialerPackage?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }
            }
        }

        runCatching {
            @Suppress("DEPRECATION")
            Telephony.Sms.getDefaultSmsPackage(appContext)
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }

        runCatching {
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            dpm?.activeAdmins?.forEach { excluded.add(it.packageName) }
        }

        runCatching {
            WatchdogPreferences.getGuardedServicesDirectBoot(appContext).forEach { flattened ->
                ComponentName.unflattenFromString(flattened.trim())
                    ?.packageName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { excluded.add(it) }
            }
        }

        return excluded
    }

    fun discoverSecondaryBrowsers(context: Context): List<DiscoveredBrowserApp> {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
        val exclusions = getEssentialBrowserDiscoveryExclusions(appContext)

        val candidateMaps = BROWSER_DISCOVERY_PROBES.map { probeUrl ->
            val map = LinkedHashMap<String, ResolveInfo>()
            val infos = queryIntentActivitiesCompat(
                pm = pm,
                intent = buildBrowserViewIntent(probeUrl),
                flags = PackageManager.MATCH_ALL
            )
            for (info in infos) {
                val ai = info.activityInfo ?: continue
                val pkg = ai.packageName?.takeIf { it.isNotBlank() } ?: continue
                val appFlags = ai.applicationInfo?.flags ?: 0
                if ((appFlags and ApplicationInfo.FLAG_INSTALLED) == 0) continue
                if (!ai.enabled || !ai.exported || ai.applicationInfo?.enabled != true) continue
                if (exclusions.contains(pkg) || pkg.startsWith("com.android.internal.")) continue
                if (!map.containsKey(pkg)) {
                    map[pkg] = info
                }
            }
            map
        }

        val firstProbe = candidateMaps.firstOrNull() ?: return emptyList()
        val intersection = firstProbe.keys.filter { pkg ->
            candidateMaps.drop(1).all { it.containsKey(pkg) }
        }

        return intersection.map { pkg ->
            val info = firstProbe[pkg]
            val label = runCatching {
                info?.activityInfo?.applicationInfo?.let {
                    pm.getApplicationLabel(it)?.toString()?.trim()
                }?.takeIf { it.isNotEmpty() }
                    ?: info?.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull() ?: pkg
            val suspended = if (isOwner && dpm != null && admin != null) {
                runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
            } else {
                false
            }
            DiscoveredBrowserApp(
                packageName = pkg,
                label = label,
                isSuspended = suspended
            )
        }.sortedBy { it.label.lowercase(Locale.US) }
    }

    private fun resolveChromeViewComponent(
        pm: PackageManager,
        url: String
    ): ComponentName? {
        val intent = buildBrowserViewIntent(url)
        val candidates = ArrayList<ResolveInfo>()
        candidates.addAll(queryIntentActivitiesCompat(pm, intent, PackageManager.MATCH_DEFAULT_ONLY))
        if (candidates.none { it.activityInfo?.packageName == CHROME_PACKAGE }) {
            candidates.addAll(queryIntentActivitiesCompat(pm, intent, PackageManager.MATCH_ALL))
        }
        val best = candidates
            .filter { info ->
                val ai = info.activityInfo ?: return@filter false
                ai.packageName == CHROME_PACKAGE &&
                    ai.enabled &&
                    ai.exported &&
                    ai.applicationInfo?.enabled == true &&
                    ai.name.isNotBlank()
            }
            .maxWithOrNull(compareBy<ResolveInfo> { it.priority }.thenBy { it.preferredOrder })
            ?: return null
        val ai = best.activityInfo ?: return null
        return ComponentName(ai.packageName, ai.name)
    }

    fun getBrowserDnsStatus(context: Context): BrowserDnsStatus {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val um = appContext.getSystemService(UserManager::class.java)
        val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
        val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
        val isApi29 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        val (activeBrowserDisplay, activeBrowserPkg) = resolveDefaultAppDisplay(
            pm,
            buildBrowserViewIntent("https://example.com")
        )
        val chromeInstalled = isPackageInstalled(pm, CHROME_PACKAGE)
        val chromeEnabled = isPackageInstalledAndEnabled(pm, CHROME_PACKAGE)
        val (chromeHidden, chromeSuspended) = isPackageHiddenOrSuspended(dpm, admin, CHROME_PACKAGE)
        val chromeReady = chromeEnabled && !chromeHidden && !chromeSuspended

        val browserPref = WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)
        val ownedSuspended = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
        val discovered = discoverSecondaryBrowsers(appContext)
        val suspendedLabels = discovered.filter { it.isSuspended }.map { it.label }

        val config = loadChromePolicyConfig(appContext)
        val chromeRestrictionsActive = if (isOwner && dpm != null && admin != null && chromeInstalled) {
            isChromeRestrictionsBundleActive(
                runCatching { dpm.getApplicationRestrictions(admin, CHROME_PACKAGE) }.getOrNull()
            )
        } else {
            false
        }

        val ownRestrictions = if (isOwner && dpm != null && admin != null) {
            runCatching { dpm.getUserRestrictions(admin) }.getOrNull()
        } else {
            null
        }
        val privateDnsOwnRestricted = if (isApi29) {
            ownRestrictions?.getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, false) == true
        } else {
            false
        }
        val privateDnsRestricted = if (isApi29) {
            runCatching {
                um?.hasUserRestriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS) == true
            }.getOrDefault(false)
        } else {
            false
        }
        val vpnOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false) == true
        val vpnRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_CONFIG_VPN) == true
        }.getOrDefault(false)
        val networkResetOwnRestricted =
            ownRestrictions?.getBoolean(UserManager.DISALLOW_NETWORK_RESET, false) == true
        val networkResetRestricted = runCatching {
            um?.hasUserRestriction(UserManager.DISALLOW_NETWORK_RESET) == true
        }.getOrDefault(false)

        val liveState = readLivePrivateDnsState(appContext, dpm, admin)
        val configuredDnsHost = WatchdogPreferences.getDnsProviderHostnameDirectBoot(appContext)

        return BrowserDnsStatus(
            activeBrowserDisplay = activeBrowserDisplay,
            activeBrowserPackage = activeBrowserPkg,
            chromeInstalled = chromeInstalled,
            chromeInstalledAndReady = chromeReady,
            browserLockPrefEnabled = browserPref,
            browserOwnedSuspendedPackages = ownedSuspended,
            discoveredSecondaryBrowsers = discovered,
            suspendedSecondaryBrowserLabels = suspendedLabels,
            chromeRestrictionsActive = chromeRestrictionsActive,
            chromePolicyConfig = config,
            dnsLockSupported = isApi29,
            configuredDnsHost = configuredDnsHost,
            livePrivateDnsMode = liveState.effectiveMode,
            livePrivateDnsHost = liveState.effectiveLiveHost,
            privateDnsOwnRestricted = privateDnsOwnRestricted,
            privateDnsRestricted = privateDnsRestricted,
            vpnOwnRestricted = vpnOwnRestricted,
            vpnRestricted = vpnRestricted,
            networkResetOwnRestricted = networkResetOwnRestricted,
            networkResetRestricted = networkResetRestricted
        )
    }

    private data class LivePrivateDnsState(
        val dpmMode: Int,
        val dpmHost: String?,
        val settingsMode: String?,
        val settingsSpecifier: String?
    ) {
        val effectiveLiveHost: String?
            get() = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    dpmMode == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
                    !dpmHost.isNullOrBlank() -> dpmHost
                settingsMode.equals("hostname", ignoreCase = true) &&
                    !settingsSpecifier.isNullOrBlank() -> settingsSpecifier
                else -> null
            }

        val effectiveMode: Int
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !effectiveLiveHost.isNullOrBlank()) {
                DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
            } else {
                dpmMode
            }

        fun matchesHost(host: String): Boolean {
            val dpmMatches = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                dpmMode == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
                dpmHost?.equals(host, ignoreCase = true) == true
            val settingsMatches = settingsMode.equals("hostname", ignoreCase = true) &&
                settingsSpecifier?.equals(host, ignoreCase = true) == true
            return dpmMatches || settingsMatches
        }
    }

    private fun readLivePrivateDnsState(
        appContext: Context,
        dpm: DevicePolicyManager?,
        admin: ComponentName?
    ): LivePrivateDnsState {
        val isApi29 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val dpmMode = if (isApi29 && dpm != null && admin != null) {
            runCatching { dpm.getGlobalPrivateDnsMode(admin) }
                .getOrDefault(DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN)
        } else {
            0
        }
        val dpmHost = if (isApi29 && dpm != null && admin != null) {
            runCatching { dpm.getGlobalPrivateDnsHost(admin) }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val settingsMode = runCatching {
            Settings.Global.getString(appContext.contentResolver, "private_dns_mode")
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val settingsSpecifier = runCatching {
            Settings.Global.getString(appContext.contentResolver, "private_dns_specifier")
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

        return LivePrivateDnsState(
            dpmMode = dpmMode,
            dpmHost = dpmHost,
            settingsMode = settingsMode,
            settingsSpecifier = settingsSpecifier
        )
    }

    fun sweepAndEnforceSecondaryBrowsersIfArmed(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!WatchdogPreferences.isBrowserLockEnabledDirectBoot(appContext)) return false
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return false
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        val discovered = discoverSecondaryBrowsers(appContext)
        val newlyUnsuspended = discovered
            .filter { !it.isSuspended }
            .map { it.packageName }
        if (newlyUnsuspended.isEmpty()) return false

        return try {
            val failed = dpm.setPackagesSuspended(admin, newlyUnsuspended.toTypedArray(), true)
                ?.toSet()
                ?: emptySet()
            val actuallySuspended = newlyUnsuspended.filter { pkg ->
                !failed.contains(pkg) &&
                    runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
            }
            if (actuallySuspended.isNotEmpty()) {
                WatchdogPreferences.addBrowserLockSuspendedPackagesDirectBoot(
                    appContext,
                    actuallySuspended
                )
                for (pkg in actuallySuspended) {
                    Log.i(TAG, "Auto-suspended newly detected browser: $pkg")
                }
            }
            if (failed.isNotEmpty()) {
                Log.w(
                    TAG,
                    "sweepAndEnforceSecondaryBrowsersIfArmed: failed suspending ${failed.joinToString(", ")}"
                )
            }
            actuallySuspended.isNotEmpty()
        } catch (e: Exception) {
            Log.e(TAG, "sweepAndEnforceSecondaryBrowsersIfArmed failed", e)
            false
        }
    }

    fun isManagedSecondaryBrowserWhileArmed(context: Context, packageName: String): Boolean {
        val appContext = context.applicationContext
        if (packageName == CHROME_PACKAGE) return false
        val status = getBrowserDnsStatus(appContext)
        if (!status.isBrowserLockArmed) return false
        return status.discoveredSecondaryBrowsers.any { it.packageName == packageName }
    }

    fun setBrowserLock(context: Context, enabled: Boolean): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                errorMessage = "DevicePolicyManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val pm = appContext.packageManager

        return if (enabled) {
            val chromeEnabled = isPackageInstalledAndEnabled(pm, CHROME_PACKAGE)
            val (chromeHidden, chromeSuspended) = isPackageHiddenOrSuspended(dpm, admin, CHROME_PACKAGE)
            if (!chromeEnabled || chromeHidden || chromeSuspended) {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                    errorMessage = "Install and unsuspend Google Chrome before arming Chrome-Only Browser Lock."
                )
            }

            val httpsComponent = resolveChromeViewComponent(pm, "https://www.example.invalid/")
                ?: resolveChromeViewComponent(pm, "https://example.com")
            val httpComponent = resolveChromeViewComponent(pm, "http://www.example.invalid/")
                ?: resolveChromeViewComponent(pm, "http://example.com")
                ?: httpsComponent
            if (httpsComponent == null || httpComponent == null) {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                    errorMessage = "Could not resolve an exported Google Chrome browser activity."
                )
            }

            val secondary = discoverSecondaryBrowsers(appContext)
            val toSuspendNow = secondary
                .filter { !it.isSuspended }
                .map { it.packageName }

            val newlySuspended = ArrayList<String>()
            var preferredPinned = false
            try {
                val httpsFilter = IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addDataScheme("https")
                }
                val httpFilter = IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addDataScheme("http")
                }
                dpm.addPersistentPreferredActivity(admin, httpsFilter, httpsComponent)
                dpm.addPersistentPreferredActivity(admin, httpFilter, httpComponent)
                preferredPinned = true

                if (toSuspendNow.isNotEmpty()) {
                    val unapplied = dpm.setPackagesSuspended(
                        admin,
                        toSuspendNow.toTypedArray(),
                        true
                    )?.toSet() ?: emptySet()
                    for (pkg in toSuspendNow) {
                        val isNowSuspended = !unapplied.contains(pkg) &&
                            runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
                        if (isNowSuspended) {
                            newlySuspended.add(pkg)
                        }
                    }
                    if (unapplied.isNotEmpty() || newlySuspended.size != toSuspendNow.size) {
                        runCatching { dpm.clearPackagePersistentPreferredActivities(admin, CHROME_PACKAGE) }
                        if (newlySuspended.isNotEmpty()) {
                            runCatching {
                                dpm.setPackagesSuspended(admin, newlySuspended.toTypedArray(), false)
                            }
                        }
                        val failedList = toSuspendNow.filterNot { newlySuspended.contains(it) }
                        return BrowserDnsMutationResult(
                            success = false,
                            isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                            errorMessage = "Failed to suspend secondary browser(s): ${failedList.joinToString(", ")}"
                        )
                    }
                }

                val resolvedHttpsPkg = resolveActivityCompat(
                    pm,
                    buildBrowserViewIntent("https://example.com"),
                    PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName
                val resolvedHttpPkg = resolveActivityCompat(
                    pm,
                    buildBrowserViewIntent("http://example.com"),
                    PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName

                if (resolvedHttpsPkg != CHROME_PACKAGE || resolvedHttpPkg != CHROME_PACKAGE) {
                    runCatching { dpm.clearPackagePersistentPreferredActivities(admin, CHROME_PACKAGE) }
                    if (newlySuspended.isNotEmpty()) {
                        runCatching {
                            dpm.setPackagesSuspended(admin, newlySuspended.toTypedArray(), false)
                        }
                    }
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                        errorMessage = "Chrome pinning verification failed (https=$resolvedHttpsPkg, http=$resolvedHttpPkg)."
                    )
                }

                val existingOwned = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
                WatchdogPreferences.setBrowserLockSuspendedPackagesDirectBoot(
                    appContext,
                    existingOwned + newlySuspended
                )
                WatchdogPreferences.setBrowserLockEnabledDirectBoot(appContext, true)
                SystemPolicyManager.reconcileUserControlDisabledPackagesFromCurrentState(appContext)
                    .onFailure { err ->
                        Log.w(TAG, "setBrowserLock(true): reconcileUserControlDisabledPackages warning", err)
                    }
                Log.i(
                    TAG,
                    "setBrowserLock(true): Chrome pinned ($httpsComponent), newlySuspended=$newlySuspended"
                )
                BrowserDnsMutationResult(success = true, isArmed = true)
            } catch (e: Exception) {
                Log.e(TAG, "setBrowserLock(true) failed", e)
                if (preferredPinned) {
                    runCatching { dpm.clearPackagePersistentPreferredActivities(admin, CHROME_PACKAGE) }
                }
                if (newlySuspended.isNotEmpty()) {
                    runCatching {
                        dpm.setPackagesSuspended(admin, newlySuspended.toTypedArray(), false)
                    }
                }
                BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isBrowserLockArmed,
                    errorMessage = "Chrome-Only Browser Lock failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            }
        } else {
            val errors = ArrayList<String>()
            try {
                dpm.clearPackagePersistentPreferredActivities(admin, CHROME_PACKAGE)
            } catch (e: Exception) {
                Log.e(TAG, "setBrowserLock(false): clearPackagePersistentPreferredActivities failed", e)
                errors.add("clearPersistentPreferredActivities: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }

            val owned = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
            val suspendTabOwned = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext) +
                WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)
            val armedMap = CooldownManager.getAllArmedDurations(appContext)
            val pendingMap = CooldownManager.getAllPendingCooldowns(appContext)
            val toRestore = owned.filter { pkg ->
                val appSuspendKey = CooldownManager.appSuspendLockKey(pkg)
                val appFreezeKey = CooldownManager.appFreezeLockKey(pkg)
                !suspendTabOwned.contains(pkg) &&
                    !armedMap.containsKey(appSuspendKey) &&
                    !armedMap.containsKey(appFreezeKey) &&
                    !pendingMap.containsKey(appSuspendKey) &&
                    !pendingMap.containsKey(appFreezeKey) &&
                    isPackageInstalled(pm, pkg)
            }
            val failedToRestore = HashSet<String>()

            if (toRestore.isNotEmpty()) {
                try {
                    val unapplied = dpm.setPackagesSuspended(
                        admin,
                        toRestore.toTypedArray(),
                        false
                    )?.toSet() ?: emptySet()
                    for (pkg in toRestore) {
                        val stillSuspended = unapplied.contains(pkg) ||
                            runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
                        if (stillSuspended) {
                            failedToRestore.add(pkg)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "setBrowserLock(false): setPackagesSuspended(false) failed", e)
                    failedToRestore.addAll(toRestore)
                    errors.add("unsuspend: ${e.localizedMessage ?: e.javaClass.simpleName}")
                }
            }

            if (failedToRestore.isEmpty() && errors.isEmpty()) {
                WatchdogPreferences.clearBrowserLockSuspendedPackagesDirectBoot(appContext)
                WatchdogPreferences.setBrowserLockEnabledDirectBoot(appContext, false)
                SystemPolicyManager.reconcileUserControlDisabledPackagesFromCurrentState(appContext)
                    .onFailure { err ->
                        Log.w(TAG, "setBrowserLock(false): reconcileUserControlDisabledPackages warning", err)
                    }
                Log.i(TAG, "setBrowserLock(false): Chrome unpinned, restored=$toRestore")
                BrowserDnsMutationResult(success = true, isArmed = false)
            } else {
                WatchdogPreferences.setBrowserLockSuspendedPackagesDirectBoot(appContext, failedToRestore)
                if (failedToRestore.isNotEmpty()) {
                    errors.add("Failed to unsuspend: ${failedToRestore.joinToString(", ")}")
                }
                val afterStatus = getBrowserDnsStatus(appContext)
                BrowserDnsMutationResult(
                    success = false,
                    isArmed = afterStatus.isBrowserLockArmed,
                    errorMessage = errors.joinToString("; ")
                )
            }
        }
    }

    fun normalizeSingleChromeUrlRule(rawToken: String): String? {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { ch -> ch.code < 0x20 || ch.code == 0x7F || ch.isWhitespace() }) {
            return null
        }
        if (trimmed == "*") return "*"

        val schemeSep = trimmed.indexOf("://")
        if (schemeSep >= 0) {
            val schemePart = trimmed.substring(0, schemeSep)
            if (schemePart != "*" && !SCHEME_PREFIX_REGEX.matches(schemePart)) {
                return null
            }
            val afterScheme = schemeSep + 3
            val rest = trimmed.substring(afterScheme)
            if (rest.isEmpty()) return null
            val boundary = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val authorityEnd = if (boundary >= 0) afterScheme + boundary else trimmed.length
            return trimmed.substring(0, authorityEnd).lowercase(Locale.US) +
                trimmed.substring(authorityEnd)
        }

        val colonIdx = trimmed.indexOf(':')
        val firstDelim = trimmed.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (colonIdx > 0 && (firstDelim < 0 || colonIdx < firstDelim)) {
            val candidateScheme = trimmed.substring(0, colonIdx)
            val afterColon = trimmed.substring(colonIdx + 1)
            val looksLikePort = afterColon.firstOrNull()?.isDigit() == true
            if (!looksLikePort && SCHEME_PREFIX_REGEX.matches(candidateScheme)) {
                return candidateScheme.lowercase(Locale.US) + ":" + afterColon
            }
        }

        val hostEnd = if (firstDelim >= 0) firstDelim else trimmed.length
        return trimmed.substring(0, hostEnd).lowercase(Locale.US) +
            trimmed.substring(hostEnd)
    }

    fun normalizeChromeBlocklistRule(rawToken: String): String? {
        val normalized = normalizeSingleChromeUrlRule(rawToken) ?: return null
        val withoutHttp = when {
            normalized.startsWith("http://") -> normalized.substring("http://".length)
            normalized.startsWith("https://") -> normalized.substring("https://".length)
            else -> return normalized
        }
        val candidate = if (withoutHttp.endsWith("/") &&
            withoutHttp.indexOf('/') == withoutHttp.length - 1 &&
            !withoutHttp.contains('?') &&
            !withoutHttp.contains('#')
        ) {
            withoutHttp.dropLast(1)
        } else {
            withoutHttp
        }
        if (candidate.isNotEmpty() &&
            candidate != "*" &&
            candidate.none { it == '/' || it == '?' || it == '#' }
        ) {
            return candidate
        }
        return normalized
    }

    fun parseBulkUrlRules(
        rawInput: String,
        existingRules: List<String> = emptyList(),
        stripHttpSchemeOnDomains: Boolean = false
    ): BulkRuleParseResult {
        val merged = LinkedHashSet<String>(existingRules.size + 16)
        for (rule in existingRules) {
            val normalized = if (stripHttpSchemeOnDomains) {
                normalizeChromeBlocklistRule(rule)
            } else {
                normalizeSingleChromeUrlRule(rule)
            }
            if (normalized != null && merged.size < MAX_CHROME_URL_RULES) {
                merged.add(normalized)
            }
        }

        var added = 0
        var duplicates = 0
        var rejected = 0
        var truncated = 0

        val rawTokens = rawInput.split('\n', '\r', ',')
        for (token in rawTokens) {
            if (token.isBlank()) continue
            val normalized = if (stripHttpSchemeOnDomains) {
                normalizeChromeBlocklistRule(token)
            } else {
                normalizeSingleChromeUrlRule(token)
            }
            if (normalized == null) {
                rejected++
                continue
            }
            if (merged.contains(normalized)) {
                duplicates++
                continue
            }
            if (merged.size >= MAX_CHROME_URL_RULES) {
                truncated++
                continue
            }
            merged.add(normalized)
            added++
        }

        return BulkRuleParseResult(
            mergedRules = merged.toList(),
            addedCount = added,
            duplicateCount = duplicates,
            rejectedCount = rejected,
            truncatedCount = truncated
        )
    }

    fun loadChromePolicyConfig(context: Context): ChromePolicyConfig {
        val appContext = context.applicationContext
        val raw = WatchdogPreferences.getChromePolicyConfigJsonDirectBoot(appContext)
        if (raw.isBlank() || raw == "{}") {
            return ChromePolicyConfig()
        }
        return try {
            val obj = JSONObject(raw)
            val blocklist = readNormalizedJsonStringArray(
                obj.optJSONArray(FIELD_URL_BLOCKLIST),
                stripHttpSchemeOnDomains = true
            )
            val allowlist = readNormalizedJsonStringArray(
                obj.optJSONArray(FIELD_URL_ALLOWLIST),
                stripHttpSchemeOnDomains = false
            )
            ChromePolicyConfig(
                forceSafeSearch = obj.optBoolean(FIELD_FORCE_SAFE_SEARCH, true),
                youtubeRestrictMode = obj.optInt(FIELD_YOUTUBE_RESTRICT_MODE, YOUTUBE_RESTRICT_MODERATE)
                    .coerceIn(YOUTUBE_RESTRICT_OFF, YOUTUBE_RESTRICT_STRICT),
                allowlistOnlyMode = obj.optBoolean(FIELD_ALLOWLIST_ONLY_MODE, false),
                urlBlocklist = blocklist,
                urlAllowlist = allowlist
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse chromePolicyConfig JSON; falling back to defaults", e)
            ChromePolicyConfig()
        }
    }

    private fun saveChromePolicyConfigLocked(context: Context, config: ChromePolicyConfig): Boolean {
        val normalized = normalizeConfig(config)
        val root = JSONObject().apply {
            put(FIELD_FORCE_SAFE_SEARCH, normalized.forceSafeSearch)
            put(FIELD_YOUTUBE_RESTRICT_MODE, normalized.youtubeRestrictMode)
            put(FIELD_ALLOWLIST_ONLY_MODE, normalized.allowlistOnlyMode)
            put(FIELD_URL_BLOCKLIST, JSONArray().apply {
                normalized.urlBlocklist.forEach { put(it) }
            })
            put(FIELD_URL_ALLOWLIST, JSONArray().apply {
                normalized.urlAllowlist.forEach { put(it) }
            })
        }
        return WatchdogPreferences.setChromePolicyConfigJsonDirectBoot(
            context.applicationContext,
            root.toString()
        )
    }

    private fun readNormalizedJsonStringArray(
        arr: JSONArray?,
        stripHttpSchemeOnDomains: Boolean = false
    ): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val seen = LinkedHashSet<String>(minOf(arr.length(), MAX_CHROME_URL_RULES))
        for (i in 0 until arr.length()) {
            if (seen.size >= MAX_CHROME_URL_RULES) break
            val raw = arr.optString(i, "")
            val normalized = if (stripHttpSchemeOnDomains) {
                normalizeChromeBlocklistRule(raw)
            } else {
                normalizeSingleChromeUrlRule(raw)
            }
            if (normalized != null) {
                seen.add(normalized)
            }
        }
        return seen.toList()
    }

    private fun normalizeConfig(config: ChromePolicyConfig): ChromePolicyConfig {
        val blocklist = parseBulkUrlRules("", config.urlBlocklist, stripHttpSchemeOnDomains = true).mergedRules
        val allowlist = parseBulkUrlRules("", config.urlAllowlist, stripHttpSchemeOnDomains = false).mergedRules
        return ChromePolicyConfig(
            forceSafeSearch = config.forceSafeSearch,
            youtubeRestrictMode = config.youtubeRestrictMode
                .coerceIn(YOUTUBE_RESTRICT_OFF, YOUTUBE_RESTRICT_STRICT),
            allowlistOnlyMode = config.allowlistOnlyMode,
            urlBlocklist = blocklist,
            urlAllowlist = allowlist
        )
    }

    internal fun encodeJsonStringArray(items: List<String>): String {
        val capped = if (items.size > MAX_CHROME_URL_RULES) items.take(MAX_CHROME_URL_RULES) else items
        val arr = JSONArray()
        for (item in capped) {
            arr.put(item)
        }
        // Keep Chrome URL filter slashes unescaped for readability on chrome://policy
        return arr.toString().replace("\\/", "/")
    }

    internal fun decodeJsonStringArray(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rawJson)
            val out = ArrayList<String>(arr.length().coerceAtMost(MAX_CHROME_URL_RULES))
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_CHROME_URL_RULES) break
                out.add(arr.optString(i, ""))
            }
            out
        }.getOrDefault(emptyList())
    }

    internal fun buildEffectiveChromeBlocklist(
        config: ChromePolicyConfig,
        extraBlocklist: List<String> = emptyList()
    ): List<String> {
        val normalized = normalizeConfig(config)
        val merged = LinkedHashSet<String>(MAX_CHROME_URL_RULES.coerceAtMost(256))
        if (normalized.allowlistOnlyMode) {
            merged.add("*")
            for (rule in CHROME_ONLY_INTERNAL_URL_BLOCKLIST) {
                if (merged.size >= MAX_CHROME_URL_RULES) break
                merged.add(rule)
            }
            for (rule in NON_HTTP_BLOCKED_SCHEMES) {
                if (merged.size >= MAX_CHROME_URL_RULES) break
                merged.add(rule)
            }
            for (rule in extraBlocklist) {
                if (merged.size >= MAX_CHROME_URL_RULES) break
                val trimmed = rule.trim()
                if (trimmed.isNotEmpty()) merged.add(trimmed)
            }
            return merged.toList()
        }
        val seenLower = HashSet<String>(MAX_CHROME_URL_RULES.coerceAtMost(256))
        fun addUnique(rule: String) {
            if (merged.size >= MAX_CHROME_URL_RULES) return
            val trimmed = rule.trim()
            if (trimmed.isEmpty()) return
            if (seenLower.add(trimmed.lowercase(Locale.US))) {
                merged.add(trimmed)
            }
        }
        for (rule in SHARED_ANTI_BYPASS_URL_BLOCKLIST) addUnique(rule)
        for (rule in CHROME_ONLY_INTERNAL_URL_BLOCKLIST) addUnique(rule)
        for (rule in extraBlocklist) addUnique(rule)
        for (rule in normalized.urlBlocklist) addUnique(rule)
        return merged.toList()
    }

    private fun isHistoryAccountabilityActiveForMerge(
        appContext: Context,
        previousBundle: Bundle?
    ): Boolean {
        val prefOn = WatchdogPreferences.getDirectBootSharedPreferences(appContext)
            .getBoolean(WatchdogPreferences.DE_KEY_HISTORY_ACCOUNTABILITY_LOCK_ENABLED, false)
        return prefOn || isHistoryAccountabilityBundleActive(previousBundle, requireAllUrls = false)
    }

    private fun computeMergedHistoryAndCustomUrls(
        appContext: Context,
        includeHistoryAccountability: Boolean,
        adultGameHubsOverride: Boolean? = null,
        customEntriesOverride: List<String>? = null
    ): List<String> {
        val historyEntries = if (includeHistoryAccountability) {
            HISTORY_ACCOUNTABILITY_URL_BLOCKLIST
        } else {
            emptyList()
        }
        val presetEnabled = adultGameHubsOverride
            ?: WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext)
        val customEntries = customEntriesOverride
            ?: WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext)
        return UrlBlocklistMath.mergeEffectiveUrlBlocklist(
            historyEntries = historyEntries,
            presetEnabled = presetEnabled,
            customEntries = customEntries
        )
    }

    private fun buildNonPolicyChromeBundle(
        appContext: Context,
        includeAccountGuard: Boolean,
        includeHistoryAccountability: Boolean,
        adultGameHubsOverride: Boolean? = null,
        customEntriesOverride: List<String>? = null
    ): Bundle {
        val mergedUrls = computeMergedHistoryAndCustomUrls(
            appContext = appContext,
            includeHistoryAccountability = includeHistoryAccountability,
            adultGameHubsOverride = adultGameHubsOverride,
            customEntriesOverride = customEntriesOverride
        )
        return Bundle().apply {
            if (includeAccountGuard) {
                putInt(CHROME_PREF_BROWSER_SIGNIN, 2)
                putInt(CHROME_PREF_INCOGNITO_MODE, 1)
            }
            if (includeHistoryAccountability) {
                putBoolean(CHROME_PREF_SAVING_HISTORY_DISABLED, false)
                putBoolean(CHROME_PREF_ALLOW_DELETING_HISTORY, false)
                putInt(CHROME_PREF_INCOGNITO_MODE, 1)
                putBoolean(CHROME_PREF_GUEST_MODE_ENABLED, false)
            }
            if (mergedUrls.isNotEmpty()) {
                putString(CHROME_PREF_URL_BLOCKLIST, encodeJsonStringArray(mergedUrls))
            }
        }
    }

    private fun isChromeAccountGuardBundleActive(bundle: Bundle?): Boolean {
        if (bundle == null || bundle.isEmpty) return false
        return bundle.getInt(CHROME_PREF_BROWSER_SIGNIN, -1) == 2 &&
            bundle.getInt(CHROME_PREF_INCOGNITO_MODE, -1) == 1
    }

    private fun computeCurrentChromeDownloadPolicy(appContext: Context): ChromeDownloadPolicySpec {
        val um = appContext.getSystemService(UserManager::class.java)
        val globalInstallArmed = WatchdogPreferences.isInstallLockEnabledDirectBoot(appContext) ||
            runCatching { um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == true }.getOrDefault(false)
        val unknownSourcesArmed = WatchdogPreferences.isUnknownSourcesLockEnabledDirectBoot(appContext) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                runCatching {
                    um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) == true
                }.getOrDefault(false))
        val selfUpdateArmed = WatchdogPreferences.isSelfUpdateLockEnabledDirectBoot(appContext)
        return SelfUpdateVerifyMath.computeChromeDownloadPolicy(
            globalInstallLockArmed = globalInstallArmed,
            unknownSourcesLockArmed = unknownSourcesArmed,
            selfUpdateLockArmed = selfUpdateArmed
        )
    }

    private fun buildChromeRestrictionsBundle(
        config: ChromePolicyConfig,
        includeAccountGuard: Boolean = false,
        extraBlocklist: List<String> = emptyList(),
        includeHistoryAccountability: Boolean = false,
        downloadPolicy: ChromeDownloadPolicySpec = ChromeDownloadPolicySpec(
            downloadRestrictions = SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_NONE,
            exemptDomainFileTypePairsJson = SelfUpdateVerifyMath.GITHUB_ARTIFACT_DOWNLOAD_EXEMPTIONS_JSON
        )
    ): Bundle {
        val normalized = normalizeConfig(config)
        val effectiveBlocklist = buildEffectiveChromeBlocklist(normalized, extraBlocklist)
        val effectiveAllowlist = normalized.urlAllowlist
        return Bundle().apply {
            putInt(CHROME_PREF_INCOGNITO_MODE, 1)
            putString(CHROME_PREF_DOH_MODE, "off")
            putBoolean(CHROME_PREF_SAFE_SEARCH, normalized.forceSafeSearch)
            putInt(CHROME_PREF_YOUTUBE_RESTRICT, normalized.youtubeRestrictMode)
            putInt(CHROME_PREF_SAFE_SITES_FILTER, 1)
            putBoolean(CHROME_PREF_DSP_ENABLED, true)
            putString(CHROME_PREF_DSP_NAME, "Google")
            putString(CHROME_PREF_DSP_KEYWORD, "google.com")
            putString(CHROME_PREF_DSP_SEARCH_URL, "{google:baseURL}search?q={searchTerms}")
            putString(CHROME_PREF_PROXY_SETTINGS, CHROME_PROXY_DIRECT_JSON)
            putBoolean(CHROME_PREF_TRANSLATE_ENABLED, false)
            putBoolean(CHROME_PREF_TRANSLATOR_API_ALLOWED, false)
            putBoolean(CHROME_PREF_NTP_SUGGESTIONS, false)
            putBoolean(CHROME_PREF_SEARCH_SUGGEST, false)
            putInt(CHROME_PREF_SAFE_BROWSING_LEVEL, 1)
            putString(CHROME_PREF_HTTPS_ONLY_MODE, "force_balanced_enabled")
            putInt(CHROME_PREF_DOWNLOAD_RESTRICTIONS, downloadPolicy.downloadRestrictions)
            if (!downloadPolicy.exemptDomainFileTypePairsJson.isNullOrBlank()) {
                putString(CHROME_PREF_EXEMPT_DOMAIN_FILETYPE_PAIRS, downloadPolicy.exemptDomainFileTypePairsJson)
            }
            putInt(CHROME_PREF_DEFAULT_POPUPS, 2)
            putBoolean(CHROME_PREF_BUILTIN_DNS_CLIENT, false)
            putBoolean(CHROME_PREF_SYNC_DISABLED, true)
            if (includeAccountGuard) {
                putInt(CHROME_PREF_BROWSER_SIGNIN, 2)
            }
            if (includeHistoryAccountability) {
                putBoolean(CHROME_PREF_SAVING_HISTORY_DISABLED, false)
                putBoolean(CHROME_PREF_ALLOW_DELETING_HISTORY, false)
                putBoolean(CHROME_PREF_GUEST_MODE_ENABLED, false)
            }
            putString(CHROME_PREF_URL_BLOCKLIST, encodeJsonStringArray(effectiveBlocklist))
            if (effectiveAllowlist.isNotEmpty()) {
                putString(CHROME_PREF_URL_ALLOWLIST, encodeJsonStringArray(effectiveAllowlist))
            }
        }
    }

    private fun isChromeRestrictionsBundleActive(bundle: Bundle?): Boolean {
        if (bundle == null || bundle.isEmpty) return false
        return bundle.getInt(CHROME_PREF_INCOGNITO_MODE, -1) == 1 &&
            bundle.getString(CHROME_PREF_DOH_MODE) == "off"
    }

    private fun verifyChromeRestrictionsApplied(
        dpm: DevicePolicyManager,
        admin: ComponentName,
        expectedConfig: ChromePolicyConfig,
        expectAccountGuard: Boolean = false,
        extraBlocklist: List<String> = emptyList(),
        expectedDownloadPolicy: ChromeDownloadPolicySpec = ChromeDownloadPolicySpec(
            downloadRestrictions = SelfUpdateVerifyMath.CHROME_DOWNLOAD_RESTRICTIONS_NONE,
            exemptDomainFileTypePairsJson = SelfUpdateVerifyMath.GITHUB_ARTIFACT_DOWNLOAD_EXEMPTIONS_JSON
        )
    ): Boolean {
        val applied = runCatching { dpm.getApplicationRestrictions(admin, CHROME_PACKAGE) }
            .getOrNull() ?: return false
        val expectedBlocklist = buildEffectiveChromeBlocklist(expectedConfig, extraBlocklist)
        val actualBlocklist = decodeJsonStringArray(applied.getString(CHROME_PREF_URL_BLOCKLIST))
        val actualAllowlist = decodeJsonStringArray(applied.getString(CHROME_PREF_URL_ALLOWLIST))
        val accountGuardMatches = if (expectAccountGuard) {
            applied.getInt(CHROME_PREF_BROWSER_SIGNIN, -1) == 2
        } else {
            !applied.containsKey(CHROME_PREF_BROWSER_SIGNIN)
        }
        val expectedExempt = expectedDownloadPolicy.exemptDomainFileTypePairsJson
        val exemptMatches = if (expectedExempt.isNullOrBlank()) {
            !applied.containsKey(CHROME_PREF_EXEMPT_DOMAIN_FILETYPE_PAIRS)
        } else {
            applied.getString(CHROME_PREF_EXEMPT_DOMAIN_FILETYPE_PAIRS) == expectedExempt
        }
        return applied.getInt(CHROME_PREF_INCOGNITO_MODE, -1) == 1 &&
            applied.getString(CHROME_PREF_DOH_MODE) == "off" &&
            applied.getBoolean(CHROME_PREF_SAFE_SEARCH, false) == expectedConfig.forceSafeSearch &&
            applied.getInt(CHROME_PREF_YOUTUBE_RESTRICT, -1) == expectedConfig.youtubeRestrictMode &&
            applied.getInt(CHROME_PREF_SAFE_SITES_FILTER, -1) == 1 &&
            applied.getBoolean(CHROME_PREF_DSP_ENABLED, false) &&
            applied.getString(CHROME_PREF_PROXY_SETTINGS) == CHROME_PROXY_DIRECT_JSON &&
            !applied.getBoolean(CHROME_PREF_TRANSLATE_ENABLED, true) &&
            !applied.getBoolean(CHROME_PREF_TRANSLATOR_API_ALLOWED, true) &&
            !applied.getBoolean(CHROME_PREF_NTP_SUGGESTIONS, true) &&
            !applied.getBoolean(CHROME_PREF_SEARCH_SUGGEST, true) &&
            applied.getInt(CHROME_PREF_SAFE_BROWSING_LEVEL, -1) == 1 &&
            applied.getString(CHROME_PREF_HTTPS_ONLY_MODE) == "force_balanced_enabled" &&
            applied.getInt(CHROME_PREF_DOWNLOAD_RESTRICTIONS, -1) == expectedDownloadPolicy.downloadRestrictions &&
            exemptMatches &&
            applied.getInt(CHROME_PREF_DEFAULT_POPUPS, -1) == 2 &&
            !applied.getBoolean(CHROME_PREF_BUILTIN_DNS_CLIENT, true) &&
            applied.getBoolean(CHROME_PREF_SYNC_DISABLED, false) &&
            accountGuardMatches &&
            actualBlocklist == expectedBlocklist &&
            actualAllowlist == expectedConfig.urlAllowlist
    }

    fun reconcileChromeDownloadRestrictionsIfActive(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return false
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) return false
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        synchronized(chromePolicyLock) {
            val previousBundle = runCatching { dpm.getApplicationRestrictions(admin, CHROME_PACKAGE) }.getOrNull()
            val chromePolicyActive = isChromeRestrictionsBundleActive(previousBundle) ||
                WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(appContext)
            if (!chromePolicyActive) return true
            val config = normalizeConfig(loadChromePolicyConfig(appContext))
            val accountGuardActive =
                WatchdogPreferences.isChromeAccountGuardLockEnabledDirectBoot(appContext) ||
                    isChromeAccountGuardBundleActive(previousBundle)
            val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
            val extraBlocklist = computeMergedHistoryAndCustomUrls(
                appContext = appContext,
                includeHistoryAccountability = historyActive
            )
            val downloadPolicy = computeCurrentChromeDownloadPolicy(appContext)
            val targetBundle = buildChromeRestrictionsBundle(
                config = config,
                includeAccountGuard = accountGuardActive,
                extraBlocklist = extraBlocklist,
                includeHistoryAccountability = historyActive,
                downloadPolicy = downloadPolicy
            )
            return runCatching {
                dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, targetBundle)
                val ok = verifyChromeRestrictionsApplied(
                    dpm = dpm,
                    admin = admin,
                    expectedConfig = config,
                    expectAccountGuard = accountGuardActive,
                    extraBlocklist = extraBlocklist,
                    expectedDownloadPolicy = downloadPolicy
                )
                Log.i(
                    TAG,
                    "reconcileChromeDownloadRestrictionsIfActive: downloadRestrictions=${downloadPolicy.downloadRestrictions}, " +
                        "githubExempt=${downloadPolicy.exemptDomainFileTypePairsJson != null}, verified=$ok"
                )
                ok
            }.getOrDefault(false)
        }
    }

    fun updateChromePolicyConfig(
        context: Context,
        proposedConfig: ChromePolicyConfig
    ): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val proposed = normalizeConfig(proposedConfig)
        synchronized(chromePolicyLock) {
            val current = loadChromePolicyConfig(appContext)
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
            val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
            val liveArmed = if (isOwner && dpm != null && admin != null) {
                isChromeRestrictionsBundleActive(
                    runCatching { dpm.getApplicationRestrictions(admin, CHROME_PACKAGE) }.getOrNull()
                )
            } else {
                false
            }
            val coolingDown =
                CooldownManager.getPendingCooldown(appContext, CooldownManager.LOCK_KEY_CHROME_POLICY) != null
            val webViewLocked = WebViewPolicySyncManager.isWebViewShieldLockedOrCoolingDown(appContext)

            if (liveArmed || coolingDown) {
                if (current.forceSafeSearch && !proposed.forceSafeSearch) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Cannot disable Force Google SafeSearch while Managed Chrome Policy Lock is active."
                    )
                }
                if (proposed.youtubeRestrictMode < current.youtubeRestrictMode) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Cannot lower YouTube Restrict mode while Managed Chrome Policy Lock is active."
                    )
                }
            }
            if (liveArmed || coolingDown || webViewLocked) {
                val guardLabel = if (webViewLocked && !liveArmed && !coolingDown) {
                    "Per-App System WebView Shield"
                } else {
                    "Managed Chrome Policy Lock"
                }
                if (current.allowlistOnlyMode && !proposed.allowlistOnlyMode) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Cannot disable Allowlist-Only Study Mode while $guardLabel is active."
                    )
                }
                if (!proposed.urlBlocklist.toSet().containsAll(current.urlBlocklist)) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Cannot remove URLBlocklist entries while $guardLabel is active."
                    )
                }
                if (!current.urlAllowlist.toSet().containsAll(proposed.urlAllowlist)) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Cannot add new URLAllowlist entries while $guardLabel is active."
                    )
                }
            }

            if (liveArmed) {
                if (dpm == null || admin == null) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "FocusLock is not set as Device Owner"
                    )
                }
                return try {
                    val previousBundle = runCatching {
                        dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                    }.getOrNull() ?: Bundle()
                    val accountGuardActive =
                        WatchdogPreferences.isChromeAccountGuardLockEnabledDirectBoot(appContext)
                    val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
                    val extraBlocklist = computeMergedHistoryAndCustomUrls(
                        appContext = appContext,
                        includeHistoryAccountability = historyActive
                    )
                    val downloadPolicy = computeCurrentChromeDownloadPolicy(appContext)
                    val bundle = buildChromeRestrictionsBundle(
                        config = proposed,
                        includeAccountGuard = accountGuardActive,
                        extraBlocklist = extraBlocklist,
                        includeHistoryAccountability = historyActive,
                        downloadPolicy = downloadPolicy
                    )
                    dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, bundle)
                    val verified = verifyChromeRestrictionsApplied(
                        dpm = dpm,
                        admin = admin,
                        expectedConfig = proposed,
                        expectAccountGuard = accountGuardActive,
                        extraBlocklist = extraBlocklist,
                        expectedDownloadPolicy = downloadPolicy
                    )
                    if (!verified) {
                        runCatching {
                            dpm.setApplicationRestrictions(
                                admin,
                                CHROME_PACKAGE,
                                buildChromeRestrictionsBundle(
                                    config = current,
                                    includeAccountGuard = accountGuardActive,
                                    extraBlocklist = extraBlocklist,
                                    includeHistoryAccountability = historyActive,
                                    downloadPolicy = downloadPolicy
                                )
                            )
                        }
                        BrowserDnsMutationResult(
                            success = false,
                            isArmed = true,
                            errorMessage = "Verification failed after updating Chrome restrictions."
                        )
                    } else {
                        saveChromePolicyConfigLocked(appContext, proposed)
                        var syncNotice: String? = null
                        if (WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext)) {
                            val syncRes = WebViewPolicySyncManager.syncWebViewPolicies(appContext)
                            if (syncRes.success) {
                                syncNotice = "Auto-synced WebView shield to ${syncRes.syncedCount} app(s)."
                            } else {
                                Log.w(TAG, "Auto WebView re-sync failed: ${syncRes.errorMessage}")
                            }
                        }
                        Log.i(
                            TAG,
                            "updateChromePolicyConfig: live-pushed v2 (safeSearch=${proposed.forceSafeSearch}, yt=${proposed.youtubeRestrictMode}, allowlistOnly=${proposed.allowlistOnlyMode}, block=${proposed.urlBlocklist.size}, allow=${proposed.urlAllowlist.size})"
                        )
                        BrowserDnsMutationResult(
                            success = true,
                            isArmed = true,
                            noticeMessage = syncNotice
                        )
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "updateChromePolicyConfig live push failed", e)
                    BrowserDnsMutationResult(
                        success = false,
                        isArmed = liveArmed,
                        errorMessage = "Failed to push Chrome policy update: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    )
                }
            } else {
                val saved = saveChromePolicyConfigLocked(appContext, proposed)
                var syncNotice: String? = null
                if (saved && WatchdogPreferences.isWebViewShieldLockEnabledDirectBoot(appContext)) {
                    val syncRes = WebViewPolicySyncManager.syncWebViewPolicies(appContext)
                    if (syncRes.success) {
                        syncNotice = "Auto-synced WebView shield to ${syncRes.syncedCount} app(s)."
                    }
                }
                return BrowserDnsMutationResult(
                    success = saved,
                    isArmed = false,
                    errorMessage = if (saved) null else "Failed to persist Chrome policy configuration",
                    noticeMessage = syncNotice
                )
            }
        }
    }

    fun setChromePolicyLock(context: Context, enabled: Boolean): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isChromePolicyLockArmed,
                errorMessage = "DevicePolicyManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isChromePolicyLockArmed,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val pm = appContext.packageManager

        synchronized(chromePolicyLock) {
            return if (enabled) {
                if (!isPackageInstalled(pm, CHROME_PACKAGE)) {
                    return BrowserDnsMutationResult(
                        success = false,
                        isArmed = false,
                        errorMessage = "Google Chrome ($CHROME_PACKAGE) is not installed."
                    )
                }
                val config = normalizeConfig(loadChromePolicyConfig(appContext))
                val previousBundle = runCatching {
                    dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                }.getOrNull() ?: Bundle()

                try {
                    val accountGuardActive =
                        WatchdogPreferences.isChromeAccountGuardLockEnabledDirectBoot(appContext)
                    val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
                    val extraBlocklist = computeMergedHistoryAndCustomUrls(
                        appContext = appContext,
                        includeHistoryAccountability = historyActive
                    )
                    val downloadPolicy = computeCurrentChromeDownloadPolicy(appContext)
                    dpm.setApplicationRestrictions(
                        admin,
                        CHROME_PACKAGE,
                        buildChromeRestrictionsBundle(
                            config = config,
                            includeAccountGuard = accountGuardActive,
                            extraBlocklist = extraBlocklist,
                            includeHistoryAccountability = historyActive,
                            downloadPolicy = downloadPolicy
                        )
                    )
                    val verified = verifyChromeRestrictionsApplied(
                        dpm = dpm,
                        admin = admin,
                        expectedConfig = config,
                        expectAccountGuard = accountGuardActive,
                        extraBlocklist = extraBlocklist,
                        expectedDownloadPolicy = downloadPolicy
                    )
                    if (!verified) {
                        runCatching {
                            dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                        }
                        return BrowserDnsMutationResult(
                            success = false,
                            isArmed = isChromeRestrictionsBundleActive(previousBundle),
                            errorMessage = "Chrome managed configuration verification failed."
                        )
                    }
                    saveChromePolicyConfigLocked(appContext, config)
                    WatchdogPreferences.setChromePolicyLockEnabledDirectBoot(appContext, true)
                    SystemPolicyManager.reconcileUserControlDisabledPackagesFromCurrentState(appContext)
                        .onFailure { err ->
                            Log.w(TAG, "setChromePolicyLock(true): reconcileUserControlDisabledPackages warning", err)
                        }
                    Log.i(
                        TAG,
                        "setChromePolicyLock(true): applied & verified v2 (safeSearch=${config.forceSafeSearch}, yt=${config.youtubeRestrictMode}, allowlistOnly=${config.allowlistOnlyMode}, block=${config.urlBlocklist.size}, allow=${config.urlAllowlist.size}, accountGuard=$accountGuardActive)"
                    )
                    BrowserDnsMutationResult(success = true, isArmed = true)
                } catch (e: Exception) {
                    Log.e(TAG, "setChromePolicyLock(true) failed", e)
                    runCatching {
                        dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                    }
                    BrowserDnsMutationResult(
                        success = false,
                        isArmed = isChromeRestrictionsBundleActive(previousBundle),
                        errorMessage = "Failed to arm Chrome policy lock: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    )
                }
            } else {
                try {
                    val previousBundle = runCatching {
                        dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                    }.getOrNull() ?: Bundle()
                    val accountGuardActive =
                        WatchdogPreferences.isChromeAccountGuardLockEnabledDirectBoot(appContext)
                    val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
                    val targetBundle = if (isPackageInstalled(pm, CHROME_PACKAGE)) {
                        buildNonPolicyChromeBundle(
                            appContext = appContext,
                            includeAccountGuard = accountGuardActive,
                            includeHistoryAccountability = historyActive
                        )
                    } else {
                        Bundle()
                    }
                    dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, targetBundle)
                    val remaining = runCatching {
                        dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                    }.getOrNull()
                    val cleared = if (accountGuardActive && isPackageInstalled(pm, CHROME_PACKAGE)) {
                        !isChromeRestrictionsBundleActive(remaining) &&
                            isChromeAccountGuardBundleActive(remaining)
                    } else {
                        !isChromeRestrictionsBundleActive(remaining)
                    }
                    if (!cleared) {
                        return BrowserDnsMutationResult(
                            success = false,
                            isArmed = isChromeRestrictionsBundleActive(remaining),
                            errorMessage = "Chrome restrictions did not clear cleanly."
                        )
                    }
                    WatchdogPreferences.setChromePolicyLockEnabledDirectBoot(appContext, false)
                    SystemPolicyManager.reconcileUserControlDisabledPackagesFromCurrentState(appContext)
                        .onFailure { err ->
                            Log.w(TAG, "setChromePolicyLock(false): reconcileUserControlDisabledPackages warning", err)
                        }
                    Log.i(
                        TAG,
                        "setChromePolicyLock(false): cleared Chrome policy restrictions (accountGuardPreserved=$accountGuardActive)"
                    )
                    BrowserDnsMutationResult(success = true, isArmed = false)
                } catch (e: Exception) {
                    Log.e(TAG, "setChromePolicyLock(false) failed", e)
                    BrowserDnsMutationResult(
                        success = false,
                        isArmed = getBrowserDnsStatus(appContext).isChromePolicyLockArmed,
                        errorMessage = "Failed to unlock Chrome policy lock: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    internal fun isChromeAccountGuardRestrictionsActive(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return false
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) return false
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val bundle = runCatching {
            dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
        }.getOrNull()
        return isChromeAccountGuardBundleActive(bundle)
    }

    internal fun reconcileChromeAccountGuardRestrictions(
        context: Context,
        accountGuardEnabled: Boolean
    ): Result<Boolean> {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return Result.failure(IllegalStateException("DevicePolicyManager unavailable"))
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return Result.failure(IllegalStateException("FocusLock is not set as Device Owner"))
        }
        val pm = appContext.packageManager
        if (!isPackageInstalled(pm, CHROME_PACKAGE)) {
            Log.i(TAG, "reconcileChromeAccountGuardRestrictions($accountGuardEnabled): Chrome not installed, skipping")
            return Result.success(false)
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(chromePolicyLock) {
            val previousBundle = runCatching {
                dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
            }.getOrNull() ?: Bundle()
            val chromePolicyActive =
                WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(appContext) ||
                    isChromeRestrictionsBundleActive(previousBundle)
            val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
            val extraBlocklist = computeMergedHistoryAndCustomUrls(
                appContext = appContext,
                includeHistoryAccountability = historyActive
            )
            val config = if (chromePolicyActive) {
                normalizeConfig(loadChromePolicyConfig(appContext))
            } else {
                null
            }
            val downloadPolicy = computeCurrentChromeDownloadPolicy(appContext)
            val targetBundle = if (chromePolicyActive && config != null) {
                buildChromeRestrictionsBundle(
                    config = config,
                    includeAccountGuard = accountGuardEnabled,
                    extraBlocklist = extraBlocklist,
                    includeHistoryAccountability = historyActive,
                    downloadPolicy = downloadPolicy
                )
            } else {
                buildNonPolicyChromeBundle(
                    appContext = appContext,
                    includeAccountGuard = accountGuardEnabled,
                    includeHistoryAccountability = historyActive
                )
            }
            return try {
                dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, targetBundle)
                val applied = runCatching {
                    dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                }.getOrNull()
                val verified = when {
                    chromePolicyActive && config != null -> verifyChromeRestrictionsApplied(
                        dpm = dpm,
                        admin = admin,
                        expectedConfig = config,
                        expectAccountGuard = accountGuardEnabled,
                        extraBlocklist = extraBlocklist,
                        expectedDownloadPolicy = downloadPolicy
                    )
                    accountGuardEnabled -> isChromeAccountGuardBundleActive(applied)
                    else -> !isChromeAccountGuardBundleActive(applied)
                }
                if (!verified) {
                    runCatching {
                        dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                    }
                    Result.failure(IllegalStateException("Chrome BrowserSignin policy verification failed"))
                } else {
                    Log.i(
                        TAG,
                        "reconcileChromeAccountGuardRestrictions(enabled=$accountGuardEnabled, chromePolicyActive=$chromePolicyActive): applied & verified"
                    )
                    Result.success(accountGuardEnabled)
                }
            } catch (e: Exception) {
                Log.e(TAG, "reconcileChromeAccountGuardRestrictions($accountGuardEnabled) failed", e)
                runCatching {
                    dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                }
                Result.failure(e)
            }
        }
    }

    fun validateDotHostname(input: String): DotHostnameValidation {
        val normalized = input.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) {
            return DotHostnameValidation(false, normalized, "Enter a DNS-over-TLS hostname.")
        }
        if (normalized.contains("://") ||
            normalized.contains('/') ||
            normalized.contains(':') ||
            normalized.contains('?') ||
            normalized.contains('#') ||
            normalized.any { it.isWhitespace() || it.code < 0x20 || it.code >= 0x7F }
        ) {
            return DotHostnameValidation(
                false,
                normalized,
                "Use a bare TLS hostname only (no http://, paths, ports, spaces, or IP literals)."
            )
        }
        if (normalized.length > 253 ||
            normalized.startsWith('.') ||
            normalized.endsWith('.') ||
            normalized.contains("..")
        ) {
            return DotHostnameValidation(
                false,
                normalized,
                "Invalid hostname format (RFC 7858 TLS hostname required)."
            )
        }
        val labels = normalized.split('.')
        if (labels.size < 2) {
            return DotHostnameValidation(
                false,
                normalized,
                "Hostname must contain at least one dot (e.g., family.adguard-dns.com)."
            )
        }
        if (labels.all { label -> label.all { it.isDigit() } } ||
            labels.last().all { it.isDigit() }
        ) {
            return DotHostnameValidation(
                false,
                normalized,
                "Android Private DNS requires a TLS domain hostname, not a bare IP address."
            )
        }
        for (label in labels) {
            if (!DNS_LABEL_REGEX.matches(label)) {
                return DotHostnameValidation(
                    false,
                    normalized,
                    "Invalid DNS label '$label'. Use lowercase letters, digits, and internal hyphens."
                )
            }
        }
        return DotHostnameValidation(true, normalized, null)
    }

    fun savePreferredDnsHost(context: Context, rawHost: String): DotHostnameValidation {
        val appContext = context.applicationContext
        val validation = validateDotHostname(rawHost)
        if (!validation.isValid) return validation
        val status = getBrowserDnsStatus(appContext)
        if (status.isDnsLockArmed ||
            CooldownManager.getPendingCooldown(appContext, CooldownManager.LOCK_KEY_DNS) != null
        ) {
            return DotHostnameValidation(
                false,
                validation.normalizedHost,
                "Unlock Private DNS & VPN Lock before changing the Private DNS hostname."
            )
        }
        WatchdogPreferences.setDnsProviderHostnameDirectBoot(appContext, validation.normalizedHost)
        return validation
    }

    fun armDnsLock(context: Context, requestedHost: String? = null): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "Private DNS lock requires Android 10 (API 29+)"
            )
        }
        val hostCandidate = requestedHost ?: WatchdogPreferences.getDnsProviderHostnameDirectBoot(appContext)
        val validation = validateDotHostname(hostCandidate)
        if (!validation.isValid) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                errorMessage = validation.errorMessage ?: "Invalid DNS-over-TLS hostname."
            )
        }
        val validHost = validation.normalizedHost

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "DevicePolicyManager unavailable"
            )
        val um = appContext.getSystemService(UserManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "UserManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }

        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val preStatus = getBrowserDnsStatus(appContext)
        val hadPrevDnsRestriction = preStatus.privateDnsOwnRestricted
        val hadPrevVpnRestriction = preStatus.vpnOwnRestricted
        val hadPrevNetworkResetRestriction = preStatus.networkResetOwnRestricted

        // Step 1: Try DPM global Private DNS first; fall back to verified manual Settings Private DNS on probe error
        var usedManualFallback = false
        val dnsSetResult = try {
            dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, validHost)
        } catch (e: Exception) {
            Log.e(TAG, "armDnsLock: setGlobalPrivateDnsModeSpecifiedHost($validHost) threw", e)
            val manualLive = readLivePrivateDnsState(appContext, dpm, admin)
            if (manualLive.matchesHost(validHost)) {
                usedManualFallback = true
                DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
            } else {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                    errorMessage = "OS DoT probe failed on this network. Enter $validHost manually in Settings -> Connections -> More connection settings -> Private DNS, then tap arm again to lock & grey it out."
                )
            }
        }

        if (dnsSetResult != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
            val manualLive = readLivePrivateDnsState(appContext, dpm, admin)
            if (manualLive.matchesHost(validHost)) {
                usedManualFallback = true
            } else {
                Log.w(
                    TAG,
                    "armDnsLock($validHost): setGlobalPrivateDnsModeSpecifiedHost failed (code=$dnsSetResult) and manual OS host does not match (liveHost=${manualLive.effectiveLiveHost})"
                )
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                    errorMessage = "OS DoT probe failed on this network. Enter $validHost manually in Settings -> Connections -> More connection settings -> Private DNS, then tap arm again to lock & grey it out."
                )
            }
        }

        // Step 2: Add DISALLOW_CONFIG_PRIVATE_DNS, DISALLOW_CONFIG_VPN, and DISALLOW_NETWORK_RESET; roll back atomically on failure
        try {
            dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_NETWORK_RESET)

            val liveAfter = readLivePrivateDnsState(appContext, dpm, admin)
            val ownRestrictions = dpm.getUserRestrictions(admin)
            val dnsOwnOk = ownRestrictions.getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, false)
            val vpnOwnOk = ownRestrictions.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false)
            val netResetOwnOk = ownRestrictions.getBoolean(UserManager.DISALLOW_NETWORK_RESET, false)
            val dnsEffectiveOk = um.hasUserRestriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            val vpnEffectiveOk = um.hasUserRestriction(UserManager.DISALLOW_CONFIG_VPN)
            val netResetEffectiveOk = um.hasUserRestriction(UserManager.DISALLOW_NETWORK_RESET)
            val hostVerified = liveAfter.matchesHost(validHost)

            val allVerified = hostVerified &&
                dnsOwnOk && vpnOwnOk && netResetOwnOk &&
                dnsEffectiveOk && vpnEffectiveOk && netResetEffectiveOk

            if (!allVerified) {
                rollbackDnsLockOnFailure(
                    appContext = appContext,
                    dpm = dpm,
                    admin = admin,
                    hadPrevDnsRestriction = hadPrevDnsRestriction,
                    hadPrevVpnRestriction = hadPrevVpnRestriction,
                    hadPrevNetworkResetRestriction = hadPrevNetworkResetRestriction,
                    resetToOpportunistic = !usedManualFallback
                )
                val msg = "Verification mismatch after arming Private DNS " +
                    "(mode=${liveAfter.effectiveMode}, host=${liveAfter.effectiveLiveHost}, dnsOwn=$dnsOwnOk, vpnOwn=$vpnOwnOk, netResetOwn=$netResetOwnOk, " +
                    "dnsEff=$dnsEffectiveOk, vpnEff=$vpnEffectiveOk, netResetEff=$netResetEffectiveOk)"
                Log.e(TAG, "armDnsLock($validHost): $msg")
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                    errorMessage = msg
                )
            }

            WatchdogPreferences.setDnsProviderHostnameDirectBoot(appContext, validHost)
            WatchdogPreferences.setDnsLockEnabledDirectBoot(appContext, true)
            if (usedManualFallback) {
                Log.i(TAG, "Armed dns_lock via verified manual Private DNS fallback: $validHost (DISALLOW_NETWORK_RESET=ON)")
            } else {
                Log.i(TAG, "armDnsLock($validHost): Private DNS + VPN + Network Reset lock active and verified")
            }
            return BrowserDnsMutationResult(success = true, isArmed = true)
        } catch (e: Exception) {
            Log.e(TAG, "armDnsLock($validHost): restriction/verify step failed; rolling back", e)
            rollbackDnsLockOnFailure(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                hadPrevDnsRestriction = hadPrevDnsRestriction,
                hadPrevVpnRestriction = hadPrevVpnRestriction,
                hadPrevNetworkResetRestriction = hadPrevNetworkResetRestriction,
                resetToOpportunistic = !usedManualFallback
            )
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                errorMessage = "Private DNS lock failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun rollbackDnsLockOnFailure(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        hadPrevDnsRestriction: Boolean,
        hadPrevVpnRestriction: Boolean,
        hadPrevNetworkResetRestriction: Boolean,
        resetToOpportunistic: Boolean
    ) {
        if (!hadPrevDnsRestriction && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS) }
        }
        if (!hadPrevVpnRestriction) {
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN) }
        }
        if (!hadPrevNetworkResetRestriction) {
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_NETWORK_RESET) }
        }
        if (resetToOpportunistic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { dpm.setGlobalPrivateDnsModeOpportunistic(admin) }
        }
        if (!hadPrevDnsRestriction && !hadPrevVpnRestriction && !hadPrevNetworkResetRestriction) {
            WatchdogPreferences.setDnsLockEnabledDirectBoot(appContext, false)
        }
    }

    fun disarmDnsLock(context: Context): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "Private DNS lock requires Android 10 (API 29+)"
            )
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                errorMessage = "DevicePolicyManager unavailable"
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = getBrowserDnsStatus(appContext).isDnsLockArmed,
                errorMessage = "FocusLock is not set as Device Owner"
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val errors = ArrayList<String>()

        // Always clear restrictions FIRST so Samsung Settings un-greys immediately
        runCatching {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
        }.onFailure { err ->
            Log.e(TAG, "disarmDnsLock: clear DISALLOW_CONFIG_PRIVATE_DNS failed", err)
            errors.add("DISALLOW_CONFIG_PRIVATE_DNS: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        runCatching {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN)
        }.onFailure { err ->
            Log.e(TAG, "disarmDnsLock: clear DISALLOW_CONFIG_VPN failed", err)
            errors.add("DISALLOW_CONFIG_VPN: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        runCatching {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_NETWORK_RESET)
        }.onFailure { err ->
            Log.e(TAG, "disarmDnsLock: clear DISALLOW_NETWORK_RESET failed", err)
            errors.add("DISALLOW_NETWORK_RESET: ${err.localizedMessage ?: err.javaClass.simpleName}")
        }

        val resetCode = runCatching {
            dpm.setGlobalPrivateDnsModeOpportunistic(admin)
        }.getOrElse { err ->
            Log.w(TAG, "disarmDnsLock: setGlobalPrivateDnsModeOpportunistic threw (non-blocking)", err)
            -1
        }
        if (resetCode != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR && resetCode != -1) {
            Log.w(TAG, "disarmDnsLock: setGlobalPrivateDnsModeOpportunistic returned code=$resetCode (non-blocking)")
        }

        val verified = getBrowserDnsStatus(appContext)
        val restrictionsCleared = !verified.isDnsLockArmed
        if (restrictionsCleared) {
            WatchdogPreferences.setDnsLockEnabledDirectBoot(appContext, false)
        } else {
            errors.add("Private DNS, VPN, or Network Reset restriction remained active")
        }

        val errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        Log.i(
            TAG,
            "disarmDnsLock: restrictionsCleared=$restrictionsCleared, mode=${verified.livePrivateDnsMode}, error=${errorSummary ?: "none"}"
        )
        return BrowserDnsMutationResult(
            success = restrictionsCleared && errors.isEmpty(),
            isArmed = !restrictionsCleared,
            errorMessage = errorSummary
        )
    }

    internal fun mergeHistoryAccountabilityBlocklist(existingRules: List<String>): List<String> {
        val reservedForRequired = HISTORY_ACCOUNTABILITY_URL_BLOCKLIST.size
        val maxExisting = (MAX_CHROME_URL_RULES - reservedForRequired).coerceAtLeast(0)
        val merged = LinkedHashSet<String>(MAX_CHROME_URL_RULES.coerceAtMost(256))
        for (raw in existingRules) {
            if (merged.size >= maxExisting) break
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.lowercase(Locale.US) in HISTORY_ACCOUNTABILITY_PROTECTED_URLS) continue
            merged.add(trimmed)
        }
        for (required in HISTORY_ACCOUNTABILITY_URL_BLOCKLIST) {
            if (merged.size >= MAX_CHROME_URL_RULES) break
            if (required.lowercase(Locale.US) in HISTORY_ACCOUNTABILITY_PROTECTED_URLS) continue
            merged.add(required)
        }
        return merged.toList()
    }

    private fun readBundleBlocklist(bundle: Bundle?): List<String> {
        if (bundle == null || bundle.isEmpty) return emptyList()
        val fromJson = decodeJsonStringArray(bundle.getString(CHROME_PREF_URL_BLOCKLIST))
        if (fromJson.isNotEmpty()) return fromJson
        return bundle.getStringArray(CHROME_PREF_URL_BLOCKLIST)
            ?.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: emptyList()
    }

    private fun isHistoryAccountabilityBundleActive(
        bundle: Bundle?,
        requireAllUrls: Boolean = false
    ): Boolean {
        if (bundle == null || bundle.isEmpty) return false
        val historySaved = bundle.containsKey(CHROME_PREF_SAVING_HISTORY_DISABLED) &&
            !bundle.getBoolean(CHROME_PREF_SAVING_HISTORY_DISABLED, true)
        val deleteBlocked = bundle.containsKey(CHROME_PREF_ALLOW_DELETING_HISTORY) &&
            !bundle.getBoolean(CHROME_PREF_ALLOW_DELETING_HISTORY, true)
        val incognitoBlocked = bundle.getInt(CHROME_PREF_INCOGNITO_MODE, -1) == 1
        val guestBlocked = bundle.containsKey(CHROME_PREF_GUEST_MODE_ENABLED) &&
            !bundle.getBoolean(CHROME_PREF_GUEST_MODE_ENABLED, true)
        if (!historySaved || !deleteBlocked || !incognitoBlocked || !guestBlocked) return false
        val currentRules = readBundleBlocklist(bundle).mapTo(HashSet()) { it.lowercase(Locale.US) }
        val expected = if (requireAllUrls) {
            HISTORY_ACCOUNTABILITY_URL_BLOCKLIST
        } else {
            HISTORY_ACCOUNTABILITY_CORE_URLS
        }
        return expected.all { it.lowercase(Locale.US) in currentRules }
    }

    fun getHistoryAccountabilityLockState(context: Context): HistoryAccountabilityLockState {
        val appContext = context.applicationContext
        // Gracefully clean up any stale M17C standalone History timer timestamps on upgrade
        WatchdogPreferences.clearLegacyHistoryLockTimerDirectBoot(appContext)
        val armed = isHistoryAccountabilityLockActive(appContext)
        val coreRemainingMs = WatchdogPreferences.getCoreTimerRemainingMsDirectBoot(appContext)
        val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
            appContext,
            CooldownManager.LOCK_KEY_HISTORY_ACCOUNTABILITY
        )
        return HistoryAccountabilityLockState(
            isPolicyArmed = armed,
            isCoreTimerArmed = coreRemainingMs > 0L,
            coreTimerRemainingMs = coreRemainingMs,
            isCardLockArmed = cardLockArmed
        )
    }

    private fun persistHistoryLockDirectBoot(
        appContext: Context,
        enabled: Boolean
    ) {
        WatchdogPreferences.getDirectBootSharedPreferences(appContext).edit()
            .putBoolean(WatchdogPreferences.DE_KEY_HISTORY_ACCOUNTABILITY_LOCK_ENABLED, enabled)
            .remove(WatchdogPreferences.DE_KEY_HISTORY_LOCK_BOOT_COUNT)
            .remove(WatchdogPreferences.DE_KEY_HISTORY_LOCK_TARGET_ELAPSED_MS)
            .remove(WatchdogPreferences.DE_KEY_HISTORY_LOCK_TARGET_WALL_MS)
            .remove(WatchdogPreferences.DE_KEY_HISTORY_LOCK_STARTED_WALL_MS)
            .remove(WatchdogPreferences.DE_KEY_HISTORY_LOCK_DURATION_MS)
            .commit()
    }

    fun isHistoryAccountabilityLockActive(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!AppSuspensionManager.isDeviceOwner(appContext)) return false
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) return false
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val bundle = runCatching {
            dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
        }.getOrNull()
        return isHistoryAccountabilityBundleActive(bundle, requireAllUrls = false)
    }

    fun applyHistoryAccountabilityLock(context: Context): BrowserDnsMutationResult =
        setHistoryAccountabilityLock(context, enabled = true)

    fun setHistoryAccountabilityLock(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "DevicePolicyManager unavailable."
            )
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "FocusLock is not set as Device Owner."
            )
        }
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = "Google Chrome (com.android.chrome) is not installed."
            )
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(chromePolicyLock) {
            WatchdogPreferences.clearLegacyHistoryLockTimerDirectBoot(appContext)
            val previousBundle = runCatching {
                dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
            }.getOrNull() ?: Bundle()
            val wasArmed = isHistoryAccountabilityBundleActive(previousBundle, requireAllUrls = false)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
                appContext,
                CooldownManager.LOCK_KEY_HISTORY_ACCOUNTABILITY
            )

            val toggleDecision = ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = wasArmed,
                requestedEnabled = enabled,
                cardCooldownLockArmed = cardLockArmed,
                coreTimerArmed = coreTimerArmed,
                forceEmergencyClear = forceEmergencyClear
            )
            if (toggleDecision == ShieldMutationDecision.REJECT_LOCKED) {
                val reason = ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = true,
                    errorMessage = "History Accountability is LOCKED ON ($reason)."
                )
            }

            val targetBundle = Bundle(previousBundle)
            val chromePolicyActive = isChromeRestrictionsBundleActive(previousBundle) ||
                WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(appContext)
            val mergedDomainUrls = computeMergedHistoryAndCustomUrls(
                appContext = appContext,
                includeHistoryAccountability = enabled
            )

            if (enabled) {
                targetBundle.putBoolean(CHROME_PREF_SAVING_HISTORY_DISABLED, false)
                targetBundle.putBoolean(CHROME_PREF_ALLOW_DELETING_HISTORY, false)
                targetBundle.putInt(CHROME_PREF_INCOGNITO_MODE, 1)
                targetBundle.putBoolean(CHROME_PREF_GUEST_MODE_ENABLED, false)
                val finalRules = if (chromePolicyActive) {
                    buildEffectiveChromeBlocklist(
                        config = loadChromePolicyConfig(appContext),
                        extraBlocklist = mergedDomainUrls
                    )
                } else {
                    mergedDomainUrls
                }
                targetBundle.putString(CHROME_PREF_URL_BLOCKLIST, encodeJsonStringArray(finalRules))
            } else {
                targetBundle.remove(CHROME_PREF_SAVING_HISTORY_DISABLED)
                targetBundle.remove(CHROME_PREF_ALLOW_DELETING_HISTORY)
                targetBundle.remove(CHROME_PREF_GUEST_MODE_ENABLED)
                val keepIncognito =
                    WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(appContext) ||
                        WatchdogPreferences.isChromeAccountGuardLockEnabledDirectBoot(appContext) ||
                        isChromeRestrictionsBundleActive(previousBundle) ||
                        isChromeAccountGuardBundleActive(previousBundle)
                if (!keepIncognito) {
                    targetBundle.remove(CHROME_PREF_INCOGNITO_MODE)
                }
                val finalRules = if (chromePolicyActive) {
                    buildEffectiveChromeBlocklist(
                        config = loadChromePolicyConfig(appContext),
                        extraBlocklist = mergedDomainUrls
                    )
                } else {
                    mergedDomainUrls
                }
                if (finalRules.isEmpty() && !chromePolicyActive) {
                    targetBundle.remove(CHROME_PREF_URL_BLOCKLIST)
                } else {
                    targetBundle.putString(CHROME_PREF_URL_BLOCKLIST, encodeJsonStringArray(finalRules))
                }
            }

            return try {
                dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, targetBundle)
                val applied = runCatching {
                    dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
                }.getOrNull()
                val activeNow = isHistoryAccountabilityBundleActive(applied, requireAllUrls = enabled)
                if (activeNow != enabled) {
                    runCatching {
                        dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                    }
                    BrowserDnsMutationResult(
                        success = false,
                        isArmed = wasArmed,
                        errorMessage = if (enabled) {
                            "History Accountability Lock verification failed."
                        } else {
                            "Failed to verify History Accountability Lock removal."
                        }
                    )
                } else {
                    persistHistoryLockDirectBoot(appContext = appContext, enabled = enabled)
                    Log.i(TAG, "setHistoryAccountabilityLock($enabled): applied & verified")
                    BrowserDnsMutationResult(
                        success = true,
                        isArmed = enabled,
                        noticeMessage = if (enabled) {
                            if (coreTimerArmed) {
                                "History Accountability ON (LOCKED ON until Core Timer expires)."
                            } else {
                                "History Accountability ON (Chrome, Google App & GMS guarded)."
                            }
                        } else {
                            "History Accountability OFF."
                        }
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "setHistoryAccountabilityLock($enabled) failed", e)
                runCatching {
                    dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                }
                BrowserDnsMutationResult(
                    success = false,
                    isArmed = wasArmed,
                    errorMessage = "History Accountability Lock failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                )
            }
        }
    }

    fun getCustomUrlBlocklistState(context: Context): CustomUrlBlocklistState {
        val appContext = context.applicationContext
        return CustomUrlBlocklistState(
            adultGameHubsEnabled = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext),
            customEntries = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext),
            isCoreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext),
            isCardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
                appContext,
                CooldownManager.LOCK_KEY_URL_BLOCKLIST
            )
        )
    }

    fun setAdultGameHubsPreset(
        context: Context,
        enabled: Boolean,
        forceEmergencyClear: Boolean = false
    ): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(false, false, "DevicePolicyManager unavailable.")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(false, false, "FocusLock is not set as Device Owner.")
        }
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) {
            return BrowserDnsMutationResult(false, false, "Google Chrome ($CHROME_PACKAGE) is not installed.")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(chromePolicyLock) {
            val currentEnabled = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext)
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
                appContext,
                CooldownManager.LOCK_KEY_URL_BLOCKLIST
            )
            val decision = ShieldCardLockMath.evaluateToggle(
                currentlyEnabled = currentEnabled,
                requestedEnabled = enabled,
                cardCooldownLockArmed = cardLockArmed,
                coreTimerArmed = coreTimerArmed,
                forceEmergencyClear = forceEmergencyClear
            )
            if (decision == ShieldMutationDecision.REJECT_LOCKED) {
                val reason = ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = true,
                    errorMessage = "Adult-Game Hubs preset is LOCKED ON ($reason)."
                )
            }
            val currentCustom = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext)
            val lockedNow = ShieldCardLockMath.isEffectivelyLocked(cardLockArmed, coreTimerArmed)
            return applyCustomUrlBlocklistLocked(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                nextPresetEnabled = enabled,
                nextCustomEntries = currentCustom,
                successNotice = if (enabled) {
                    if (lockedNow) {
                        "Adult-Game Hubs ON (${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} domains · LOCKED ON)."
                    } else {
                        "Adult-Game Hubs ON (${UrlBlocklistMath.ADULT_GAME_HUB_DOMAINS.size} domains pushed to Chrome)."
                    }
                } else {
                    "Adult-Game Hubs preset OFF."
                }
            )
        }
    }

    fun addCustomUrlBlocklistEntry(
        context: Context,
        rawEntry: String
    ): BrowserDnsMutationResult {
        val validation = UrlBlocklistMath.normalizeAndValidateEntry(rawEntry)
        val normalized = validation.normalized
        if (!validation.valid || normalized == null) {
            return BrowserDnsMutationResult(
                success = false,
                isArmed = false,
                errorMessage = validation.errorMessage ?: "Invalid URL pattern."
            )
        }
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(false, false, "DevicePolicyManager unavailable.")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(false, false, "FocusLock is not set as Device Owner.")
        }
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) {
            return BrowserDnsMutationResult(false, false, "Google Chrome ($CHROME_PACKAGE) is not installed.")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(chromePolicyLock) {
            val currentPreset = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext)
            val currentCustom = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext)
            if (currentCustom.any { it.equals(normalized, ignoreCase = true) }) {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = currentCustom.isNotEmpty() || currentPreset,
                    errorMessage = "'$normalized' is already in the custom blocklist."
                )
            }
            if (currentCustom.size >= UrlBlocklistMath.DEFAULT_MAX_ENTRIES) {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = true,
                    errorMessage = "Custom URL blocklist limit reached (${UrlBlocklistMath.DEFAULT_MAX_ENTRIES})."
                )
            }
            val nextCustom = currentCustom + normalized
            return applyCustomUrlBlocklistLocked(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                nextPresetEnabled = currentPreset,
                nextCustomEntries = nextCustom,
                successNotice = "Blocked '$normalized' in Chrome URLBlocklist."
            )
        }
    }

    fun removeCustomUrlBlocklistEntry(
        context: Context,
        entry: String,
        forceEmergencyClear: Boolean = false
    ): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            ?: return BrowserDnsMutationResult(false, false, "DevicePolicyManager unavailable.")
        if (!AppSuspensionManager.isDeviceOwner(appContext)) {
            return BrowserDnsMutationResult(false, false, "FocusLock is not set as Device Owner.")
        }
        if (!isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)) {
            return BrowserDnsMutationResult(false, false, "Google Chrome ($CHROME_PACKAGE) is not installed.")
        }
        val admin = AppSuspensionManager.getAdminComponent(appContext)

        synchronized(chromePolicyLock) {
            val coreTimerArmed = WatchdogPreferences.isCoreTimerArmedDirectBoot(appContext)
            val cardLockArmed = WatchdogPreferences.isShieldCardLockArmedDirectBoot(
                appContext,
                CooldownManager.LOCK_KEY_URL_BLOCKLIST
            )
            if (!ShieldCardLockMath.canRemoveUrlRule(cardLockArmed, coreTimerArmed, forceEmergencyClear)) {
                val reason = ShieldCardLockMath.lockReasonLabel(cardLockArmed, coreTimerArmed)
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = true,
                    errorMessage = "Removals are LOCKED ($reason)."
                )
            }
            val currentPreset = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext)
            val currentCustom = WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext)
            val trimmed = entry.trim()
            val nextCustom = currentCustom.filterNot { it.equals(trimmed, ignoreCase = true) }
            if (nextCustom.size == currentCustom.size) {
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = currentCustom.isNotEmpty() || currentPreset,
                    errorMessage = "'$trimmed' not found in custom blocklist."
                )
            }
            return applyCustomUrlBlocklistLocked(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                nextPresetEnabled = currentPreset,
                nextCustomEntries = nextCustom,
                successNotice = "Removed '$trimmed' from Chrome URLBlocklist."
            )
        }
    }

    fun clearCustomUrlBlocklistForEmergencyRecovery(context: Context): BrowserDnsMutationResult {
        val appContext = context.applicationContext
        synchronized(chromePolicyLock) {
            val clearedPrefs = WatchdogPreferences.clearCustomUrlBlocklistDirectBoot(appContext)
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
            if (!AppSuspensionManager.isDeviceOwner(appContext) ||
                dpm == null ||
                !isPackageInstalled(appContext.packageManager, CHROME_PACKAGE)
            ) {
                return BrowserDnsMutationResult(
                    success = clearedPrefs,
                    isArmed = false,
                    noticeMessage = "Cleared custom URL blocklist preferences."
                )
            }
            val admin = AppSuspensionManager.getAdminComponent(appContext)
            return applyCustomUrlBlocklistLocked(
                appContext = appContext,
                dpm = dpm,
                admin = admin,
                nextPresetEnabled = false,
                nextCustomEntries = emptyList(),
                successNotice = "Cleared custom URL blocklist & Adult-Game Hubs preset."
            )
        }
    }

    private fun applyCustomUrlBlocklistLocked(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        nextPresetEnabled: Boolean,
        nextCustomEntries: List<String>,
        successNotice: String
    ): BrowserDnsMutationResult {
        val previousBundle = runCatching {
            dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
        }.getOrNull() ?: Bundle()
        val chromePolicyActive = isChromeRestrictionsBundleActive(previousBundle) ||
            WatchdogPreferences.isChromePolicyLockEnabledDirectBoot(appContext)
        val historyActive = isHistoryAccountabilityActiveForMerge(appContext, previousBundle)
        val mergedDomainUrls = computeMergedHistoryAndCustomUrls(
            appContext = appContext,
            includeHistoryAccountability = historyActive,
            adultGameHubsOverride = nextPresetEnabled,
            customEntriesOverride = nextCustomEntries
        )
        val targetBundle = Bundle(previousBundle)
        val expectedBlocklist = if (chromePolicyActive) {
            buildEffectiveChromeBlocklist(
                config = loadChromePolicyConfig(appContext),
                extraBlocklist = mergedDomainUrls
            )
        } else {
            mergedDomainUrls
        }

        if (expectedBlocklist.isEmpty() && !chromePolicyActive) {
            targetBundle.remove(CHROME_PREF_URL_BLOCKLIST)
        } else {
            targetBundle.putString(CHROME_PREF_URL_BLOCKLIST, encodeJsonStringArray(expectedBlocklist))
        }

        return try {
            dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, targetBundle)
            val applied = runCatching {
                dpm.getApplicationRestrictions(admin, CHROME_PACKAGE)
            }.getOrNull()
            val actualBlocklist = readBundleBlocklist(applied)
            if (actualBlocklist != expectedBlocklist) {
                runCatching {
                    dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
                }
                return BrowserDnsMutationResult(
                    success = false,
                    isArmed = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext) ||
                        WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext).isNotEmpty(),
                    errorMessage = "Chrome URLBlocklist verification failed."
                )
            }
            val savedPreset = WatchdogPreferences.setAdultGameHubsEnabledDirectBoot(appContext, nextPresetEnabled)
            val savedCustom = WatchdogPreferences.setCustomUrlBlocklistDirectBoot(appContext, nextCustomEntries)
            if (!savedPreset || !savedCustom) {
                Log.e(TAG, "applyCustomUrlBlocklistLocked: DE prefs commit failed (preset=$savedPreset, custom=$savedCustom)")
            }
            Log.i(
                TAG,
                "applyCustomUrlBlocklistLocked: applied & verified (preset=$nextPresetEnabled, custom=${nextCustomEntries.size}, totalChromeRules=${expectedBlocklist.size})"
            )
            BrowserDnsMutationResult(
                success = true,
                isArmed = nextPresetEnabled || nextCustomEntries.isNotEmpty(),
                noticeMessage = successNotice
            )
        } catch (e: Exception) {
            Log.e(TAG, "applyCustomUrlBlocklistLocked failed", e)
            runCatching {
                dpm.setApplicationRestrictions(admin, CHROME_PACKAGE, previousBundle)
            }
            BrowserDnsMutationResult(
                success = false,
                isArmed = WatchdogPreferences.isAdultGameHubsEnabledDirectBoot(appContext) ||
                    WatchdogPreferences.getCustomUrlBlocklistDirectBoot(appContext).isNotEmpty(),
                errorMessage = "Chrome URLBlocklist update failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
            )
        }
    }
}
