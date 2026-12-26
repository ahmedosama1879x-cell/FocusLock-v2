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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class SelfUpdateInstallResult(
    val success: Boolean,
    val message: String
)

/**
 * Verified anti-downgrade in-app FocusLock APK updater + Self-Update Lock manager.
 *
 * Security invariants:
 * - Strictly rejects self-updates when FocusLock Self-Update Lock is armed.
 * - Requires packageName == com.focuslock.app, exact signing certificate SHA-256 match,
 *   and non-downgrade versionCode + semantic versionName via [SelfUpdateVerifyMath].
 * - Temporarily clears DISALLOW_INSTALL_APPS immediately before PackageInstaller.Session.commit()
 *   if Global Install Lock is armed, re-applies in `finally`, and relies on MY_PACKAGE_REPLACED
 *   reconcile via ScheduleManager/BootReceiver after process replacement.
 */
object SelfUpdateManager {

    private const val TAG = "FocusLockSelfUpdate"
    private const val ACTION_SELF_UPDATE_STATUS = "com.focuslock.app.action.SELF_UPDATE_STATUS"
    private const val STAGING_APK_NAME = "focuslock_self_update_staging.apk"
    private const val MAX_APK_BYTES = 256L * 1024L * 1024L
    private const val COMMIT_WAIT_TIMEOUT_SECONDS = 20L
    private const val REQUEST_CODE_STATUS = 18_001

    private val updateLock = Any()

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
                return SelfUpdateInstallResult(
                    success = false,
                    message = "FocusLock Self-Update Lock is armed. Wait for its cooldown to expire."
                )
            }
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                return SelfUpdateInstallResult(
                    success = false,
                    message = "Device Owner mode is required for silent verified self-update."
                )
            }
            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
                ?: return SelfUpdateInstallResult(false, "DevicePolicyManager unavailable.")

            val stagingFile = File(appContext.cacheDir, STAGING_APK_NAME)
            try {
                copyUriToStagingFile(appContext, apkUri, stagingFile).onFailure { err ->
                    return SelfUpdateInstallResult(
                        success = false,
                        message = err.localizedMessage ?: "Failed to read selected APK file."
                    )
                }

                val installedInfo = readInstalledSelfInfo(appContext)
                    ?: return SelfUpdateInstallResult(false, "Could not inspect installed FocusLock package.")
                val candidateInfo = readArchiveInfo(appContext.packageManager, stagingFile)
                    ?: return SelfUpdateInstallResult(false, "Selected file is not a valid Android APK.")

                val verification = SelfUpdateVerifyMath.verifySelfUpdate(
                    candidate = candidateInfo,
                    installed = installedInfo,
                    isSelfUpdateLockArmed = isSelfUpdateLockArmed(appContext)
                )
                if (!verification.allowed) {
                    Log.w(TAG, "Self-update rejected (${verification.rejectReason}): ${verification.message}")
                    return SelfUpdateInstallResult(false, verification.message)
                }

                Log.i(
                    TAG,
                    "Verified FocusLock APK: v${candidateInfo.versionName} (code=${candidateInfo.longVersionCode}) " +
                        "replacing v${installedInfo.versionName} (code=${installedInfo.longVersionCode})"
                )
                return commitVerifiedSession(appContext, dpm, stagingFile, candidateInfo)
            } finally {
                runCatching {
                    if (stagingFile.exists()) stagingFile.delete()
                }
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
        val hadInstallRestriction = installLockPref ||
            runCatching { um?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == true }.getOrDefault(false)

        val latch = CountDownLatch(1)
        val statusCode = AtomicInteger(Int.MIN_VALUE)
        val statusMessage = AtomicReference<String?>(null)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ACTION_SELF_UPDATE_STATUS) return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                statusCode.set(status)
                statusMessage.set(msg)
                latch.countDown()
            }
        }

        val installer = appContext.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        var clearedInstallRestriction = false

        try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(ACTION_SELF_UPDATE_STATUS),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(SelfUpdateVerifyMath.EXPECTED_PACKAGE_NAME)
                setSize(stagingFile.length())
            }
            val sessionId = installer.createSession(params)
            val openedSession = installer.openSession(sessionId)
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
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE_STATUS,
                callbackIntent,
                piFlags
            )

            if (hadInstallRestriction) {
                Log.i(TAG, "Temporarily clearing DISALLOW_INSTALL_APPS for verified FocusLock self-update")
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
                clearedInstallRestriction = true
            }

            session.commit(pendingIntent.intentSender)
            session.close()
            session = null

            val completed = latch.await(COMMIT_WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!completed) {
                return SelfUpdateInstallResult(
                    success = true,
                    message = "Update v${candidateInfo.versionName ?: candidateInfo.longVersionCode} submitted to PackageInstaller."
                )
            }

            return when (statusCode.get()) {
                PackageInstaller.STATUS_SUCCESS -> SelfUpdateInstallResult(
                    success = true,
                    message = "FocusLock updated to v${candidateInfo.versionName ?: candidateInfo.longVersionCode}."
                )

                PackageInstaller.STATUS_PENDING_USER_ACTION -> SelfUpdateInstallResult(
                    success = false,
                    message = "System requested user confirmation (${statusMessage.get() ?: "pending action"})."
                )

                else -> SelfUpdateInstallResult(
                    success = false,
                    message = "PackageInstaller rejected update: ${statusMessage.get() ?: "status=${statusCode.get()}"}"
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "commitVerifiedSession failed", e)
            runCatching { session?.abandon() }
            return SelfUpdateInstallResult(
                success = false,
                message = "Self-update failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
            )
        } finally {
            runCatching { session?.close() }
            runCatching { appContext.unregisterReceiver(receiver) }
            if (clearedInstallRestriction || WatchdogPreferences.isInstallLockEnabledDirectBoot(appContext)) {
                runCatching {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
                    Log.i(TAG, "Re-applied DISALLOW_INSTALL_APPS in finally after self-update commit")
                }.onFailure { err ->
                    Log.e(TAG, "Failed to re-apply DISALLOW_INSTALL_APPS in finally", err)
                }
            }
        }
    }

    private fun copyUriToStagingFile(appContext: Context, uri: Uri, dest: File): Result<Unit> = runCatching {
        val stream = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected APK URI.")
        stream.use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_APK_BYTES) {
                        throw IllegalStateException("APK exceeds maximum supported size.")
                    }
                    out.write(buf, 0, read)
                }
                if (total <= 0L) {
                    throw IllegalStateException("Selected APK file is empty.")
                }
            }
        }
    }

    private fun readInstalledSelfInfo(appContext: Context): InstalledSelfInfo? {
        val pm = appContext.packageManager
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return null

        return InstalledSelfInfo(
            packageName = pkgInfo.packageName,
            longVersionCode = extractLongVersionCode(pkgInfo),
            versionName = pkgInfo.versionName,
            signingCertSha256Hex = extractSigningCertSha256(pkgInfo)
        )
    }

    private fun readArchiveInfo(pm: PackageManager, apkFile: File): SelfUpdateCandidateInfo? {
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return null

        return SelfUpdateCandidateInfo(
            packageName = pkgInfo.packageName,
            longVersionCode = extractLongVersionCode(pkgInfo),
            versionName = pkgInfo.versionName,
            signingCertSha256Hex = extractSigningCertSha256(pkgInfo)
        )
    }

    private fun extractLongVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun extractSigningCertSha256(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
                ?: signingInfo.signingCertificateHistory
                ?: emptyArray()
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
