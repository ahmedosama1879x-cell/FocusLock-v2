package com.focuslock.app

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.focuslock.app.domain.InstalledSelfInfo
import com.focuslock.app.domain.SelfUpdateCandidateInfo
import com.focuslock.app.domain.SelfUpdateVerifyMath
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class SelfUpdateInstallResult(val success: Boolean, val message: String)

/**
 * Verified anti-downgrade in-app FocusLock APK updater + Self-Update Lock manager.
 * Clears DISALLOW_INSTALL_APPS, DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, and
 * DISALLOW_INSTALL_UNKNOWN_SOURCES right before `PackageInstaller.createSession` / `session.commit`,
 * and re-applies only on synchronous `catch`, inside the PackageInstaller callback receiver, on a
 * 15s fallback timer, and on `MY_PACKAGE_REPLACED` / app launch via `reconcileInstallLockRestriction`.
 */
object SelfUpdateManager {

    private const val TAG = "FocusLockSelfUpdate"
    private const val ACTION_SELF_UPDATE_STATUS = "com.focuslock.app.action.SELF_UPDATE_STATUS"
    private const val STAGING_APK_NAME = "focuslock_self_update_staging.apk"
    private const val MAX_APK_BYTES = 256L * 1024L * 1024L
    private const val FALLBACK_REAPPLY_DELAY_MS = 15_000L
    private const val COMMIT_WAIT_TIMEOUT_SECONDS = 14L
    private const val REQUEST_CODE_STATUS = 18_001

    private val updateLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isSelfUpdateLockArmed(context: Context): Boolean =
        WatchdogPreferences.isSelfUpdateLockEnabledDirectBoot(context.applicationContext)

    fun setSelfUpdateLock(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        val saved = WatchdogPreferences.setSelfUpdateLockEnabledDirectBoot(appContext, enabled)
        Log.i(TAG, "setSelfUpdateLock(enabled=$enabled): saved=$saved")
        return saved && WatchdogPreferences.isSelfUpdateLockEnabledDirectBoot(appContext) == enabled
    }

    fun installVerifiedUpdate(context: Context, apkUri: Uri): SelfUpdateInstallResult {
        val appContext = context.applicationContext
        synchronized(updateLock) {
            if (isSelfUpdateLockArmed(appContext)) {
                return SelfUpdateInstallResult(false, "FocusLock Self-Update Lock is armed. Wait for its cooldown to expire.")
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return SelfUpdateInstallResult(false, "Device Owner mode is required for silent verified self-update.")
            }
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
                ?: return SelfUpdateInstallResult(false, "DevicePolicyManager unavailable.")

            val stagingFile = File(appContext.cacheDir, STAGING_APK_NAME)
            try {
                copyUriToStagingFile(appContext, apkUri, stagingFile).onFailure { err ->
                    return SelfUpdateInstallResult(false, err.localizedMessage ?: "Failed to read selected APK file.")
                }
                val installedInfo = readInstalledSelfInfo(appContext)
                    ?: return SelfUpdateInstallResult(false, "Could not inspect installed FocusLock package.")
                val candidateInfo = readArchiveInfo(appContext.packageManager, stagingFile)
                    ?: return SelfUpdateInstallResult(false, "Selected file is not a valid Android APK.")

                val verification = SelfUpdateVerifyMath.verifySelfUpdate(candidateInfo, installedInfo, isSelfUpdateLockArmed(appContext))
                if (!verification.allowed) {
                    Log.w(TAG, "Self-update rejected (${verification.rejectReason}): ${verification.message}")
                    return SelfUpdateInstallResult(false, verification.message)
                }
                Log.i(TAG, "Verified FocusLock APK: v${candidateInfo.versionName} (code=${candidateInfo.longVersionCode})")
                return commitVerifiedSession(appContext, dpm, stagingFile, candidateInfo)
            } finally {
                runCatching { if (stagingFile.exists()) stagingFile.delete() }
            }
        }
    }

