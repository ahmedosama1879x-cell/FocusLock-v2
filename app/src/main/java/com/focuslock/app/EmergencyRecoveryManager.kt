package com.focuslock.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@Immutable
enum class EmergencyScope(val logName: String) {
    HIGH_IMPACT_ONLY("high_impact_only"),
    ALL_SYSTEM_LOCKS("all_system_locks")
}

@Immutable
data class RecoveryStatus(
    val isEnabled: Boolean = false,
    val algo: String = "",
    val failedAttempts: Int = 0,
    val attemptsRemainingBeforeLockout: Int = EmergencyRecoveryManager.MAX_FAILED_ATTEMPTS,
    val lockoutRemainingMs: Long = 0L
) {
    val isLockedOut: Boolean
        get() = lockoutRemainingMs > 0L
}

@Immutable
data class RecoveryOperationResult(
    val success: Boolean,
    val status: RecoveryStatus,
    val releasedLocks: List<String> = emptyList(),
    val failedLocks: List<String> = emptyList(),
    val errorMessage: String? = null
)

object EmergencyRecoveryManager {

    private const val TAG = "FocusLock"

    // Crockford Base32 alphabet omitting ambiguous 0/O/1/I/L/U (30 chars, ~78.5 bits over 16 chars)
    private const val CROCKFORD_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789"
    private const val KEY_LENGTH_CHARS = 16
    private const val GROUP_SIZE = 4
    private const val SALT_BYTES = 16
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_LENGTH_BITS = 256

    const val ALGO_PBKDF2_SHA256 = "PBKDF2WithHmacSHA256_100k"
    const val ALGO_ITERATED_SHA256 = "IteratedSHA256_100k"

    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 15L * 60L * 1_000L

    private val SAFE_TEARDOWN_ORDER: List<String> = listOf(
        CooldownManager.LOCK_KEY_APPS_CONTROL,
        CooldownManager.LOCK_KEY_OVERLAY_GUARD,
        CooldownManager.LOCK_KEY_WATCHDOG,
        CooldownManager.LOCK_KEY_OEM_ESCAPE,
        CooldownManager.LOCK_KEY_ASSIST_KEYGUARD,
        CooldownManager.LOCK_KEY_DEFAULT_APPS,
        CooldownManager.LOCK_KEY_ADB,
        CooldownManager.LOCK_KEY_SAFE_BOOT,
        CooldownManager.LOCK_KEY_INSTALL,
        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
        CooldownManager.LOCK_KEY_UNINSTALL,
        CooldownManager.LOCK_KEY_USER_CONTROL,
        CooldownManager.LOCK_KEY_COMPANION_SHIELD,
        CooldownManager.LOCK_KEY_TIME_TAMPER,
        CooldownManager.LOCK_KEY_PROFILE,
        CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT,
        CooldownManager.LOCK_KEY_BOOT_SHIELD,
        // recents_lock MUST release strictly before launcher_lock
        CooldownManager.LOCK_KEY_RECENTS,
        CooldownManager.LOCK_KEY_LAUNCHER,
        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD,
        CooldownManager.LOCK_KEY_CHROME_POLICY,
        CooldownManager.LOCK_KEY_BROWSER,
        CooldownManager.LOCK_KEY_DNS
    )

    private val HIGH_IMPACT_SCOPE_KEYS: Set<String> = setOf(
        CooldownManager.LOCK_KEY_APPS_CONTROL,
        CooldownManager.LOCK_KEY_OVERLAY_GUARD,
        CooldownManager.LOCK_KEY_OEM_ESCAPE,
        CooldownManager.LOCK_KEY_DEFAULT_APPS,
        CooldownManager.LOCK_KEY_ADB,
        CooldownManager.LOCK_KEY_INSTALL,
        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
        CooldownManager.LOCK_KEY_RECENTS,
        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD,
        CooldownManager.LOCK_KEY_DNS
    )

    private val verifyMutex = Mutex()

