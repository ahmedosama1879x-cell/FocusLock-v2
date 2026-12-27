package com.focuslock.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.Log
import com.focuslock.app.domain.DetoxHomePinStatus
import com.focuslock.app.domain.DigitalDetoxLauncherMath
import com.focuslock.app.domain.HomeCandidate

/**
 * Device Owner helper managing `.DigitalDetoxHomeAlias` as a temporary native Home launcher
 * during Digital Detox and automatically snapshotting + restoring the user's exact original
 * Home launcher on `00:00` expiry or emergency recovery.
 */
object DigitalDetoxLauncherHelper {

    private const val TAG = DigitalDetoxManager.TAG
    const val DETOX_HOME_ALIAS_CLASS = DigitalDetoxLauncherMath.DETOX_HOME_ALIAS_CLASS
    const val ACTION_DETOX_OVERLAY_CLOSE = "com.focuslock.app.action.DETOX_OVERLAY_CLOSE"

    @Volatile private var overlayVisible: Boolean = false

    fun setOverlayVisible(visible: Boolean) { overlayVisible = visible }
    fun isOverlayVisible(): Boolean = overlayVisible

    fun getDetoxHomeAliasComponent(context: Context): ComponentName =
        ComponentName(context.applicationContext.packageName, DETOX_HOME_ALIAS_CLASS)