    private fun commitVerifiedSession(
        appContext: Context,
        dpm: DevicePolicyManager,
        stagingFile: File,
        candidateInfo: SelfUpdateCandidateInfo
    ): SelfUpdateInstallResult {
        val admin = AppSuspensionManager.getAdminComponent(appContext)
        val um = appContext.getSystemService(UserManager::class.java)
        val installLockPref = WatchdogPreferences.isInstallLockEnabledDirectBoot(appContext)
        val unknownSourcesPref = WatchdogPreferences.isUnknownSourcesLockEnabledDirectBoot(appContext)
        val hadInstallApps = installLockPref ||
            runCatching { um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == true }.getOrDefault(false)
        val hadUnknownGlobal = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && (
            installLockPref || unknownSourcesPref ||
                runCatching { um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) == true }.getOrDefault(false)
            )
        @Suppress("DEPRECATION")
        val hadUnknownLegacy = runCatching { um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) == true }.getOrDefault(false)

        val latch = CountDownLatch(1)
        val statusCode = AtomicInteger(Int.MIN_VALUE)
        val statusMessage = AtomicReference<String?>(null)
        val reapplied = AtomicBoolean(false)
        val receiverRegistered = AtomicBoolean(false)
        val clearedInstallApps = AtomicBoolean(false)
        val clearedUnknownGlobal = AtomicBoolean(false)
        val clearedUnknownLegacy = AtomicBoolean(false)

        var fallbackRunnable: Runnable? = null
        lateinit var receiver: BroadcastReceiver

        fun unregisterReceiverOnce() {
            if (receiverRegistered.compareAndSet(true, false)) {
                runCatching { appContext.unregisterReceiver(receiver) }
            }
        }

        fun reapplyRestrictionsOnce(reason: String) {
            if (!reapplied.compareAndSet(false, true)) return
            fallbackRunnable?.let { mainHandler.removeCallbacks(it) }
            runCatching { SystemPolicyManager.reconcileInstallLockRestriction(appContext) }
                .onFailure { Log.e(TAG, "reconcileInstallLockRestriction failed ($reason)", it) }
            if (clearedInstallApps.get() && WatchdogPreferences.isInstallLockEnabledDirectBoot(appContext)) {
                runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && clearedUnknownGlobal.get() &&
                (WatchdogPreferences.isInstallLockEnabledDirectBoot(appContext) || WatchdogPreferences.isUnknownSourcesLockEnabledDirectBoot(appContext))
            ) {
                runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY) }
            }
            if (clearedUnknownLegacy.get()) {
                @Suppress("DEPRECATION")
                runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) }
            }
            Log.i(TAG, "Re-applied install restrictions ($reason)")
        }

        receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ACTION_SELF_UPDATE_STATUS) return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                statusCode.set(status)
                statusMessage.set(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
                reapplyRestrictionsOnce("installer_callback_status_$status")
                unregisterReceiverOnce()
                latch.countDown()
            }
        }

        fallbackRunnable = Runnable {
            reapplyRestrictionsOnce("fallback_timer_15s")
            unregisterReceiverOnce()
        }

        val installer = appContext.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        var committed = false

        try {
            ContextCompat.registerReceiver(appContext, receiver, IntentFilter(ACTION_SELF_UPDATE_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered.set(true)

            if (hadInstallApps) { dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS); clearedInstallApps.set(true) }
            if (hadUnknownGlobal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY); clearedUnknownGlobal.set(true)
            }
            if (hadUnknownLegacy) {
                @Suppress("DEPRECATION")
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES); clearedUnknownLegacy.set(true)
            }
            if (clearedInstallApps.get() || clearedUnknownGlobal.get() || clearedUnknownLegacy.get()) {
                Log.i(TAG, "Temporarily cleared install restrictions before createSession (install=${clearedInstallApps.get()}, global=${clearedUnknownGlobal.get()}, legacy=${clearedUnknownLegacy.get()})")
            }

            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(SelfUpdateVerifyMath.EXPECTED_PACKAGE_NAME)
                setSize(stagingFile.length())
            }
            val openedSession = installer.openSession(installer.createSession(params))
            session = openedSession

            FileInputStream(stagingFile).use { input ->
                openedSession.openWrite("focuslock_update.apk", 0L, stagingFile.length()).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    openedSession.fsync(out)
                }
            }

            val callbackIntent = Intent(ACTION_SELF_UPDATE_STATUS).setPackage(appContext.packageName)
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(appContext, REQUEST_CODE_STATUS, callbackIntent, piFlags)

            mainHandler.postDelayed(fallbackRunnable, FALLBACK_REAPPLY_DELAY_MS)
            session.commit(pendingIntent.intentSender)
            committed = true
            session.close()
            session = null

            val completed = latch.await(COMMIT_WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!completed) {
                return SelfUpdateInstallResult(true, "Update v${candidateInfo.versionName ?: candidateInfo.longVersionCode} submitted to PackageInstaller.")
            }
            return when (statusCode.get()) {
                PackageInstaller.STATUS_SUCCESS -> SelfUpdateInstallResult(true, "FocusLock updated to v${candidateInfo.versionName ?: candidateInfo.longVersionCode}.")
                PackageInstaller.STATUS_PENDING_USER_ACTION -> SelfUpdateInstallResult(false, "System requested user confirmation (${statusMessage.get() ?: "pending action"}).")
                else -> SelfUpdateInstallResult(false, "PackageInstaller rejected update: ${statusMessage.get() ?: "status=${statusCode.get()}"}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "commitVerifiedSession failed", e)
            runCatching { session?.abandon() }
            reapplyRestrictionsOnce("sync_catch")
            unregisterReceiverOnce()
            return SelfUpdateInstallResult(false, "Self-update failed: ${e.localizedMessage ?: e.javaClass.simpleName}")
        } finally {
            runCatching { session?.close() }
            if (!committed) unregisterReceiverOnce()
        }
    }

    private fun copyUriToStagingFile(appContext: Context, uri: Uri, dest: File): Result<Unit> = runCatching {
        val stream = appContext.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Unable to open selected APK URI.")
        stream.use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_APK_BYTES) throw IllegalStateException("APK exceeds maximum supported size.")
                    out.write(buf, 0, read)
                }
                if (total <= 0L) throw IllegalStateException("Selected APK file is empty.")
            }
        }
    }

    private fun readInstalledSelfInfo(appContext: Context): InstalledSelfInfo? {
        val pm = appContext.packageManager
        val pkgInfo = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                else -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNATURES)
                }
            }
        }.getOrNull() ?: return null
        return InstalledSelfInfo(pkgInfo.packageName, extractLongVersionCode(pkgInfo), pkgInfo.versionName, extractSigningCertSha256(pkgInfo))
    }

    private fun readArchiveInfo(pm: PackageManager, apkFile: File): SelfUpdateCandidateInfo? {
        val pkgInfo = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                else -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                }
            }
        }.getOrNull() ?: return null
        return SelfUpdateCandidateInfo(pkgInfo.packageName, extractLongVersionCode(pkgInfo), pkgInfo.versionName, extractSigningCertSha256(pkgInfo))
    }

    private fun extractLongVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun extractSigningCertSha256(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: signingInfo.signingCertificateHistory ?: emptyArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures ?: emptyArray()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            digest.reset()
            digest.digest(sig.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }
        }.toSet()
    }
}