    fun isRecoveryEnabled(context: Context): Boolean {
        val state = WatchdogPreferences.getRecoveryStateDirectBoot(context.applicationContext)
        return state.enabled && state.saltHex.isNotEmpty() && state.hashHex.isNotEmpty()
    }

    fun getRecoveryStatus(context: Context): RecoveryStatus {
        val appContext = context.applicationContext
        val state = WatchdogPreferences.getRecoveryStateDirectBoot(appContext)
        val lockoutMs = computeLockoutRemainingMs(appContext, state)
        val configured = state.enabled && state.saltHex.isNotEmpty() && state.hashHex.isNotEmpty()
        val modAttempts = state.failedAttempts % MAX_FAILED_ATTEMPTS
        val remainingAttempts = if (lockoutMs > 0L) 0 else (MAX_FAILED_ATTEMPTS - modAttempts)
        return RecoveryStatus(
            isEnabled = configured,
            algo = state.algo,
            failedAttempts = state.failedAttempts,
            attemptsRemainingBeforeLockout = remainingAttempts,
            lockoutRemainingMs = lockoutMs
        )
    }

    fun generateNewRecoveryKey(): String {
        val random = SecureRandom()
        val chars = CharArray(KEY_LENGTH_CHARS)
        val alphabetSize = CROCKFORD_ALPHABET.length
        return try {
            for (i in 0 until KEY_LENGTH_CHARS) {
                chars[i] = CROCKFORD_ALPHABET[random.nextInt(alphabetSize)]
            }
            val sb = StringBuilder(KEY_LENGTH_CHARS + 3)
            for (i in 0 until KEY_LENGTH_CHARS) {
                if (i > 0 && i % GROUP_SIZE == 0) {
                    sb.append('-')
                }
                sb.append(chars[i])
            }
            sb.toString()
        } finally {
            chars.fill(0.toChar())
        }
    }

    fun normalizeCandidateLength(input: String): Int {
        var count = 0
        for (ch in input) {
            if (!ch.isWhitespace() && ch != '-') {
                count++
            }
        }
        return count
    }

    private fun extractNormalizedChars(input: String): CharArray {
        val list = ArrayList<Char>(KEY_LENGTH_CHARS)
        for (ch in input) {
            if (ch.isWhitespace() || ch == '-') continue
            list.add(ch.uppercaseChar())
        }
        return list.toCharArray()
    }

    private fun isValidNormalizedChars(chars: CharArray): Boolean {
        if (chars.size != KEY_LENGTH_CHARS) return false
        for (ch in chars) {
            if (CROCKFORD_ALPHABET.indexOf(ch) < 0) return false
        }
        return true
    }