    fun isDetoxHomeAliasEnabled(context: Context): Boolean = runCatching {
        val appContext = context.applicationContext
        appContext.packageManager.getComponentEnabledSetting(getDetoxHomeAliasComponent(appContext)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    fun getDetoxHomePinStatus(context: Context): DetoxHomePinStatus {
        val appContext = context.applicationContext
        val resolved = resolveHomeCandidate(appContext.packageManager, buildHomeIntent())
        return DigitalDetoxLauncherMath.evaluateHomePinStatus(
            resolvedDefault = resolved,
            expectedPackage = appContext.packageName,
            expectedClass = DETOX_HOME_ALIAS_CLASS
        )
    }

    fun isDetoxHomePinActive(context: Context): Boolean = getDetoxHomePinStatus(context).isActive

    fun getRestoredHomePinnedComponent(context: Context): String? =
        DigitalDetoxStore.readRestoredHomePinnedComponent(context.applicationContext)

    fun captureOriginalHomeComponent(context: Context): ComponentName? {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val homeIntent = buildHomeIntent()
        val selected = DigitalDetoxLauncherMath.selectOriginalHomeComponent(
            resolvedDefault = resolveHomeCandidate(pm, homeIntent),
            queryCandidates = queryHomeCandidates(pm, homeIntent, includeDisabled = false),
            existingSaved = DigitalDetoxStore.readOriginalHomeComponent(appContext)
        ) ?: return null
        DigitalDetoxStore.writeOriginalHomeComponent(appContext, selected)
        Log.i(TAG, "captureOriginalHomeComponent: saved=$selected")
        return ComponentName.unflattenFromString(selected)
    }

    fun activateTemporaryDetoxLauncher(context: Context): Boolean {
        val appContext = context.applicationContext
        captureOriginalHomeComponent(appContext)
        val pinned = enableAndPinDetoxAlias(appContext)
        DigitalDetoxManager.launchOverlayActivity(appContext)
        return pinned
    }

    fun reassertTemporaryDetoxLauncher(context: Context): Boolean {
        val appContext = context.applicationContext
        if (DigitalDetoxStore.readOriginalHomeComponent(appContext).isNullOrBlank()) {
            captureOriginalHomeComponent(appContext)
        }
        return enableAndPinDetoxAlias(appContext)
    }

    fun restoreOriginalLauncher(context: Context, launchHomeIfOverlayVisible: Boolean = true): Boolean {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val wasVisible = overlayVisible
        val homeIntent = buildHomeIntent()
        val beforeResolved = resolveHomeCandidate(pm, homeIntent)?.flatten() ?: "unset"

        val savedFlattened = DigitalDetoxStore.readOriginalHomeComponent(appContext)
        val savedValid = isFlattenedHomeInstalledAndEnabled(pm, savedFlattened)
        val fallbackFlattened = if (savedValid) null else findFallbackHomeFlattened(pm)
        val plan = DigitalDetoxLauncherMath.computeExpiryRestorePlan(
            savedOriginalHomeComponent = savedFlattened,
            isSavedComponentInstalledAndEnabled = savedValid,
            fallbackInstalledHomeComponent = fallbackFlattened,
            isOverlayCurrentlyVisible = wasVisible && launchHomeIfOverlayVisible
        )

        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(appContext, DeviceOwnerReceiver::class.java)
        val isOwner = dpm != null && runCatching { dpm.isDeviceOwnerApp(appContext.packageName) }.getOrDefault(false)
        val launcherLockArmed = WatchdogPreferences.isLauncherLockEnabledDirectBoot(appContext)

        if (plan.clearFocusLockPreferred && isOwner && dpm != null) {
            clearCompetingHomePins(appContext, dpm, admin, savedFlattened)
        }
        if (plan.disableDetoxHomeAlias) {
            runCatching {
                pm.setComponentEnabledSetting(
                    getDetoxHomeAliasComponent(appContext),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }.onFailure { Log.w(TAG, "restoreOriginalLauncher: disable alias failed", it) }
        }

        var restoredPinned = false
        val restoreComp = plan.restoreComponentFlattened?.let { ComponentName.unflattenFromString(it) }
        if (isOwner && dpm != null) {
            if (launcherLockArmed &&
                (restoreComp == null || restoreComp.packageName != SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE)
            ) {
                restoredPinned = runCatching { SystemPolicyManager.setLauncherLock(appContext, true).success }.getOrDefault(false)
                DigitalDetoxStore.writeRestoredHomePinnedComponent(appContext, null)
            } else if (restoreComp != null) {
                restoredPinned = runCatching {
                    dpm.addPersistentPreferredActivity(admin, buildHomeIntentFilter(), restoreComp)
                    true
                }.onFailure { Log.w(TAG, "restoreOriginalLauncher: re-pinning $restoreComp failed", it) }
                    .getOrDefault(false)
                val ownedByLauncherLock = launcherLockArmed && restoreComp.packageName == SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE
                DigitalDetoxStore.writeRestoredHomePinnedComponent(
                    appContext,
                    if (restoredPinned && !ownedByLauncherLock) restoreComp.flattenToString() else null
                )
            }
        }

        if (plan.finishOverlayActivity) {
            runCatching { appContext.sendBroadcast(Intent(ACTION_DETOX_OVERLAY_CLOSE).setPackage(appContext.packageName)) }
        }
        if (plan.launchHomeComponentFlattened != null || (wasVisible && launchHomeIfOverlayVisible)) {
            launchRestoredHome(appContext, plan.launchHomeComponentFlattened)
        }
        val afterResolved = resolveHomeCandidate(pm, homeIntent)?.flatten() ?: "unset"
        Log.i(TAG, "restoreOriginalLauncher: before=$beforeResolved, after=$afterResolved, restoredPinned=$restoredPinned, launcherLock=$launcherLockArmed, wasVisible=$wasVisible")
        return restoredPinned
    }

    fun releasePinnedOriginalLauncher(context: Context): Pair<Boolean, String> {
        val appContext = context.applicationContext
        if (DigitalDetoxManager.isActive(appContext)) {
            return false to "Cannot release Home default while Digital Detox is active."
        }
        val pinned = DigitalDetoxStore.readRestoredHomePinnedComponent(appContext)
            ?: return false to "No restored Home default pin is active."
        val comp = ComponentName.unflattenFromString(pinned) ?: run {
            DigitalDetoxStore.writeRestoredHomePinnedComponent(appContext, null)
            DigitalDetoxStore.notifyStateChanged()
            return false to "Cleared invalid Home pin metadata."
        }
        if (comp.packageName == SystemPolicyManager.FOCUS_LAUNCHER_PACKAGE &&
            WatchdogPreferences.isLauncherLockEnabledDirectBoot(appContext)
        ) {
            DigitalDetoxStore.writeRestoredHomePinnedComponent(appContext, null)
            DigitalDetoxStore.notifyStateChanged()
            return false to "Launcher Lock owns Focus Launcher — unlock Launcher Lock first."
        }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(appContext, DeviceOwnerReceiver::class.java)
        if (dpm == null || !runCatching { dpm.isDeviceOwnerApp(appContext.packageName) }.getOrDefault(false)) {
            return false to "FocusLock is not set as Device Owner."
        }
        return runCatching {
            dpm.clearPackagePersistentPreferredActivities(admin, comp.packageName)
            DigitalDetoxStore.writeRestoredHomePinnedComponent(appContext, null)
            DigitalDetoxStore.notifyStateChanged()
            Log.i(TAG, "releasePinnedOriginalLauncher: released ${comp.packageName}")
            true to "Released Home default (${comp.packageName})."
        }.getOrElse { err ->
            Log.w(TAG, "releasePinnedOriginalLauncher failed", err)
            false to "Failed releasing Home default: ${err.localizedMessage ?: err.javaClass.simpleName}"
        }
    }

    fun launchRestoredHome(context: Context, preferredFlattened: String? = null) {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val target = (preferredFlattened ?: DigitalDetoxStore.readOriginalHomeComponent(appContext))
            ?.takeIf { isFlattenedHomeInstalledAndEnabled(pm, it) }
            ?.let { ComponentName.unflattenFromString(it) }
        val launched = target != null && runCatching {
            appContext.startActivity(buildHomeIntent().apply { component = target; addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            true
        }.getOrDefault(false)
        if (!launched) {
            runCatching { appContext.startActivity(buildHomeIntent().apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
                .onFailure { Log.w(TAG, "launchRestoredHome fallback failed", it) }
        }
    }

    private fun enableAndPinDetoxAlias(appContext: Context): Boolean {
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java) ?: return false
        if (!runCatching { dpm.isDeviceOwnerApp(appContext.packageName) }.getOrDefault(false)) return false
        val pm = appContext.packageManager
        val alias = getDetoxHomeAliasComponent(appContext)
        val admin = ComponentName(appContext, DeviceOwnerReceiver::class.java)
        val homeIntent = buildHomeIntent()
        val beforeResolved = resolveHomeCandidate(pm, homeIntent)?.flatten() ?: "unset"
        return runCatching {
            val savedOriginal = DigitalDetoxStore.readOriginalHomeComponent(appContext)
            val cleared = clearCompetingHomePins(appContext, dpm, admin, savedOriginal)
            pm.setComponentEnabledSetting(
                alias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP
            )
            dpm.addPersistentPreferredActivity(admin, buildHomeIntentFilter(), alias)
            DigitalDetoxStore.writeRestoredHomePinnedComponent(appContext, null)
            val status = getDetoxHomePinStatus(appContext)
            Log.i(
                TAG,
                "activateTemporaryDetoxLauncher: before=$beforeResolved, cleared=${cleared.size}$cleared, after=${status.resolvedComponent}, pinActive=${status.isActive}"
            )
            status.isActive
        }.onFailure { Log.w(TAG, "activateTemporaryDetoxLauncher failed (before=$beforeResolved)", it) }
            .getOrDefault(false)
    }

    private fun clearCompetingHomePins(
        appContext: Context,
        dpm: DevicePolicyManager,
        admin: ComponentName,
        originalHomeFlattened: String?
    ): Set<String> {
        val candidates = queryHomeCandidates(appContext.packageManager, buildHomeIntent(), includeDisabled = true)
        val pkgsToClear = DigitalDetoxLauncherMath.computeCompetingHomePackagesToClear(
            focusLockPackage = appContext.packageName,
            originalHomeFlattened = originalHomeFlattened,
            installedHomeCandidates = candidates,
            extraPinnedComponents = listOf(DigitalDetoxStore.readRestoredHomePinnedComponent(appContext))
        )
        for (pkg in pkgsToClear) {
            runCatching { dpm.clearPackagePersistentPreferredActivities(admin, pkg) }
                .onFailure { Log.w(TAG, "clearCompetingHomePins: failed for $pkg", it) }
        }
        return pkgsToClear
    }

    private fun buildHomeIntent(): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    private fun buildHomeIntentFilter(): IntentFilter = IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        addCategory(Intent.CATEGORY_DEFAULT)
    }

    private fun resolveHomeCandidate(pm: PackageManager, homeIntent: Intent): HomeCandidate? {
        val info: ResolveInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrNull()
        val ai = info?.activityInfo ?: return null
        return HomeCandidate(ai.packageName, ai.name)
    }

    private fun queryHomeCandidates(pm: PackageManager, homeIntent: Intent, includeDisabled: Boolean): List<HomeCandidate> =
        runCatching {
            val flags = if (includeDisabled) {
                PackageManager.MATCH_ALL or PackageManager.MATCH_DISABLED_COMPONENTS
            } else {
                PackageManager.MATCH_ALL
            }
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(homeIntent, flags)
            }
            infos.mapNotNull { ri -> ri.activityInfo?.let { HomeCandidate(it.packageName, it.name) } }
        }.getOrDefault(emptyList())

    private fun isFlattenedHomeInstalledAndEnabled(pm: PackageManager, flattened: String?): Boolean {
        if (flattened.isNullOrBlank() || DigitalDetoxLauncherMath.isIgnoredFlattenedComponent(flattened)) return false
        val comp = ComponentName.unflattenFromString(flattened.trim()) ?: return false
        return runCatching {
            val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getActivityInfo(comp, PackageManager.ComponentInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getActivityInfo(comp, 0)
            }
            if (!ai.enabled || !ai.applicationInfo.enabled) return@runCatching false
            val state = pm.getComponentEnabledSetting(comp)
            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        }.getOrDefault(false)
    }

    private fun findFallbackHomeFlattened(pm: PackageManager): String? =
        DigitalDetoxLauncherMath.selectOriginalHomeComponent(null, queryHomeCandidates(pm, buildHomeIntent(), includeDisabled = false))
}