    suspend fun activateInitialRecoveryKey(
        context: Context,
        formattedKey: String,
        guardDurationMs: Long
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            if (isRecoveryEnabled(appContext)) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "An Emergency Recovery Key is already active. Use Rotate Key with your current key or cooldown."
                )
            }
            val normalizedChars = extractNormalizedChars(formattedKey)
            if (!isValidNormalizedChars(normalizedChars)) {
                normalizedChars.fill(0.toChar())
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Invalid recovery key format. Generate a fresh 16-character key."
                )
            }

            val resolvedGuardMs = CooldownManager.resolveLockDurationMs(
                CooldownManager.LOCK_KEY_RECOVERY_KEY,
                guardDurationMs
            )

            val saved = withContext(Dispatchers.Default) {
                try {
                    val salt = ByteArray(SALT_BYTES)
                    SecureRandom().nextBytes(salt)
                    val (algo, hashBytes) = deriveVerifier(normalizedChars, salt, requestedAlgo = null)
                    val committed = WatchdogPreferences.saveActivatedRecoveryVerifierDirectBoot(
                        context = appContext,
                        saltHex = bytesToHex(salt),
                        hashHex = bytesToHex(hashBytes),
                        algo = algo
                    )
                    salt.fill(0)
                    hashBytes.fill(0)
                    committed
                } finally {
                    normalizedChars.fill(0.toChar())
                }
            }

            if (!saved) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Failed to persist recovery verifier to Direct-Boot storage."
                )
            }

            withContext(Dispatchers.IO) {
                CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                CooldownManager.recordArmedDuration(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
                CooldownManager.setPreferredDurationMs(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
            }
            Log.i(
                TAG,
                "Emergency recovery key activated (guard=${CooldownManager.formatDurationShort(resolvedGuardMs)})"
            )
            RecoveryOperationResult(
                success = true,
                status = getRecoveryStatus(appContext)
            )
        }
    }

    suspend fun verifyAndExecuteEmergencyRecovery(
        context: Context,
        candidateInput: String,
        scope: EmergencyScope
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            val verifyError = verifyCandidateKeyLocked(appContext, candidateInput)
            if (verifyError != null) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = verifyError
                )
            }

            val (released, failed) = withContext(Dispatchers.IO) {
                teardownLocksInSafeOrder(appContext, scope)
            }
            Log.i(
                TAG,
                "Emergency recovery executed (scope=${scope.logName}, released=${released.size}, failed=${failed.size})"
            )
            RecoveryOperationResult(
                success = failed.isEmpty(),
                status = getRecoveryStatus(appContext),
                releasedLocks = released,
                failedLocks = failed,
                errorMessage = if (failed.isNotEmpty()) {
                    "Partial emergency unlock; failed locks: ${failed.joinToString(", ")}"
                } else {
                    null
                }
            )
        }
    }

    suspend fun verifyCurrentKeyOnly(
        context: Context,
        candidateInput: String
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            val verifyError = verifyCandidateKeyLocked(appContext, candidateInput)
            RecoveryOperationResult(
                success = verifyError == null,
                status = getRecoveryStatus(appContext),
                errorMessage = verifyError
            )
        }
    }

    suspend fun disableRecoveryKeyWithCurrentKey(
        context: Context,
        currentKeyInput: String
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            val verifyError = verifyCandidateKeyLocked(appContext, currentKeyInput)
            if (verifyError != null) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = verifyError
                )
            }
            val cleared = withContext(Dispatchers.IO) {
                val ok = WatchdogPreferences.clearRecoveryVerifierDirectBoot(appContext)
                if (ok) {
                    CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                    CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                }
                ok
            }
            if (cleared) {
                Log.i(TAG, "Emergency recovery key disabled via verified current key")
            }
            RecoveryOperationResult(
                success = cleared,
                status = getRecoveryStatus(appContext),
                errorMessage = if (cleared) null else "Failed to clear recovery verifier."
            )
        }
    }

    suspend fun rotateRecoveryKeyWithCurrentKey(
        context: Context,
        currentKeyInput: String,
        newFormattedKey: String,
        requestedGuardDurationMs: Long
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            val verifyError = verifyCandidateKeyLocked(appContext, currentKeyInput)
            if (verifyError != null) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = verifyError
                )
            }
            val newChars = extractNormalizedChars(newFormattedKey)
            if (!isValidNormalizedChars(newChars)) {
                newChars.fill(0.toChar())
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Invalid replacement recovery key format."
                )
            }

            val currentFloorMs = CooldownManager.getArmedDurationMs(
                appContext,
                CooldownManager.LOCK_KEY_RECOVERY_KEY
            )
            val resolvedGuardMs = maxOf(
                currentFloorMs,
                CooldownManager.resolveLockDurationMs(
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    requestedGuardDurationMs
                )
            )

            val saved = withContext(Dispatchers.Default) {
                try {
                    val salt = ByteArray(SALT_BYTES)
                    SecureRandom().nextBytes(salt)
                    val (algo, hashBytes) = deriveVerifier(newChars, salt, requestedAlgo = null)
                    val committed = WatchdogPreferences.saveActivatedRecoveryVerifierDirectBoot(
                        context = appContext,
                        saltHex = bytesToHex(salt),
                        hashHex = bytesToHex(hashBytes),
                        algo = algo
                    )
                    salt.fill(0)
                    hashBytes.fill(0)
                    committed
                } finally {
                    newChars.fill(0.toChar())
                }
            }
            if (!saved) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Failed to persist rotated recovery verifier."
                )
            }
            withContext(Dispatchers.IO) {
                CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                CooldownManager.recordArmedDuration(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
                CooldownManager.setPreferredDurationMs(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
            }
            Log.i(
                TAG,
                "Emergency recovery key rotated via verified current key (guard=${CooldownManager.formatDurationShort(resolvedGuardMs)})"
            )
            RecoveryOperationResult(
                success = true,
                status = getRecoveryStatus(appContext)
            )
        }
    }

    suspend fun disableRecoveryKeyAfterCooldown(context: Context): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            if (!CooldownManager.isReadyToUnlock(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)) {
                val rem = CooldownManager.getRemainingMs(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                val msg = if (rem > 0L) {
                    "Recovery key removal cooldown active (${CooldownManager.formatRemainingTime(rem)} remaining)."
                } else {
                    "Start the recovery key removal cooldown or verify the current key first."
                }
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = msg
                )
            }
            val cleared = withContext(Dispatchers.IO) {
                val ok = WatchdogPreferences.clearRecoveryVerifierDirectBoot(appContext)
                if (ok) {
                    CooldownManager.consumeAndClearCooldown(
                        appContext,
                        CooldownManager.LOCK_KEY_RECOVERY_KEY
                    )
                    CooldownManager.clearArmedDuration(
                        appContext,
                        CooldownManager.LOCK_KEY_RECOVERY_KEY
                    )
                }
                ok
            }
            if (cleared) {
                Log.i(TAG, "Emergency recovery key disabled after cooldown")
            }
            RecoveryOperationResult(
                success = cleared,
                status = getRecoveryStatus(appContext),
                errorMessage = if (cleared) null else "Failed to clear recovery verifier."
            )
        }
    }

    suspend fun rotateRecoveryKeyAfterCooldown(
        context: Context,
        newFormattedKey: String,
        requestedGuardDurationMs: Long
    ): RecoveryOperationResult {
        val appContext = context.applicationContext
        return verifyMutex.withLock {
            if (!CooldownManager.isReadyToUnlock(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)) {
                val rem = CooldownManager.getRemainingMs(appContext, CooldownManager.LOCK_KEY_RECOVERY_KEY)
                val msg = if (rem > 0L) {
                    "Recovery key rotation cooldown active (${CooldownManager.formatRemainingTime(rem)} remaining)."
                } else {
                    "Start the recovery key cooldown or verify the current key first."
                }
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = msg
                )
            }
            val newChars = extractNormalizedChars(newFormattedKey)
            if (!isValidNormalizedChars(newChars)) {
                newChars.fill(0.toChar())
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Invalid replacement recovery key format."
                )
            }
            val resolvedGuardMs = CooldownManager.resolveLockDurationMs(
                CooldownManager.LOCK_KEY_RECOVERY_KEY,
                requestedGuardDurationMs
            )

            val saved = withContext(Dispatchers.Default) {
                try {
                    val salt = ByteArray(SALT_BYTES)
                    SecureRandom().nextBytes(salt)
                    val (algo, hashBytes) = deriveVerifier(newChars, salt, requestedAlgo = null)
                    val committed = WatchdogPreferences.saveActivatedRecoveryVerifierDirectBoot(
                        context = appContext,
                        saltHex = bytesToHex(salt),
                        hashHex = bytesToHex(hashBytes),
                        algo = algo
                    )
                    salt.fill(0)
                    hashBytes.fill(0)
                    committed
                } finally {
                    newChars.fill(0.toChar())
                }
            }
            if (!saved) {
                return@withLock RecoveryOperationResult(
                    success = false,
                    status = getRecoveryStatus(appContext),
                    errorMessage = "Failed to persist rotated recovery verifier."
                )
            }
            withContext(Dispatchers.IO) {
                CooldownManager.consumeAndClearCooldown(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY
                )
                CooldownManager.recordArmedDuration(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
                CooldownManager.setPreferredDurationMs(
                    appContext,
                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                    resolvedGuardMs
                )
            }
            Log.i(
                TAG,
                "Emergency recovery key rotated after cooldown (guard=${CooldownManager.formatDurationShort(resolvedGuardMs)})"
            )
            RecoveryOperationResult(
                success = true,
                status = getRecoveryStatus(appContext)
            )
        }
    }

    private suspend fun verifyCandidateKeyLocked(
        appContext: Context,
        candidateInput: String
    ): String? {
        val state = WatchdogPreferences.getRecoveryStateDirectBoot(appContext)
        if (!state.enabled || state.saltHex.isEmpty() || state.hashHex.isEmpty()) {
            return "Emergency recovery key is not configured."
        }
        val lockoutRemainingMs = computeLockoutRemainingMs(appContext, state)
        if (lockoutRemainingMs > 0L) {
            return "Too many failed attempts. Recovery locked for ${CooldownManager.formatRemainingTime(lockoutRemainingMs)}."
        }
        val candidateChars = extractNormalizedChars(candidateInput)
        if (candidateChars.isEmpty()) {
            return "Enter your 16-character emergency recovery key."
        }

        val saltBytes = hexToBytes(state.saltHex)
        val expectedHashBytes = hexToBytes(state.hashHex)
        if (saltBytes == null || expectedHashBytes == null) {
            candidateChars.fill(0.toChar())
            return "Stored recovery verifier is corrupted; use cooldown to reset."
        }

        val matched = withContext(Dispatchers.Default) {
            try {
                if (!isValidNormalizedChars(candidateChars)) {
                    false
                } else {
                    val (_, derivedBytes) = deriveVerifier(
                        normalizedChars = candidateChars,
                        salt = saltBytes,
                        requestedAlgo = state.algo.ifEmpty { ALGO_PBKDF2_SHA256 }
                    )
                    val equal = MessageDigest.isEqual(expectedHashBytes, derivedBytes)
                    derivedBytes.fill(0)
                    equal
                }
            } finally {
                candidateChars.fill(0.toChar())
                saltBytes.fill(0)
                expectedHashBytes.fill(0)
            }
        }

        if (matched) {
            WatchdogPreferences.updateRecoveryAttemptStateDirectBoot(
                context = appContext,
                failedAttempts = 0,
                lockoutBootCount = WatchdogPreferences.BOOT_COUNT_UNSET,
                targetElapsedMs = 0L,
                targetWallMs = 0L
            )
            return null
        }

        val newFailed = state.failedAttempts + 1
        val triggerLockout = newFailed >= MAX_FAILED_ATTEMPTS && (newFailed % MAX_FAILED_ATTEMPTS == 0)
        val bootCount = if (triggerLockout) {
            WatchdogPreferences.getCurrentBootCount(appContext)
        } else {
            WatchdogPreferences.BOOT_COUNT_UNSET
        }
        val targetElapsed = if (triggerLockout) {
            SystemClock.elapsedRealtime() + LOCKOUT_DURATION_MS
        } else {
            0L
        }
        val targetWall = if (triggerLockout) {
            System.currentTimeMillis() + LOCKOUT_DURATION_MS
        } else {
            0L
        }
        WatchdogPreferences.updateRecoveryAttemptStateDirectBoot(
            context = appContext,
            failedAttempts = newFailed,
            lockoutBootCount = bootCount,
            targetElapsedMs = targetElapsed,
            targetWallMs = targetWall
        )
        Log.w(TAG, "Emergency recovery key verification failed (failedAttempts=$newFailed, lockoutTriggered=$triggerLockout)")
        return if (triggerLockout) {
            "Invalid recovery key. 5 failed attempts reached — locked out for 15:00."
        } else {
            val remaining = MAX_FAILED_ATTEMPTS - (newFailed % MAX_FAILED_ATTEMPTS)
            "Invalid recovery key ($remaining attempt(s) remaining before 15m lockout)."
        }
    }

    private fun teardownLocksInSafeOrder(
        appContext: Context,
        scope: EmergencyScope
    ): Pair<List<String>, List<String>> {
        val keysInScope = when (scope) {
            EmergencyScope.HIGH_IMPACT_ONLY -> SAFE_TEARDOWN_ORDER.filter { HIGH_IMPACT_SCOPE_KEYS.contains(it) }
            EmergencyScope.ALL_SYSTEM_LOCKS -> SAFE_TEARDOWN_ORDER
        }
        val released = ArrayList<String>()
        val failed = ArrayList<String>()

        for (lockKey in keysInScope) {
            val verifiedDisarmed = when (lockKey) {
                CooldownManager.LOCK_KEY_APPS_CONTROL ->
                    !SystemPolicyManager.setAppsControlLock(appContext, false).status.isAppsControlLockArmed

                CooldownManager.LOCK_KEY_OVERLAY_GUARD ->
                    !SystemPolicyManager.setOverlayGuardLock(appContext, false).status.isOverlayGuardLockArmed

                CooldownManager.LOCK_KEY_WATCHDOG ->
                    !SystemPolicyManager.setWatchdogLock(appContext, false).status.isWatchdogLockArmed

                CooldownManager.LOCK_KEY_OEM_ESCAPE ->
                    !SystemPolicyManager.setOemEscapeLock(appContext, false).status.isOemEscapeLockArmed

                CooldownManager.LOCK_KEY_ASSIST_KEYGUARD ->
                    !SystemPolicyManager.setAssistKeyguardLock(appContext, false).status.isAssistKeyguardLockArmed

                CooldownManager.LOCK_KEY_DEFAULT_APPS ->
                    !SystemPolicyManager.setDefaultAppsLock(appContext, false).status.isDefaultAppsLockArmed

                CooldownManager.LOCK_KEY_ADB ->
                    !SystemPolicyManager.setAdbLock(appContext, false).status.isAdbLockArmed

                CooldownManager.LOCK_KEY_SAFE_BOOT ->
                    !SystemPolicyManager.setSafeBootLock(appContext, false).status.isSafeBootLockArmed

                CooldownManager.LOCK_KEY_INSTALL ->
                    !SystemPolicyManager.setInstallLock(appContext, false).status.isInstallLockArmed

                CooldownManager.LOCK_KEY_UNKNOWN_SOURCES ->
                    !SystemPolicyManager.setUnknownSourcesLock(appContext, false).status.isUnknownSourcesLockArmed

                CooldownManager.LOCK_KEY_UNINSTALL ->
                    !SystemPolicyManager.setUninstallLock(appContext, false).status.isUninstallLockArmed

                CooldownManager.LOCK_KEY_USER_CONTROL ->
                    !SystemPolicyManager.setUserControlLock(appContext, false).status.isUserControlLockArmed

                CooldownManager.LOCK_KEY_COMPANION_SHIELD ->
                    !SystemPolicyManager.setCompanionShieldLock(appContext, false).status.isCompanionShieldLockArmed

                CooldownManager.LOCK_KEY_TIME_TAMPER ->
                    !SystemPolicyManager.setTimeTamperLock(appContext, false).status.isTimeTamperLockArmed

                CooldownManager.LOCK_KEY_PROFILE ->
                    !SystemPolicyManager.setProfileCreationBlocked(appContext, false).status.isProfileBlockArmed

                CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> {
                    val saved = WatchdogPreferences.setHideBootShieldExitButtonDirectBoot(appContext, false)
                    saved && !WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                }

                CooldownManager.LOCK_KEY_BOOT_SHIELD -> {
                    val saved = WatchdogPreferences.setBootShieldEnabledDirectBoot(appContext, false)
                    saved && !WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
                }

                CooldownManager.LOCK_KEY_RECENTS ->
                    !SystemPolicyManager.setRecentsLock(appContext, false).status.isRecentsLockArmed

                CooldownManager.LOCK_KEY_LAUNCHER ->
                    !SystemPolicyManager.setLauncherLock(appContext, false).status.isLauncherLockArmed

                CooldownManager.LOCK_KEY_WEBVIEW_SHIELD ->
                    !WebViewPolicySyncManager.setWebViewShieldLock(appContext, false).isArmed

                CooldownManager.LOCK_KEY_CHROME_POLICY ->
                    !BrowserDnsPolicyManager.setChromePolicyLock(appContext, false).isArmed

                CooldownManager.LOCK_KEY_BROWSER ->
                    !BrowserDnsPolicyManager.setBrowserLock(appContext, false).isArmed

                CooldownManager.LOCK_KEY_DNS ->
                    !BrowserDnsPolicyManager.disarmDnsLock(appContext).isArmed

                else -> false
            }

            if (verifiedDisarmed) {
                CooldownManager.consumeAndClearCooldown(appContext, lockKey, bypassVerified = true)
                CooldownManager.clearArmedDuration(appContext, lockKey)
                released.add(lockKey)
            } else {
                failed.add(lockKey)
            }
        }
        runCatching {
            SystemPolicyManager.reconcileUserControlDisabledPackagesFromCurrentState(appContext)
        }
        return released to failed
    }

    private fun computeLockoutRemainingMs(
        appContext: Context,
        state: WatchdogPreferences.StoredRecoveryState
    ): Long {
        if (state.lockoutTargetElapsedMs <= 0L && state.lockoutTargetWallMs <= 0L) return 0L
        val currentBootCount = WatchdogPreferences.getCurrentBootCount(appContext)
        val sameBoot = state.lockoutBootCount != WatchdogPreferences.BOOT_COUNT_UNSET &&
            currentBootCount == state.lockoutBootCount
        return if (sameBoot) {
            (state.lockoutTargetElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        } else {
            val rawWallRemaining = state.lockoutTargetWallMs - System.currentTimeMillis()
            rawWallRemaining.coerceIn(0L, LOCKOUT_DURATION_MS)
        }
    }

    private fun deriveVerifier(
        normalizedChars: CharArray,
        salt: ByteArray,
        requestedAlgo: String?
    ): Pair<String, ByteArray> {
        if (requestedAlgo == ALGO_ITERATED_SHA256) {
            return ALGO_ITERATED_SHA256 to deriveIteratedSha256(normalizedChars, salt)
        }
        return try {
            val spec = PBEKeySpec(normalizedChars, salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
            try {
                val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                val encoded = factory.generateSecret(spec).encoded
                ALGO_PBKDF2_SHA256 to encoded
            } finally {
                spec.clearPassword()
            }
        } catch (e: NoSuchAlgorithmException) {
            if (requestedAlgo == ALGO_PBKDF2_SHA256) {
                throw e
            }
            Log.w(TAG, "PBKDF2WithHmacSHA256 unavailable; falling back to iterated SHA-256")
            ALGO_ITERATED_SHA256 to deriveIteratedSha256(normalizedChars, salt)
        }
    }

    private fun deriveIteratedSha256(normalizedChars: CharArray, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = ByteArray(normalizedChars.size) { idx -> normalizedChars[idx].code.toByte() }
        return try {
            digest.update(salt)
            digest.update(keyBytes)
            var hash = digest.digest()
            for (i in 1 until PBKDF2_ITERATIONS) {
                digest.reset()
                digest.update(salt)
                digest.update(hash)
                hash = digest.digest()
            }
            hash
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
