package com.focuslock.app

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class InstalledAccessibilityItem(
    val label: String,
    val componentString: String
)

private class AsyncJobHolder {
    var refreshJob: Job? = null
    var appsRefreshJob: Job? = null
    var appsRequestId: Long = 0L
    var policyRequestId: Long = 0L
}

internal val BgCanvas = Color(0xFF0E0F14)
internal val BgSurface = Color(0xFF171923)
internal val BgSurfaceAlt = Color(0xFF1B1E2B)
internal val AccentGreen = Color(0xFF66BB6A)
internal val AccentRed = Color(0xFFEF5350)
internal val AccentAmber = Color(0xFFFFB74D)
internal val TextPrimary = Color(0xFFE6E8F0)
internal val TextSecondary = Color(0xFF94A3B8)
internal val TextMuted = Color(0xFF64748B)
internal val RowShape = RoundedCornerShape(10.dp)

class MainActivity : ComponentActivity() {
    companion object {
        private const val TAG = "FocusLock"
        const val EXTRA_BOOT_SHIELD_TRIGGER = "com.focuslock.app.EXTRA_BOOT_SHIELD_TRIGGER"
        private const val LOCK_TASK_TEST_SECONDS = 10
        private const val LOCK_TASK_TEST_DURATION_MS = LOCK_TASK_TEST_SECONDS * 1_000L
        private const val BOOT_SHIELD_SECONDS = 20
        private const val BOOT_SHIELD_DURATION_MS = BOOT_SHIELD_SECONDS * 1_000L
        private const val LOCK_TASK_MAX_DURATION_MS = BOOT_SHIELD_DURATION_MS
        private const val LOCK_TASK_TICK_INTERVAL_MS = 250L

        // In-process session state preserved across configuration changes (e.g., screen rotation)
        private var sessionDeadlineElapsedMs: Long = 0L
        private var sessionDurationMs: Long = 0L
        private var sessionIsBootShield: Boolean = false
        private var sessionPath: String? = null

        private fun clearSavedLockTaskSession() {
            sessionDeadlineElapsedMs = 0L
            sessionDurationMs = 0L
            sessionIsBootShield = false
            sessionPath = null
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lockTaskDeadlineElapsedMs = 0L
    private var activeLockTaskDurationSeconds = LOCK_TASK_TEST_SECONDS
    private var activeLockTaskModeLabel = "LockTask"
    private var pendingBootShieldTrigger = false

    private var isLockTaskActive by mutableStateOf(false)
    private var isLockTaskBootShield by mutableStateOf(false)
    private var isLockTaskStarting by mutableStateOf(false)
    private var lockTaskRemainingSeconds by mutableIntStateOf(0)
    private var lockTaskStatusMessage by mutableStateOf<String?>(null)

    private val lockTaskFailsafeRunnable = Runnable {
        if (isLockTaskActive || isInSystemLockTaskMode()) {
            val durationSeconds = activeLockTaskDurationSeconds
            Log.i(
                TAG,
                "$activeLockTaskModeLabel ${durationSeconds}s failsafe timer fired (elapsedMs=${SystemClock.elapsedRealtime()}); exiting Lock Task"
            )
            exitLockTask(
                reason = "failsafe_timeout_${durationSeconds}s",
                statusMessage = "Lock Task exited automatically after ${durationSeconds}s failsafe."
            )
        }
    }

    private val lockTaskCountdownRunnable = object : Runnable {
        override fun run() {
            if (!isLockTaskActive) return
            val remainingMs = lockTaskDeadlineElapsedMs - SystemClock.elapsedRealtime()
            val durationSeconds = activeLockTaskDurationSeconds
            if (remainingMs <= 0L) {
                lockTaskRemainingSeconds = 0
                Log.i(
                    TAG,
                    "$activeLockTaskModeLabel countdown reached 0s (elapsedMs=${SystemClock.elapsedRealtime()}); exiting Lock Task"
                )
                exitLockTask(
                    reason = "countdown_zero",
                    statusMessage = "Lock Task exited automatically after ${durationSeconds}s failsafe."
                )
                return
            }
            val nextSeconds = ((remainingMs + 999L) / 1_000L)
                .toInt()
                .coerceIn(1, durationSeconds)
            if (lockTaskRemainingSeconds != nextSeconds) {
                lockTaskRemainingSeconds = nextSeconds
            }
            mainHandler.postDelayed(this, LOCK_TASK_TICK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                FocusLockApp(
                    isLockTaskActive = isLockTaskActive,
                    isLockTaskBootShield = isLockTaskBootShield,
                    isLockTaskStarting = isLockTaskStarting,
                    lockTaskRemainingSeconds = lockTaskRemainingSeconds,
                    lockTaskStatusMessage = lockTaskStatusMessage,
                    onStartLockTaskTest = ::startLockTaskTest,
                    onExitLockTask = {
                        exitLockTask(
                            reason = "manual_exit",
                            statusMessage = "Lock Task exited manually."
                        )
                    }
                )
            }
        }
        reconcileActiveLockTaskSession(source = "onCreate")
        if (savedInstanceState == null) {
            handleBootShieldIntent(intent, source = "onCreate")
        } else {
            clearBootShieldExtra(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleBootShieldIntent(intent, source = "onNewIntent")
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            consumePendingBootShieldTrigger()
        }
    }

    override fun onResume() {
        super.onResume()
        reconcileActiveLockTaskSession(source = "onResume")
        consumePendingBootShieldTrigger()
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing && (isLockTaskActive || isInSystemLockTaskMode())) {
            Log.i(TAG, "LockTask activity finishing in onPause; releasing Lock Task")
            exitLockTask(reason = "activity_finishing", statusMessage = null)
        }
    }

    override fun onDestroy() {
        pendingBootShieldTrigger = false
        cancelLockTaskTimers()
        if (isChangingConfigurations) {
            if (isLockTaskActive || sessionDeadlineElapsedMs > 0L || isInSystemLockTaskMode()) {
                Log.i(TAG, "LockTask surviving configuration change (isChangingConfigurations=true)")
            }
        } else {
            if (isLockTaskActive || isInSystemLockTaskMode()) {
                Log.i(TAG, "LockTask activity destroying; releasing Lock Task")
                exitLockTask(reason = "activity_destroyed", statusMessage = null)
            } else {
                clearSavedLockTaskSession()
            }
        }
        super.onDestroy()
    }

    private fun reconcileActiveLockTaskSession(source: String) {
        val inSystemLockTask = isInSystemLockTaskMode()
        val savedDeadlineMs = sessionDeadlineElapsedMs

        if (!inSystemLockTask) {
            if (savedDeadlineMs > 0L || isLockTaskActive) {
                cancelLockTaskTimers()
                clearSavedLockTaskSession()
                isLockTaskActive = false
                isLockTaskBootShield = false
                lockTaskRemainingSeconds = 0
            }
            return
        }

        if (savedDeadlineMs <= 0L) {
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        val remainingMs = savedDeadlineMs - nowMs
        val effectiveDurationMs = if (sessionDurationMs > 0L) {
            sessionDurationMs.coerceIn(1_000L, LOCK_TASK_MAX_DURATION_MS)
        } else {
            LOCK_TASK_TEST_DURATION_MS
        }
        val durationSeconds = ((effectiveDurationMs + 999L) / 1_000L)
            .toInt()
            .coerceIn(1, BOOT_SHIELD_SECONDS)
        val modeLabel = if (sessionIsBootShield) "BootShield" else "LockTask"

        if (remainingMs <= 0L) {
            val reason = if (isLockTaskActive) {
                "deadline_elapsed_on_resume"
            } else {
                "failsafe_expired_after_recreate"
            }
            Log.i(
                TAG,
                "$modeLabel deadline expired ($source, reason=$reason, remainingMs=$remainingMs, elapsedMs=$nowMs); exiting Lock Task"
            )
            exitLockTask(
                reason = reason,
                statusMessage = "Lock Task exited automatically after ${durationSeconds}s failsafe."
            )
            return
        }

        if (!isLockTaskActive || lockTaskDeadlineElapsedMs != savedDeadlineMs) {
            val remainingSeconds = ((remainingMs + 999L) / 1_000L)
                .toInt()
                .coerceIn(1, durationSeconds)
            activeLockTaskDurationSeconds = durationSeconds
            activeLockTaskModeLabel = modeLabel
            isLockTaskActive = true
            isLockTaskBootShield = sessionIsBootShield
            lockTaskRemainingSeconds = remainingSeconds
            lockTaskStatusMessage = if (sessionIsBootShield) {
                "Boot Shield active — auto-exiting in ${remainingSeconds}s."
            } else {
                "Lock Task active — auto-exiting in ${remainingSeconds}s."
            }
            scheduleLockTaskTimers(savedDeadlineMs, remainingMs)
            Log.i(
                TAG,
                "LockTask restored after recreate (remainingMs=$remainingMs, durationMs=$effectiveDurationMs, path=$sessionPath, source=$source)"
            )
        }
    }

    private fun clearBootShieldExtra(targetIntent: Intent?) {
        if (targetIntent == null) return
        if (targetIntent.hasExtra(EXTRA_BOOT_SHIELD_TRIGGER)) {
            targetIntent.removeExtra(EXTRA_BOOT_SHIELD_TRIGGER)
            setIntent(targetIntent)
        }
    }

    private fun handleBootShieldIntent(targetIntent: Intent?, source: String) {
        if (targetIntent == null) return
        val triggered = targetIntent.getBooleanExtra(EXTRA_BOOT_SHIELD_TRIGGER, false)
        // Always clear immediately so configuration changes or recents relaunch cannot re-trigger
        clearBootShieldExtra(targetIntent)
        if (!triggered) return

        if ((targetIntent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            Log.i(TAG, "BootShield ignored ($source): launched from recents history")
            return
        }

        Log.i(TAG, "BootShield trigger received ($source, elapsedMs=${SystemClock.elapsedRealtime()})")
        pendingBootShieldTrigger = true
    }

    private fun consumePendingBootShieldTrigger() {
        if (!pendingBootShieldTrigger) return
        pendingBootShieldTrigger = false
        startLockTaskSession(isBootShield = true, durationMs = BOOT_SHIELD_DURATION_MS)
    }

    private fun isInSystemLockTaskMode(): Boolean {
        return try {
            val am = getSystemService(ActivityManager::class.java)
            am != null && am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        } catch (_: Exception) {
            false
        }
    }

    private fun scheduleLockTaskTimers(deadlineElapsedMs: Long, durationMs: Long) {
        cancelLockTaskTimers()
        lockTaskDeadlineElapsedMs = deadlineElapsedMs
        mainHandler.postDelayed(lockTaskFailsafeRunnable, durationMs)
        mainHandler.postDelayed(lockTaskCountdownRunnable, LOCK_TASK_TICK_INTERVAL_MS)
    }

    private fun cancelLockTaskTimers() {
        mainHandler.removeCallbacks(lockTaskFailsafeRunnable)
        mainHandler.removeCallbacks(lockTaskCountdownRunnable)
        lockTaskDeadlineElapsedMs = 0L
    }

    private fun startLockTaskTest() {
        startLockTaskSession(isBootShield = false, durationMs = LOCK_TASK_TEST_DURATION_MS)
    }

    private fun enterLockTaskNow(
        isBootShield: Boolean,
        durationMs: Long,
        path: String,
        requestStartElapsedMs: Long
    ) {
        val modeLabel = if (isBootShield) "BootShield" else "LockTask"
        val durationSeconds = ((durationMs + 999L) / 1_000L)
            .toInt()
            .coerceIn(1, BOOT_SHIELD_SECONDS)
        val nowMs = SystemClock.elapsedRealtime()
        val deadlineMs = nowMs + durationMs

        sessionDeadlineElapsedMs = deadlineMs
        sessionDurationMs = durationMs
        sessionIsBootShield = isBootShield
        sessionPath = path

        activeLockTaskDurationSeconds = durationSeconds
        activeLockTaskModeLabel = modeLabel
        isLockTaskActive = true
        isLockTaskBootShield = isBootShield
        lockTaskRemainingSeconds = durationSeconds
        lockTaskStatusMessage = if (isBootShield) {
            "Boot Shield active — auto-exiting in ${durationSeconds}s."
        } else {
            "Lock Task active — auto-exiting in ${durationSeconds}s."
        }
        scheduleLockTaskTimers(deadlineMs, durationMs)

        try {
            Log.i(
                TAG,
                "$modeLabel entering via startLockTask() (path=$path, failsafe=${durationSeconds}s, elapsedMs=$nowMs, dtMs=${nowMs - requestStartElapsedMs})"
            )
            startLockTask()
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(
                TAG,
                "$modeLabel started (path=$path, elapsedMs=$startedMs, dtMs=${startedMs - requestStartElapsedMs})"
            )
        } catch (e: IllegalStateException) {
            Log.e(TAG, "startLockTask() failed with IllegalStateException (path=$path)", e)
            cancelLockTaskTimers()
            clearSavedLockTaskSession()
            isLockTaskActive = false
            isLockTaskBootShield = false
            lockTaskRemainingSeconds = 0
            lockTaskStatusMessage = "Failed to start Lock Task: ${e.localizedMessage ?: "IllegalStateException"}"
        } catch (e: SecurityException) {
            Log.e(TAG, "startLockTask() failed with SecurityException (path=$path)", e)
            cancelLockTaskTimers()
            clearSavedLockTaskSession()
            isLockTaskActive = false
            isLockTaskBootShield = false
            lockTaskRemainingSeconds = 0
            lockTaskStatusMessage = "Lock Task denied: ${e.localizedMessage ?: "SecurityException"}"
        }
    }

    private fun startLockTaskSession(isBootShield: Boolean, durationMs: Long) {
        if (isLockTaskActive || isLockTaskStarting) return
        val clampedDurationMs = durationMs.coerceIn(1_000L, LOCK_TASK_MAX_DURATION_MS)
        val requestStartElapsedMs = SystemClock.elapsedRealtime()
        isLockTaskStarting = true
        val modeLabel = if (isBootShield) "BootShield" else "LockTask"
        lockTaskStatusMessage = if (isBootShield) {
            "Verifying Boot Shield eligibility..."
        } else {
            "Verifying Lock Task allowlist..."
        }
        Log.i(TAG, "$modeLabel start requested (durationMs=$clampedDurationMs, elapsedMs=$requestStartElapsedMs)")

        if (isBootShield) {
            var launchedAsyncFallback = false
            try {
                val shieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(applicationContext)
                if (!shieldEnabled) {
                    Log.i(TAG, "BootShield aborted: bootShieldEnabled is false")
                    lockTaskStatusMessage = null
                    return
                }
                val ownerActive = AppSuspensionManager.isDeviceOwner(applicationContext)
                if (!ownerActive) {
                    Log.w(TAG, "BootShield not permitted: isDeviceOwner=false")
                    lockTaskStatusMessage = "Lock Task not permitted: FocusLock is not set as Device Owner."
                    return
                }
                val currentBootCount = WatchdogPreferences.getCurrentBootCount(applicationContext)
                if (currentBootCount == WatchdogPreferences.BOOT_COUNT_UNSET) {
                    Log.w(TAG, "BootShield aborted: Settings.Global.BOOT_COUNT unavailable")
                    lockTaskStatusMessage = "Boot Shield skipped: boot count unavailable."
                    return
                }
                val lastShieldedBootCount = WatchdogPreferences.getLastShieldedBootCountDirectBoot(applicationContext)
                if (currentBootCount == lastShieldedBootCount) {
                    Log.i(TAG, "BootShield aborted: already shielded for bootCount=$currentBootCount")
                    lockTaskStatusMessage = null
                    return
                }
                if (isFinishing || isDestroyed) {
                    Log.w(TAG, "BootShield aborted: activity finishing or destroyed before startLockTask()")
                    return
                }

                // FAST PATH: skip async allowlist round-trip when Lock Task is already permitted
                if (AppSuspensionManager.isLockTaskPermitted(this)) {
                    val fastCheckMs = SystemClock.elapsedRealtime()
                    Log.i(
                        TAG,
                        "BootShield path=fast_path (bootCount=$currentBootCount, elapsedMs=$fastCheckMs, dtMs=${fastCheckMs - requestStartElapsedMs})"
                    )
                    // Persist lastShieldedBootCount synchronously BEFORE startLockTask() to prevent any crash boot loop
                    val persisted = WatchdogPreferences.setLastShieldedBootCountDirectBoot(
                        applicationContext,
                        currentBootCount
                    )
                    if (!persisted) {
                        Log.e(
                            TAG,
                            "BootShield aborted: failed to persist lastShieldedBootCount=$currentBootCount before startLockTask()"
                        )
                        lockTaskStatusMessage = "Boot Shield aborted: failed to persist boot guard."
                        return
                    }
                    Log.i(
                        TAG,
                        "BootShield persisted lastShieldedBootCount=$currentBootCount before startLockTask() (path=fast_path, elapsedMs=${SystemClock.elapsedRealtime()})"
                    )
                    if (isFinishing || isDestroyed) {
                        Log.w(TAG, "BootShield aborted: activity finishing or destroyed after persisting bootCount")
                        return
                    }
                    enterLockTaskNow(
                        isBootShield = true,
                        durationMs = clampedDurationMs,
                        path = "fast_path",
                        requestStartElapsedMs = requestStartElapsedMs
                    )
                    return
                }

                // FALLBACK PATH: allowlist off main thread only when not already permitted
                Log.i(
                    TAG,
                    "BootShield path=allowlist_fallback (bootCount=$currentBootCount, elapsedMs=${SystemClock.elapsedRealtime()})"
                )
                launchedAsyncFallback = true
                lifecycleScope.launch {
                    try {
                        val (allowlisted, permitted, ownerNow) = withContext(Dispatchers.IO) {
                            val isOwner = AppSuspensionManager.isDeviceOwner(applicationContext)
                            val ensured = AppSuspensionManager.ensureLockTaskAllowlisted(applicationContext)
                            val isPermitted = AppSuspensionManager.isLockTaskPermitted(applicationContext)
                            Triple(ensured, isPermitted, isOwner)
                        }

                        if (isFinishing || isDestroyed) {
                            Log.w(TAG, "BootShield aborted: activity finishing or destroyed before startLockTask()")
                            return@launch
                        }

                        if (!allowlisted || !permitted) {
                            Log.w(
                                TAG,
                                "BootShield not permitted (path=allowlist_fallback): isDeviceOwner=$ownerNow, allowlisted=$allowlisted, permitted=$permitted"
                            )
                            lockTaskStatusMessage = if (!ownerNow) {
                                "Lock Task not permitted: FocusLock is not set as Device Owner."
                            } else {
                                "Lock Task not permitted: $packageName is not allowlisted by DevicePolicyManager."
                            }
                            return@launch
                        }

                        // Persist lastShieldedBootCount synchronously BEFORE startLockTask() to prevent any crash boot loop
                        val persisted = WatchdogPreferences.setLastShieldedBootCountDirectBoot(
                            applicationContext,
                            currentBootCount
                        )
                        if (!persisted) {
                            Log.e(
                                TAG,
                                "BootShield aborted: failed to persist lastShieldedBootCount=$currentBootCount before startLockTask()"
                            )
                            lockTaskStatusMessage = "Boot Shield aborted: failed to persist boot guard."
                            return@launch
                        }
                        Log.i(
                            TAG,
                            "BootShield persisted lastShieldedBootCount=$currentBootCount before startLockTask() (path=allowlist_fallback, elapsedMs=${SystemClock.elapsedRealtime()})"
                        )
                        if (isFinishing || isDestroyed) {
                            Log.w(TAG, "BootShield aborted: activity finishing or destroyed after persisting bootCount")
                            return@launch
                        }

                        enterLockTaskNow(
                            isBootShield = true,
                            durationMs = clampedDurationMs,
                            path = "allowlist_fallback",
                            requestStartElapsedMs = requestStartElapsedMs
                        )
                    } finally {
                        isLockTaskStarting = false
                    }
                }
            } finally {
                if (!launchedAsyncFallback) {
                    isLockTaskStarting = false
                }
            }
            return
        }

        lifecycleScope.launch {
            try {
                val (allowlisted, permitted, ownerActive) = withContext(Dispatchers.IO) {
                    val isOwner = AppSuspensionManager.isDeviceOwner(applicationContext)
                    val ensured = AppSuspensionManager.ensureLockTaskAllowlisted(applicationContext)
                    val isPermitted = AppSuspensionManager.isLockTaskPermitted(applicationContext)
                    Triple(ensured, isPermitted, isOwner)
                }

                if (isFinishing || isDestroyed) {
                    Log.w(TAG, "$modeLabel aborted: activity finishing or destroyed before startLockTask()")
                    return@launch
                }

                if (!allowlisted || !permitted) {
                    Log.w(
                        TAG,
                        "$modeLabel not permitted: isDeviceOwner=$ownerActive, allowlisted=$allowlisted, permitted=$permitted"
                    )
                    lockTaskStatusMessage = if (!ownerActive) {
                        "Lock Task not permitted: FocusLock is not set as Device Owner."
                    } else {
                        "Lock Task not permitted: $packageName is not allowlisted by DevicePolicyManager."
                    }
                    return@launch
                }

                enterLockTaskNow(
                    isBootShield = false,
                    durationMs = clampedDurationMs,
                    path = "manual_test",
                    requestStartElapsedMs = requestStartElapsedMs
                )
            } finally {
                isLockTaskStarting = false
            }
        }
    }

    private fun exitLockTask(reason: String, statusMessage: String?) {
        cancelLockTaskTimers()
        clearSavedLockTaskSession()
        val wasActive = isLockTaskActive
        val inSystemLockTask = isInSystemLockTaskMode()
        isLockTaskActive = false
        isLockTaskBootShield = false
        lockTaskRemainingSeconds = 0

        if (!wasActive && !inSystemLockTask) {
            return
        }

        try {
            Log.i(TAG, "LockTask exiting via stopLockTask() (reason=$reason)")
            stopLockTask()
            Log.i(TAG, "LockTask exited cleanly (reason=$reason)")
            if (statusMessage != null) {
                lockTaskStatusMessage = statusMessage
            }
        } catch (e: IllegalStateException) {
            Log.e(TAG, "stopLockTask() failed with IllegalStateException (reason=$reason)", e)
            if (statusMessage != null) {
                lockTaskStatusMessage = "Failed to exit Lock Task: ${e.localizedMessage ?: "IllegalStateException"}"
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "stopLockTask() failed with SecurityException (reason=$reason)", e)
            if (statusMessage != null) {
                lockTaskStatusMessage = "Lock Task exit denied: ${e.localizedMessage ?: "SecurityException"}"
            }
        }
    }
}

private fun loadInstalledAccessibilityServices(context: Context): List<InstalledAccessibilityItem> {
    val appContext = context.applicationContext
    val am = appContext.getSystemService(AccessibilityManager::class.java) ?: return emptyList()
    val pm = appContext.packageManager
    return am.installedAccessibilityServiceList
        .mapNotNull { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@mapNotNull null
            val component = ComponentName(serviceInfo.packageName, serviceInfo.name)
            val label = runCatching { serviceInfo.loadLabel(pm)?.toString()?.trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: serviceInfo.packageName
            InstalledAccessibilityItem(
                label = label,
                componentString = component.flattenToString()
            )
        }
        .distinctBy { it.componentString }
        .sortedBy { it.label.lowercase() }
}

private data class LockPolicySnapshot(
    val policyStatus: SystemPolicyStatus,
    val bootShieldEnabled: Boolean,
    val hideBootShieldExit: Boolean,
    val pendingCooldowns: Map<String, PendingCooldown>,
    val remainingByKey: Map<String, Long>,
    val armedDurations: Map<String, Long>,
    val preferredDurations: Map<String, Long>,
    val autoSuspendedBrowsers: Boolean = false
)

private data class LockMutationOutcome(
    val success: Boolean,
    val verifiedArmed: Boolean,
    val errorMessage: String? = null
)

private fun lockDisplayTitle(lockKey: String): String {
    return when (lockKey) {
        CooldownManager.LOCK_KEY_INSTALL -> "Global Install Lock"
        CooldownManager.LOCK_KEY_UNINSTALL -> "Global Uninstall Lock"
        CooldownManager.LOCK_KEY_BOOT_SHIELD -> "Boot Shield (20s on Boot)"
        CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> "Hide Boot Shield Exit Button"
        CooldownManager.LOCK_KEY_TIME_TAMPER -> "Time Tamper Lock"
        CooldownManager.LOCK_KEY_USER_CONTROL -> "Force-Stop & Clear-Data Lock"
        CooldownManager.LOCK_KEY_PROFILE -> "Block Private Space & New Users"
        CooldownManager.LOCK_KEY_SAFE_BOOT -> "Safe Mode Lock"
        CooldownManager.LOCK_KEY_ADB -> "ADB Debugging Lock"
        CooldownManager.LOCK_KEY_LAUNCHER -> "Lock Default Launcher"
        CooldownManager.LOCK_KEY_DEFAULT_APPS -> "Lock Default Apps Settings"
        CooldownManager.LOCK_KEY_RECENTS -> "Block Recent Apps"
        CooldownManager.LOCK_KEY_BROWSER -> "Chrome-Only Browser Lock"
        CooldownManager.LOCK_KEY_CHROME_POLICY -> "Managed Chrome Policy Lock"
        CooldownManager.LOCK_KEY_DNS -> "Custom Private DNS & VPN Lock"
        else -> lockKey
    }
}

private fun batchExecutionOrder(lockKey: String): Int {
    return when (lockKey) {
        CooldownManager.LOCK_KEY_LAUNCHER -> 10
        CooldownManager.LOCK_KEY_BROWSER -> 20
        CooldownManager.LOCK_KEY_CHROME_POLICY -> 25
        CooldownManager.LOCK_KEY_DNS -> 30
        CooldownManager.LOCK_KEY_DEFAULT_APPS -> 40
        CooldownManager.LOCK_KEY_RECENTS -> 50
        CooldownManager.LOCK_KEY_ADB -> 100
        else -> 60
    }
}

private fun loadFullLockSnapshotOnIo(appContext: Context): LockPolicySnapshot {
    val autoSuspendedBrowsers = BrowserDnsPolicyManager.sweepAndEnforceSecondaryBrowsersIfArmed(appContext)
    val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
    val bootShieldNow = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
    val hideExitNow = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
    val activeKeys = SystemPolicyManager.getActiveLockKeys(
        status = status,
        bootShieldEnabled = bootShieldNow,
        hideBootShieldExitButton = hideExitNow
    )

    // Clean up any orphaned pending cooldowns for locks verified as already disarmed
    val initialPending = CooldownManager.getAllPendingCooldowns(appContext)
    var prunedOrphan = false
    for (pendingKey in initialPending.keys) {
        val isPrefBackedKey = pendingKey == CooldownManager.LOCK_KEY_BOOT_SHIELD ||
            pendingKey == CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT
        if (!activeKeys.contains(pendingKey) && (isOwner || isPrefBackedKey)) {
            CooldownManager.cancelCooldown(appContext, pendingKey)
            CooldownManager.clearArmedDuration(appContext, pendingKey)
            prunedOrphan = true
        }
    }

    val armed = CooldownManager.backfillMissingArmedDurations(appContext, activeKeys)
    val preferred = CooldownManager.getAllPreferredDurations(appContext)
    val pending = if (prunedOrphan) {
        CooldownManager.getAllPendingCooldowns(appContext)
    } else {
        initialPending
    }
    val remaining = CooldownManager.computeRemainingMap(appContext, pending)
    return LockPolicySnapshot(
        policyStatus = status,
        bootShieldEnabled = bootShieldNow,
        hideBootShieldExit = hideExitNow,
        pendingCooldowns = pending,
        remainingByKey = remaining,
        armedDurations = armed,
        preferredDurations = preferred,
        autoSuspendedBrowsers = autoSuspendedBrowsers
    )
}

private fun armLockKeyOnIo(
    appContext: Context,
    lockKey: String,
    requestedDurationMs: Long,
    dnsHostOverride: String? = null
): LockMutationOutcome {
    val preStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
    val wasAlreadyArmed = SystemPolicyManager.getActiveLockKeys(
        status = preStatus,
        bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext),
        hideBootShieldExitButton = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
    ).contains(lockKey)
    val existingArmedMs = if (wasAlreadyArmed) {
        CooldownManager.getArmedDurationMs(appContext, lockKey)
    } else {
        0L
    }
    val resolvedDurationMs = maxOf(
        CooldownManager.resolveLockDurationMs(lockKey, requestedDurationMs),
        existingArmedMs
    )
    val outcome: LockMutationOutcome = when (lockKey) {
        CooldownManager.LOCK_KEY_INSTALL -> {
            val res = SystemPolicyManager.setInstallLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isInstallLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_UNINSTALL -> {
            val res = SystemPolicyManager.setUninstallLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isUninstallLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_BOOT_SHIELD -> {
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                LockMutationOutcome(
                    success = false,
                    verifiedArmed = false,
                    errorMessage = "FocusLock is not set as Device Owner"
                )
            } else {
                val saved = WatchdogPreferences.setBootShieldEnabledDirectBoot(appContext, true)
                val verified = saved && WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
                if (verified) {
                    val permitted = AppSuspensionManager.ensureLockTaskAllowlisted(appContext)
                    Log.i(
                        "FocusLock",
                        "BootShield toggle ON: pre-allowlist complete (permitted=$permitted, elapsedMs=${SystemClock.elapsedRealtime()})"
                    )
                }
                LockMutationOutcome(
                    success = verified,
                    verifiedArmed = verified,
                    errorMessage = if (verified) null else "Failed to persist Boot Shield preference"
                )
            }
        }

        CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> {
            if (!AppSuspensionManager.isDeviceOwner(appContext)) {
                LockMutationOutcome(
                    success = false,
                    verifiedArmed = false,
                    errorMessage = "FocusLock is not set as Device Owner"
                )
            } else {
                val saved = WatchdogPreferences.setHideBootShieldExitButtonDirectBoot(appContext, true)
                val verified = saved && WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                LockMutationOutcome(
                    success = verified,
                    verifiedArmed = verified,
                    errorMessage = if (verified) null else "Failed to persist Boot Shield exit hide preference"
                )
            }
        }

        CooldownManager.LOCK_KEY_TIME_TAMPER -> {
            val res = SystemPolicyManager.setTimeTamperLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isTimeTamperLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_USER_CONTROL -> {
            val res = SystemPolicyManager.setUserControlLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isUserControlLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_PROFILE -> {
            val res = SystemPolicyManager.setProfileCreationBlocked(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isProfileBlockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_SAFE_BOOT -> {
            val res = SystemPolicyManager.setSafeBootLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isSafeBootLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_ADB -> {
            val res = SystemPolicyManager.setAdbLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isAdbLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_LAUNCHER -> {
            val res = SystemPolicyManager.setLauncherLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isLauncherLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_DEFAULT_APPS -> {
            val res = SystemPolicyManager.setDefaultAppsLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isDefaultAppsLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_RECENTS -> {
            val res = SystemPolicyManager.setRecentsLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isRecentsLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_BROWSER -> {
            val res = BrowserDnsPolicyManager.setBrowserLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.isArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_CHROME_POLICY -> {
            val res = BrowserDnsPolicyManager.setChromePolicyLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.isArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_DNS -> {
            val res = BrowserDnsPolicyManager.armDnsLock(appContext, dnsHostOverride)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.isArmed,
                errorMessage = res.errorMessage
            )
        }

        else -> LockMutationOutcome(
            success = false,
            verifiedArmed = false,
            errorMessage = "Unknown lock key: $lockKey"
        )
    }

    if (outcome.verifiedArmed && !wasAlreadyArmed) {
        CooldownManager.cancelCooldown(appContext, lockKey)
        CooldownManager.recordArmedDuration(appContext, lockKey, resolvedDurationMs)
        CooldownManager.setPreferredDurationMs(appContext, lockKey, resolvedDurationMs)
    } else if (outcome.verifiedArmed) {
        CooldownManager.backfillMissingArmedDurations(appContext, setOf(lockKey))
    }
    return outcome
}

private fun unlockLockKeyOnIo(
    appContext: Context,
    lockKey: String
): Pair<Boolean, String?> {
    if (lockKey == CooldownManager.LOCK_KEY_LAUNCHER) {
        val liveStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
        if (liveStatus.isRecentsLockArmed) {
            return false to "Unlock Block Recent Apps first before releasing the default launcher."
        }
    }

    if (!CooldownManager.isReadyToUnlock(appContext, lockKey)) {
        val rem = CooldownManager.getRemainingMs(appContext, lockKey)
        return false to "Cooldown still active (${CooldownManager.formatRemainingTime(rem)} remaining)."
    }

    val (verifiedDisarmed, errorMsg) = when (lockKey) {
        CooldownManager.LOCK_KEY_INSTALL -> {
            val res = SystemPolicyManager.setInstallLock(appContext, false)
            (!res.status.isInstallLockArmed) to (res.errorMessage ?: "Failed to unlock Global Install Lock")
        }

        CooldownManager.LOCK_KEY_UNINSTALL -> {
            val res = SystemPolicyManager.setUninstallLock(appContext, false)
            (!res.status.isUninstallLockArmed) to (res.errorMessage ?: "Failed to unlock Global Uninstall Lock")
        }

        CooldownManager.LOCK_KEY_BOOT_SHIELD -> {
            val saved = WatchdogPreferences.setBootShieldEnabledDirectBoot(appContext, false)
            val verifiedOff = saved && !WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
            verifiedOff to "Failed to disable Boot Shield preference"
        }

        CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> {
            val saved = WatchdogPreferences.setHideBootShieldExitButtonDirectBoot(appContext, false)
            val verifiedOff = saved && !WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
            verifiedOff to "Failed to restore Boot Shield exit button"
        }

        CooldownManager.LOCK_KEY_TIME_TAMPER -> {
            val res = SystemPolicyManager.setTimeTamperLock(appContext, false)
            (!res.status.isTimeTamperLockArmed) to (res.errorMessage ?: "Failed to unlock Time Tamper Lock")
        }

        CooldownManager.LOCK_KEY_USER_CONTROL -> {
            val res = SystemPolicyManager.setUserControlLock(appContext, false)
            (!res.status.isUserControlLockArmed) to (res.errorMessage ?: "Failed to unlock Force-Stop Lock")
        }

        CooldownManager.LOCK_KEY_PROFILE -> {
            val res = SystemPolicyManager.setProfileCreationBlocked(appContext, false)
            (!res.status.isProfileBlockArmed) to (res.errorMessage ?: "Failed to unlock Profile & User Block")
        }

        CooldownManager.LOCK_KEY_SAFE_BOOT -> {
            val res = SystemPolicyManager.setSafeBootLock(appContext, false)
            (!res.status.isSafeBootLockArmed) to (res.errorMessage ?: "Failed to unlock Safe Mode Lock")
        }

        CooldownManager.LOCK_KEY_ADB -> {
            val res = SystemPolicyManager.setAdbLock(appContext, false)
            (!res.status.isAdbLockArmed) to (res.errorMessage ?: "Failed to unlock ADB Debugging Lock")
        }

        CooldownManager.LOCK_KEY_LAUNCHER -> {
            val res = SystemPolicyManager.setLauncherLock(appContext, false)
            (!res.status.isLauncherLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Default Launcher Lock")
        }

        CooldownManager.LOCK_KEY_DEFAULT_APPS -> {
            val res = SystemPolicyManager.setDefaultAppsLock(appContext, false)
            (!res.status.isDefaultAppsLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Default Apps Lock")
        }

        CooldownManager.LOCK_KEY_RECENTS -> {
            val res = SystemPolicyManager.setRecentsLock(appContext, false)
            (!res.status.isRecentsLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Recent Apps Block")
        }

        CooldownManager.LOCK_KEY_BROWSER -> {
            val res = BrowserDnsPolicyManager.setBrowserLock(appContext, false)
            (!res.isArmed && res.success) to (res.errorMessage ?: "Failed to unlock Chrome-Only Browser Lock")
        }

        CooldownManager.LOCK_KEY_CHROME_POLICY -> {
            val res = BrowserDnsPolicyManager.setChromePolicyLock(appContext, false)
            (!res.isArmed && res.success) to (res.errorMessage ?: "Failed to unlock Managed Chrome Policy Lock")
        }

        CooldownManager.LOCK_KEY_DNS -> {
            val res = BrowserDnsPolicyManager.disarmDnsLock(appContext)
            (!res.isArmed && res.success) to (res.errorMessage ?: "Failed to unlock Private DNS & VPN Lock")
        }

        else -> false to "Unknown lock key: $lockKey"
    }

    return if (verifiedDisarmed) {
        CooldownManager.consumeAndClearCooldown(appContext, lockKey)
        CooldownManager.clearArmedDuration(appContext, lockKey)
        true to null
    } else {
        false to errorMsg
    }
}

@Composable
private fun FocusLockApp(
    isLockTaskActive: Boolean,
    isLockTaskBootShield: Boolean,
    isLockTaskStarting: Boolean,
    lockTaskRemainingSeconds: Int,
    lockTaskStatusMessage: String?,
    onStartLockTaskTest: () -> Unit,
    onExitLockTask: () -> Unit
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val jobHolder = remember { AsyncJobHolder() }

    fun checkWriteSecureSettings(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun checkNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSuspendedOnly by rememberSaveable { mutableStateOf(false) }

    var isDeviceOwner by remember { mutableStateOf(AppSuspensionManager.isDeviceOwner(appContext)) }
    var hasSecureSettings by remember { mutableStateOf(checkWriteSecureSettings()) }
    var hasNotifications by remember { mutableStateOf(checkNotificationPermission()) }

    var installedServices by remember { mutableStateOf<List<InstalledAccessibilityItem>>(emptyList()) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var hasLoadedAppsOnce by remember { mutableStateOf(false) }
    var isRefreshingApps by remember { mutableStateOf(false) }
    var busyPackages by remember { mutableStateOf<Set<String>>(emptySet()) }

    var systemPolicyStatus by remember { mutableStateOf(SystemPolicyStatus()) }
    var hasLoadedPolicyOnce by remember { mutableStateOf(false) }
    var pendingCooldowns by remember { mutableStateOf<Map<String, PendingCooldown>>(emptyMap()) }
    var cooldownRemainingByKey by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var armedDurations by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var preferredDurations by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var busyLockKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isBatchArming by remember { mutableStateOf(false) }
    var batchExpanded by rememberSaveable { mutableStateOf(false) }
    var batchDurationMs by rememberSaveable { mutableLongStateOf(CooldownManager.DURATION_30S_MS) }
    var batchSelectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingConfirmation by remember { mutableStateOf<PendingArmConfirmation?>(null) }
    var dnsHostInput by rememberSaveable {
        mutableStateOf(WatchdogPreferences.DEFAULT_DNS_PROVIDER_HOSTNAME)
    }
    var dnsHostEditedLocally by rememberSaveable { mutableStateOf(false) }

    var isUnhidingAll by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val isWatchdogRunning by AccessibilityWatchdogService.isRunning.collectAsState()
    val guardedServices by WatchdogPreferences.guardedServicesFlow(appContext)
        .collectAsState(initial = emptySet())
    val initialBootShieldEnabled = remember(appContext) {
        WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
    }
    val bootShieldEnabled by WatchdogPreferences.bootShieldEnabledFlow(appContext)
        .collectAsState(initial = initialBootShieldEnabled)
    val hiddenPackages by WatchdogPreferences.hiddenPackagesFlow(appContext)
        .collectAsState(initial = emptySet())
    val initialHideBootShieldExit = remember(appContext) {
        WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
    }
    val hideBootShieldExitButton by WatchdogPreferences.hideBootShieldExitButtonFlow(appContext)
        .collectAsState(initial = initialHideBootShieldExit)

    val showExitLockTaskButton = !(hideBootShieldExitButton && isLockTaskBootShield)

    val lockSpecs = remember(
        isDeviceOwner,
        systemPolicyStatus,
        bootShieldEnabled,
        hideBootShieldExitButton
    ) {
        buildLockFeatureSpecs(
            isDeviceOwner = isDeviceOwner,
            policyStatus = systemPolicyStatus,
            bootShieldEnabled = bootShieldEnabled,
            hideBootShieldExitButton = hideBootShieldExitButton
        )
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifications = granted
    }

    fun triggerAppsRefresh(includeSystem: Boolean) {
        jobHolder.appsRefreshJob?.cancel()
        val requestId = ++jobHolder.appsRequestId
        isRefreshingApps = true
        jobHolder.appsRefreshJob = scope.launch {
            val apps = withContext(Dispatchers.IO) {
                AppSuspensionManager.loadApps(appContext, includeSystem = includeSystem)
            }
            if (requestId == jobHolder.appsRequestId) {
                installedApps = apps
                hasLoadedAppsOnce = true
                isRefreshingApps = false
            }
        }
    }

    fun applyLockSnapshot(snapshot: LockPolicySnapshot) {
        systemPolicyStatus = snapshot.policyStatus
        pendingCooldowns = snapshot.pendingCooldowns
        cooldownRemainingByKey = snapshot.remainingByKey
        armedDurations = snapshot.armedDurations
        preferredDurations = snapshot.preferredDurations
        if (!dnsHostEditedLocally || snapshot.policyStatus.isDnsLockArmed) {
            dnsHostInput = snapshot.policyStatus.browserDns.livePrivateDnsHost
                ?: snapshot.policyStatus.browserDns.configuredDnsHost
            dnsHostEditedLocally = false
        }
        hasLoadedPolicyOnce = true
        if (snapshot.autoSuspendedBrowsers && busyPackages.isEmpty()) {
            triggerAppsRefresh(showSystemApps)
        }
    }

    fun triggerRefresh() {
        jobHolder.refreshJob?.cancel()
        val policyReqId = ++jobHolder.policyRequestId
        jobHolder.refreshJob = scope.launch {
            if (busyLockKeys.isEmpty() && !isBatchArming) {
                val snapshot = withContext(Dispatchers.IO) {
                    loadFullLockSnapshotOnIo(appContext)
                }
                if (policyReqId == jobHolder.policyRequestId &&
                    busyLockKeys.isEmpty() &&
                    !isBatchArming
                ) {
                    applyLockSnapshot(snapshot)
                }
            }

            val services = withContext(Dispatchers.IO) {
                loadInstalledAccessibilityServices(appContext)
            }
            installedServices = services
        }
        if (busyPackages.isEmpty()) {
            triggerAppsRefresh(showSystemApps)
        }
    }

    fun executeSingleArm(
        lockKey: String,
        explicitDurationMs: Long? = null,
        dnsHostOverride: String? = null
    ) {
        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return
        errorMessage = null
        jobHolder.refreshJob?.cancel()
        jobHolder.policyRequestId++
        busyLockKeys = busyLockKeys + lockKey
        scope.launch {
            try {
                val (outcome, snapshot, ownerNow) = withContext(Dispatchers.IO) {
                    val targetMs = CooldownManager.resolveLockDurationMs(
                        lockKey,
                        explicitDurationMs ?: CooldownManager.getPreferredDurationMs(appContext, lockKey)
                    )
                    val res = armLockKeyOnIo(appContext, lockKey, targetMs, dnsHostOverride)
                    val snap = loadFullLockSnapshotOnIo(appContext)
                    val owner = AppSuspensionManager.isDeviceOwner(appContext)
                    Triple(res, snap, owner)
                }
                isDeviceOwner = ownerNow
                if (lockKey == CooldownManager.LOCK_KEY_DNS && outcome.verifiedArmed) {
                    dnsHostEditedLocally = false
                }
                applyLockSnapshot(snapshot)
                if (outcome.verifiedArmed) {
                    batchSelectedKeys = batchSelectedKeys - lockKey
                    if ((lockKey == CooldownManager.LOCK_KEY_BROWSER ||
                            lockKey == CooldownManager.LOCK_KEY_RECENTS) &&
                        busyPackages.isEmpty()
                    ) {
                        triggerAppsRefresh(showSystemApps)
                    }
                }
                if (!outcome.success) {
                    errorMessage = outcome.errorMessage ?: "Failed to arm ${lockDisplayTitle(lockKey)}"
                }
            } finally {
                busyLockKeys = busyLockKeys - lockKey
            }
        }
    }

    fun executeBatchArm(
        keysToArm: List<String>,
        requestedBatchDurationMs: Long,
        dnsHostOverride: String? = null
    ) {
        if (!hasLoadedPolicyOnce || keysToArm.isEmpty() || isBatchArming || busyLockKeys.isNotEmpty()) return
        errorMessage = null
        jobHolder.refreshJob?.cancel()
        jobHolder.policyRequestId++
        isBatchArming = true
        scope.launch {
            try {
                val (armedNowKeys, failures, snapshot) = withContext(Dispatchers.IO) {
                    val succeeded = ArrayList<String>()
                    val failedMessages = ArrayList<String>()
                    // Deterministic dependency order: launcher -> browser/chrome/dns -> default_apps -> recents -> core -> adb
                    val orderedKeys = keysToArm.sortedBy(::batchExecutionOrder)
                    var launcherFailedInBatch = false
                    for (lockKey in orderedKeys) {
                        if (lockKey == CooldownManager.LOCK_KEY_RECENTS && launcherFailedInBatch) {
                            failedMessages.add(
                                "${lockDisplayTitle(lockKey)}: Skipped because Lock Default Launcher failed to arm"
                            )
                            continue
                        }
                        val liveStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
                        val liveActive = SystemPolicyManager.getActiveLockKeys(
                            status = liveStatus,
                            bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext),
                            hideBootShieldExitButton = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                        )
                        if (liveActive.contains(lockKey)) {
                            // Already armed: skip without overwriting existing armed snapshot
                            continue
                        }
                        val resolvedMs = CooldownManager.resolveLockDurationMs(
                            lockKey,
                            requestedBatchDurationMs
                        )
                        val res = armLockKeyOnIo(
                            appContext = appContext,
                            lockKey = lockKey,
                            requestedDurationMs = resolvedMs,
                            dnsHostOverride = if (lockKey == CooldownManager.LOCK_KEY_DNS) dnsHostOverride else null
                        )
                        if (res.verifiedArmed) {
                            succeeded.add(lockKey)
                        } else if (lockKey == CooldownManager.LOCK_KEY_LAUNCHER) {
                            launcherFailedInBatch = true
                        }
                        if (!res.success) {
                            failedMessages.add(
                                "${lockDisplayTitle(lockKey)}: ${res.errorMessage ?: "failed"}"
                            )
                        }
                    }
                    val snap = loadFullLockSnapshotOnIo(appContext)
                    Triple(succeeded, failedMessages, snap)
                }
                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                if (armedNowKeys.contains(CooldownManager.LOCK_KEY_DNS)) {
                    dnsHostEditedLocally = false
                }
                applyLockSnapshot(snapshot)
                if (armedNowKeys.isNotEmpty()) {
                    batchSelectedKeys = batchSelectedKeys - armedNowKeys.toSet()
                    if ((armedNowKeys.contains(CooldownManager.LOCK_KEY_BROWSER) ||
                            armedNowKeys.contains(CooldownManager.LOCK_KEY_RECENTS)) &&
                        busyPackages.isEmpty()
                    ) {
                        triggerAppsRefresh(showSystemApps)
                    }
                }
                if (failures.isNotEmpty()) {
                    errorMessage =
                        "Armed ${armedNowKeys.size} lock(s); failed (${failures.size}): ${failures.joinToString(" | ")}"
                }
            } finally {
                isBatchArming = false
            }
        }
    }

    LaunchedEffect(pendingCooldowns, selectedTab) {
        if (pendingCooldowns.isEmpty() || selectedTab != 2) return@LaunchedEffect
        val recordsSnapshot = pendingCooldowns
        while (isActive) {
            val remainingMap = withContext(Dispatchers.IO) {
                CooldownManager.computeRemainingMap(appContext, recordsSnapshot)
            }
            if (cooldownRemainingByKey != remainingMap) {
                cooldownRemainingByKey = remainingMap
            }
            if (remainingMap.values.all { it <= 0L }) break
            delay(1_000L)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                hasSecureSettings = checkWriteSecureSettings()
                hasNotifications = checkNotificationPermission()
                triggerRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            jobHolder.refreshJob?.cancel()
            jobHolder.appsRefreshJob?.cancel()
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        containerColor = BgCanvas
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "FOCUSLOCK // M4A",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = TextPrimary
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RowShape)
                    .background(BgSurface)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TabButton(
                    label = "WATCHDOG",
                    selected = selectedTab == 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        errorMessage = null
                        selectedTab = 0
                    }
                )
                TabButton(
                    label = "SUSPEND",
                    selected = selectedTab == 1,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        errorMessage = null
                        selectedTab = 1
                    }
                )
                TabButton(
                    label = "LOCKS",
                    selected = selectedTab == 2,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        errorMessage = null
                        selectedTab = 2
                    }
                )
            }

            errorMessage?.let { msg ->
                InfoBanner(
                    title = "Notice (tap to dismiss)",
                    body = msg,
                    accentColor = AccentRed,
                    onClick = { errorMessage = null }
                )
            }

            if (isLockTaskActive && selectedTab != 2) {
                LockTaskActiveBanner(
                    remainingSeconds = lockTaskRemainingSeconds,
                    showExitButton = showExitLockTaskButton,
                    onExitLockTask = onExitLockTask
                )
            }

            when (selectedTab) {
                0 -> WatchdogTab(
                    isDeviceOwner = isDeviceOwner,
                    hasSecureSettings = hasSecureSettings,
                    hasNotifications = hasNotifications,
                    isWatchdogRunning = isWatchdogRunning,
                    packageName = appContext.packageName,
                    installedServices = installedServices,
                    guardedServices = guardedServices,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onStartWatchdog = {
                        errorMessage = null
                        try {
                            val intent = Intent(appContext, AccessibilityWatchdogService::class.java)
                            ContextCompat.startForegroundService(appContext, intent)
                        } catch (e: Exception) {
                            errorMessage = e.localizedMessage ?: "Failed to start watchdog"
                        }
                    },
                    onStopWatchdog = {
                        errorMessage = null
                        appContext.stopService(Intent(appContext, AccessibilityWatchdogService::class.java))
                    },
                    onToggleService = { componentString ->
                        scope.launch {
                            WatchdogPreferences.toggleService(appContext, componentString)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                1 -> SuspendAppsTab(
                    isDeviceOwner = isDeviceOwner,
                    isInitialLoading = !hasLoadedAppsOnce && isRefreshingApps,
                    isRefreshing = isRefreshingApps,
                    showSystemApps = showSystemApps,
                    searchQuery = searchQuery,
                    showSuspendedOnly = showSuspendedOnly,
                    packageName = appContext.packageName,
                    apps = installedApps,
                    hiddenPackages = hiddenPackages,
                    busyPackages = busyPackages,
                    isUnhidingAll = isUnhidingAll,
                    onSearchQueryChange = { searchQuery = it },
                    onToggleShowSuspendedOnly = { showSuspendedOnly = !showSuspendedOnly },
                    onToggleShowSystem = {
                        if (busyPackages.isNotEmpty() || isUnhidingAll) return@SuspendAppsTab
                        errorMessage = null
                        val nextShowSystem = !showSystemApps
                        showSystemApps = nextShowSystem
                        triggerAppsRefresh(nextShowSystem)
                    },
                    onToggleSuspend = { appItem, shouldSuspend ->
                        if (isUnhidingAll || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        // Cancel any in-flight refresh and advance requestId so stale results cannot clobber this toggle
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                if (!shouldSuspend &&
                                    BrowserDnsPolicyManager.isManagedSecondaryBrowserWhileArmed(
                                        appContext,
                                        appItem.packageName
                                    )
                                ) {
                                    Result.failure(
                                        IllegalStateException(
                                            "Cannot unsuspend ${appItem.label} while Chrome-Only Browser Lock is armed."
                                        )
                                    )
                                } else if (shouldSuspend &&
                                    appItem.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE &&
                                    BrowserDnsPolicyManager.getBrowserDnsStatus(appContext).isBrowserLockArmed
                                ) {
                                    Result.failure(
                                        IllegalStateException(
                                            "Cannot suspend Google Chrome while Chrome-Only Browser Lock is armed."
                                        )
                                    )
                                } else {
                                    val suspendRes = AppSuspensionManager.setPackageSuspended(
                                        appContext,
                                        appItem.packageName,
                                        shouldSuspend
                                    )
                                    if (suspendRes.isSuccess) {
                                        if (shouldSuspend) {
                                            WatchdogPreferences.addUserSuspendedPackageDirectBoot(
                                                appContext,
                                                appItem.packageName
                                            )
                                        } else {
                                            WatchdogPreferences.removeUserSuspendedPackageDirectBoot(
                                                appContext,
                                                appItem.packageName
                                            )
                                        }
                                    }
                                    suspendRes
                                }
                            }
                            result.onSuccess {
                                installedApps = installedApps.map { existing ->
                                    if (existing.packageName == appItem.packageName) {
                                        existing.copy(isSuspended = shouldSuspend)
                                    } else {
                                        existing
                                    }
                                }
                            }.onFailure { err ->
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = err.localizedMessage ?: "Suspension update failed"
                            }
                            busyPackages = busyPackages - appItem.packageName
                        }
                    },
                    onToggleFreeze = { appItem, shouldHide ->
                        if (isUnhidingAll || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                AppSuspensionManager.setPackageHiddenGuarded(
                                    context = appContext,
                                    packageName = appItem.packageName,
                                    hidden = shouldHide,
                                    allowSystemApp = false
                                )
                            }
                            result.onSuccess {
                                installedApps = installedApps.map { existing ->
                                    if (existing.packageName == appItem.packageName) {
                                        existing.copy(isHidden = shouldHide)
                                    } else {
                                        existing
                                    }
                                }
                            }.onFailure { err ->
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = err.localizedMessage ?: "Freeze update failed"
                            }
                            busyPackages = busyPackages - appItem.packageName
                        }
                    },
                    onUnhideAllFrozen = {
                        if (isUnhidingAll || busyPackages.isNotEmpty()) return@SuspendAppsTab
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        isUnhidingAll = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                AppSuspensionManager.unhideAllTrackedPackages(appContext)
                            }
                            result.onSuccess { summary ->
                                val restoredSet = summary.restoredPackages.toSet()
                                if (restoredSet.isNotEmpty()) {
                                    installedApps = installedApps.map { existing ->
                                        if (restoredSet.contains(existing.packageName)) {
                                            existing.copy(isHidden = false)
                                        } else {
                                            existing
                                        }
                                    }
                                }
                                if (summary.failedPackages.isNotEmpty()) {
                                    errorMessage =
                                        "Unhid ${summary.restoredPackages.size} app(s); failed: ${summary.failedPackages.joinToString(", ")}"
                                }
                                triggerAppsRefresh(showSystemApps)
                            }.onFailure { err ->
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = err.localizedMessage ?: "Failed to unhide frozen apps"
                            }
                            isUnhidingAll = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                else -> LocksTab(
                    isDeviceOwner = isDeviceOwner,
                    isHydrating = !hasLoadedPolicyOnce,
                    packageName = appContext.packageName,
                    lockSpecs = lockSpecs,
                    systemPolicyStatus = systemPolicyStatus,
                    bootShieldEnabled = bootShieldEnabled,
                    hideBootShieldExitButton = hideBootShieldExitButton,
                    preferredDurations = preferredDurations,
                    armedDurations = armedDurations,
                    pendingCooldowns = pendingCooldowns,
                    cooldownRemainingByKey = cooldownRemainingByKey,
                    busyLockKeys = busyLockKeys,
                    isBatchArming = isBatchArming,
                    batchExpanded = batchExpanded,
                    batchDurationMs = batchDurationMs,
                    batchSelectedKeys = batchSelectedKeys,
                    dnsHostInput = dnsHostInput,
                    showExitLockTaskButton = showExitLockTaskButton,
                    isLockTaskActive = isLockTaskActive,
                    isLockTaskStarting = isLockTaskStarting,
                    lockTaskRemainingSeconds = lockTaskRemainingSeconds,
                    lockTaskStatusMessage = lockTaskStatusMessage,
                    onStartLockTaskTest = onStartLockTaskTest,
                    onExitLockTask = onExitLockTask,
                    onToggleBatchExpanded = { batchExpanded = !batchExpanded },
                    onSelectBatchDuration = { nextMs ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        batchDurationMs = nextMs
                    },
                    onToggleBatchKey = { lockKey ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        val spec = lockSpecs.firstOrNull { it.lockKey == lockKey } ?: return@LocksTab
                        if (spec.isArmed || !spec.canArm) return@LocksTab
                        batchSelectedKeys = if (batchSelectedKeys.contains(lockKey)) {
                            batchSelectedKeys - lockKey
                        } else {
                            batchSelectedKeys + lockKey
                        }
                    },
                    onSelectAllSafeBatch = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        batchSelectedKeys = lockSpecs
                            .filter { !it.isArmed && it.canArm && !it.excludedFromSafeBatch }
                            .map { it.lockKey }
                            .toSet()
                    },
                    onClearBatchSelection = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        batchSelectedKeys = emptySet()
                    },
                    onRequestBatchArm = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        val eligibleKeys = lockSpecs
                            .filter { !it.isArmed && it.canArm && batchSelectedKeys.contains(it.lockKey) }
                            .map { it.lockKey }
                        if (eligibleKeys.isEmpty()) return@LocksTab

                        val dnsIncluded = eligibleKeys.contains(CooldownManager.LOCK_KEY_DNS)
                        val validatedDnsHost = if (dnsIncluded) {
                            val validation = BrowserDnsPolicyManager.validateDotHostname(dnsHostInput)
                            if (!validation.isValid) {
                                errorMessage = "Private DNS & VPN Lock: ${validation.errorMessage ?: "Invalid DoT hostname"}"
                                return@LocksTab
                            }
                            validation.normalizedHost
                        } else {
                            null
                        }

                        val adbIncluded = eligibleKeys.contains(CooldownManager.LOCK_KEY_ADB)
                        val resolvedInstallBatchMs = CooldownManager.resolveLockDurationMs(
                            CooldownManager.LOCK_KEY_INSTALL,
                            batchDurationMs
                        )
                        val installHighIncluded = eligibleKeys.contains(CooldownManager.LOCK_KEY_INSTALL) &&
                            resolvedInstallBatchMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS
                        val resolvedDnsBatchMs = CooldownManager.resolveLockDurationMs(
                            CooldownManager.LOCK_KEY_DNS,
                            batchDurationMs
                        )
                        val dnsHighIncluded = dnsIncluded &&
                            resolvedDnsBatchMs >= CooldownManager.DNS_LOCK_CONFIRM_MIN_DURATION_MS

                        if (adbIncluded || installHighIncluded || dnsHighIncluded) {
                            pendingConfirmation = PendingArmConfirmation.BatchHighImpact(
                                selectedLockKeys = eligibleKeys,
                                batchDurationMs = batchDurationMs,
                                adbResolvedMs = if (adbIncluded) {
                                    CooldownManager.resolveLockDurationMs(
                                        CooldownManager.LOCK_KEY_ADB,
                                        batchDurationMs
                                    )
                                } else {
                                    null
                                },
                                installResolvedMs = if (installHighIncluded) resolvedInstallBatchMs else null,
                                dnsResolvedMs = if (dnsHighIncluded) resolvedDnsBatchMs else null,
                                dnsHostname = validatedDnsHost,
                                isAdbAlreadyArmed = systemPolicyStatus.isAdbLockArmed,
                                isInstallAlreadyArmed = systemPolicyStatus.isInstallLockArmed
                            )
                        } else {
                            executeBatchArm(eligibleKeys, batchDurationMs, validatedDnsHost)
                        }
                    },
                    onSelectLockDuration = { lockKey, nextDurationMs ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return@LocksTab
                        val spec = lockSpecs.firstOrNull { it.lockKey == lockKey } ?: return@LocksTab
                        if (spec.isArmed || pendingCooldowns.containsKey(lockKey)) return@LocksTab
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + lockKey
                        scope.launch {
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    val liveStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                    val liveActive = SystemPolicyManager.getActiveLockKeys(
                                        status = liveStatus,
                                        bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext),
                                        hideBootShieldExitButton = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                                    )
                                    val hasPending = CooldownManager.getPendingCooldown(appContext, lockKey) != null
                                    if (!liveActive.contains(lockKey) && !hasPending) {
                                        CooldownManager.setPreferredDurationMs(
                                            appContext,
                                            lockKey,
                                            nextDurationMs
                                        )
                                    }
                                    loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                            } finally {
                                busyLockKeys = busyLockKeys - lockKey
                            }
                        }
                    },
                    onToggleLock = { spec, shouldEnable ->
                        val lockKey = spec.lockKey
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return@LocksTab
                        errorMessage = null
                        if (shouldEnable) {
                            val selectedMs = preferredDurations[lockKey]
                                ?: CooldownManager.defaultDurationForLockKey(lockKey)
                            val resolvedMs = CooldownManager.resolveLockDurationMs(lockKey, selectedMs)
                            when {
                                lockKey == CooldownManager.LOCK_KEY_ADB -> {
                                    pendingConfirmation = PendingArmConfirmation.SingleAdb(
                                        resolvedDurationMs = resolvedMs
                                    )
                                }

                                lockKey == CooldownManager.LOCK_KEY_INSTALL &&
                                    resolvedMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS -> {
                                    pendingConfirmation = PendingArmConfirmation.SingleInstall(
                                        resolvedDurationMs = resolvedMs,
                                        isAdbAlreadyArmed = systemPolicyStatus.isAdbLockArmed
                                    )
                                }

                                lockKey == CooldownManager.LOCK_KEY_DNS -> {
                                    val validation = BrowserDnsPolicyManager.validateDotHostname(dnsHostInput)
                                    if (!validation.isValid) {
                                        errorMessage = validation.errorMessage ?: "Invalid Private DNS hostname."
                                        return@LocksTab
                                    }
                                    if (resolvedMs >= CooldownManager.DNS_LOCK_CONFIRM_MIN_DURATION_MS) {
                                        pendingConfirmation = PendingArmConfirmation.SingleDns(
                                            resolvedDurationMs = resolvedMs,
                                            hostname = validation.normalizedHost
                                        )
                                    } else {
                                        executeSingleArm(lockKey, resolvedMs, validation.normalizedHost)
                                    }
                                }

                                else -> {
                                    executeSingleArm(lockKey, resolvedMs)
                                }
                            }
                        } else {
                            if (lockKey == CooldownManager.LOCK_KEY_LAUNCHER &&
                                systemPolicyStatus.isRecentsLockArmed
                            ) {
                                errorMessage = "Unlock Block Recent Apps first before releasing the default launcher."
                                return@LocksTab
                            }
                            jobHolder.refreshJob?.cancel()
                            jobHolder.policyRequestId++
                            busyLockKeys = busyLockKeys + lockKey
                            scope.launch {
                                try {
                                    val (interlockBlocked, snapshot) = withContext(Dispatchers.IO) {
                                        val liveStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                        val blockedByRecents = lockKey == CooldownManager.LOCK_KEY_LAUNCHER &&
                                            liveStatus.isRecentsLockArmed
                                        if (!blockedByRecents) {
                                            val liveActive = SystemPolicyManager.getActiveLockKeys(
                                                status = liveStatus,
                                                bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext),
                                                hideBootShieldExitButton = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                                            )
                                            if (liveActive.contains(lockKey)) {
                                                CooldownManager.startSnapshottedUnlockCooldown(
                                                    context = appContext,
                                                    lockKey = lockKey,
                                                    fallbackDurationMs = CooldownManager.getPreferredDurationMs(appContext, lockKey),
                                                    minDurationMs = CooldownManager.minimumDurationForLockKey(lockKey)
                                                )
                                            } else {
                                                CooldownManager.cancelCooldown(appContext, lockKey)
                                                CooldownManager.clearArmedDuration(appContext, lockKey)
                                            }
                                        }
                                        blockedByRecents to loadFullLockSnapshotOnIo(appContext)
                                    }
                                    applyLockSnapshot(snapshot)
                                    if (interlockBlocked) {
                                        errorMessage = "Unlock Block Recent Apps first before releasing the default launcher."
                                    }
                                } finally {
                                    busyLockKeys = busyLockKeys - lockKey
                                }
                            }
                        }
                    },
                    onCancelCooldown = { lockKey ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return@LocksTab
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + lockKey
                        scope.launch {
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    // Cancel pending unlock only; NEVER clear armed duration snapshot on cancel
                                    CooldownManager.cancelCooldown(appContext, lockKey)
                                    loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                            } finally {
                                busyLockKeys = busyLockKeys - lockKey
                            }
                        }
                    },
                    onConfirmCooldownUnlock = { lockKey ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return@LocksTab
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + lockKey
                        scope.launch {
                            try {
                                val (unlocked, errMsg, snapshot) = withContext(Dispatchers.IO) {
                                    val (ok, err) = unlockLockKeyOnIo(appContext, lockKey)
                                    val snap = loadFullLockSnapshotOnIo(appContext)
                                    Triple(ok, err, snap)
                                }
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                applyLockSnapshot(snapshot)
                                if (unlocked &&
                                    (lockKey == CooldownManager.LOCK_KEY_BROWSER ||
                                        lockKey == CooldownManager.LOCK_KEY_RECENTS) &&
                                    busyPackages.isEmpty()
                                ) {
                                    triggerAppsRefresh(showSystemApps)
                                }
                                if (!unlocked && errMsg != null) {
                                    errorMessage = errMsg
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - lockKey
                            }
                        }
                    },
                    onUpdateChromePolicyConfig = { nextConfig ->
                        val policyKey = CooldownManager.LOCK_KEY_CHROME_POLICY
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(policyKey)) {
                            return@LocksTab
                        }
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + policyKey
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val outcome = BrowserDnsPolicyManager.updateChromePolicyConfig(
                                        appContext,
                                        nextConfig
                                    )
                                    val snap = loadFullLockSnapshotOnIo(appContext)
                                    outcome to snap
                                }
                                applyLockSnapshot(snapshot)
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to update Chrome policy configuration."
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - policyKey
                            }
                        }
                    },
                    onDnsHostInputChange = { nextHost ->
                        if (!hasLoadedPolicyOnce || isBatchArming ||
                            busyLockKeys.contains(CooldownManager.LOCK_KEY_DNS) ||
                            systemPolicyStatus.isDnsLockArmed ||
                            pendingCooldowns.containsKey(CooldownManager.LOCK_KEY_DNS)
                        ) {
                            return@LocksTab
                        }
                        dnsHostEditedLocally = true
                        dnsHostInput = nextHost
                    },
                    onSelectDnsPresetHost = { presetHost ->
                        val dnsKey = CooldownManager.LOCK_KEY_DNS
                        if (!hasLoadedPolicyOnce || isBatchArming ||
                            busyLockKeys.contains(dnsKey) ||
                            systemPolicyStatus.isDnsLockArmed ||
                            pendingCooldowns.containsKey(dnsKey)
                        ) {
                            return@LocksTab
                        }
                        errorMessage = null
                        dnsHostEditedLocally = false
                        dnsHostInput = presetHost
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + dnsKey
                        scope.launch {
                            try {
                                val (validation, snapshot) = withContext(Dispatchers.IO) {
                                    val res = BrowserDnsPolicyManager.savePreferredDnsHost(appContext, presetHost)
                                    val snap = loadFullLockSnapshotOnIo(appContext)
                                    res to snap
                                }
                                applyLockSnapshot(snapshot)
                                if (!validation.isValid) {
                                    errorMessage = validation.errorMessage
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - dnsKey
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    pendingConfirmation?.let { confirmation ->
        val isDialogBusy = !hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()
        HighImpactLockConfirmDialog(
            confirmation = confirmation,
            isBusy = isDialogBusy,
            onDismiss = {
                if (!isDialogBusy) {
                    pendingConfirmation = null
                }
            },
            onConfirm = {
                if (isDialogBusy) return@HighImpactLockConfirmDialog
                pendingConfirmation = null
                when (confirmation) {
                    is PendingArmConfirmation.SingleAdb -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_ADB,
                            confirmation.resolvedDurationMs
                        )
                    }

                    is PendingArmConfirmation.SingleInstall -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_INSTALL,
                            confirmation.resolvedDurationMs
                        )
                    }

                    is PendingArmConfirmation.SingleDns -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_DNS,
                            confirmation.resolvedDurationMs,
                            confirmation.hostname
                        )
                    }

                    is PendingArmConfirmation.BatchHighImpact -> {
                        executeBatchArm(
                            confirmation.selectedLockKeys,
                            confirmation.batchDurationMs,
                            confirmation.dnsHostname
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun TabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF283044) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) TextPrimary else TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun WatchdogTab(
    isDeviceOwner: Boolean,
    hasSecureSettings: Boolean,
    hasNotifications: Boolean,
    isWatchdogRunning: Boolean,
    packageName: String,
    installedServices: List<InstalledAccessibilityItem>,
    guardedServices: Set<String>,
    onRequestNotifications: () -> Unit,
    onStartWatchdog: () -> Unit,
    onStopWatchdog: () -> Unit,
    onToggleService: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatusRow(label = "Device Owner", active = isDeviceOwner)
        StatusRow(label = "WRITE_SECURE_SETTINGS", active = hasSecureSettings)
        StatusRow(label = "Watchdog Service", active = isWatchdogRunning)

        if (!hasSecureSettings) {
            InfoBanner(
                title = "ADB Command Required",
                body = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS",
                accentColor = AccentAmber
            )
        }

        if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OutlinedButton(
                onClick = onRequestNotifications,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Grant Notification Permission")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartWatchdog,
                enabled = hasSecureSettings && !isWatchdogRunning && guardedServices.isNotEmpty(),
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text("Start Watchdog")
            }

            OutlinedButton(
                onClick = onStopWatchdog,
                enabled = isWatchdogRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text("Stop")
            }
        }

        Text(
            text = "GUARDED ACCESSIBILITY SERVICES (${guardedServices.size})",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = TextSecondary
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            items(
                items = installedServices,
                key = { it.componentString },
                contentType = { "accessibility_row" }
            ) { item ->
                val isChecked = guardedServices.contains(item.componentString)
                AccessibilityServiceRow(
                    item = item,
                    checked = isChecked,
                    onToggle = { onToggleService(item.componentString) }
                )
            }
        }
    }
}

@Composable
private fun AccessibilityServiceRow(
    item: InstalledAccessibilityItem,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() }
        )
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = item.label,
                color = TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.componentString,
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SuspendAppsTab(
    isDeviceOwner: Boolean,
    isInitialLoading: Boolean,
    isRefreshing: Boolean,
    showSystemApps: Boolean,
    searchQuery: String,
    showSuspendedOnly: Boolean,
    packageName: String,
    apps: List<InstalledAppItem>,
    hiddenPackages: Set<String>,
    busyPackages: Set<String>,
    isUnhidingAll: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onToggleShowSuspendedOnly: () -> Unit,
    onToggleShowSystem: () -> Unit,
    onToggleSuspend: (InstalledAppItem, Boolean) -> Unit,
    onToggleFreeze: (InstalledAppItem, Boolean) -> Unit,
    onUnhideAllFrozen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val suspendedCount by remember(apps) {
        derivedStateOf { apps.count { it.isSuspended } }
    }

    val filteredApps by remember(apps, searchQuery, showSuspendedOnly) {
        derivedStateOf {
            val q = searchQuery.trim().lowercase()
            apps.filter { app ->
                val matchesFilter = !showSuspendedOnly || app.isSuspended || app.isHidden
                val matchesQuery = q.isEmpty() ||
                    app.label.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q)
                matchesFilter && matchesQuery
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!isDeviceOwner) {
            InfoBanner(
                title = "Device Owner Required for App Suspension",
                body = "Read-only preview. When ready to switch from OwnDroid:\nadb shell dpm set-device-owner $packageName/.DeviceOwnerReceiver",
                accentColor = AccentAmber
            )
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text("Search apps or package name...", fontSize = 13.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterPill(
                label = if (showSystemApps) "SYSTEM APPS: ON" else "SYSTEM APPS: OFF",
                active = showSystemApps,
                enabled = busyPackages.isEmpty() && !isUnhidingAll,
                modifier = Modifier.weight(1f),
                onClick = onToggleShowSystem
            )
            FilterPill(
                label = if (showSuspendedOnly) "FILTER: SUSPENDED" else "FILTER: ALL",
                active = showSuspendedOnly,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onToggleShowSuspendedOnly
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SUSPENDED: $suspendedCount / ${apps.size}  |  Frozen apps: ${hiddenPackages.size}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (hiddenPackages.isNotEmpty()) AccentAmber else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (isRefreshing) {
                Text(
                    text = "REFRESHING...",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = AccentAmber,
                    maxLines = 1
                )
            }
        }

        if (hiddenPackages.isNotEmpty()) {
            Button(
                onClick = onUnhideAllFrozen,
                enabled = isDeviceOwner && !isUnhidingAll && busyPackages.isEmpty(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text(
                    if (isUnhidingAll) {
                        "Unhiding Frozen Apps..."
                    } else {
                        "Unhide All Frozen Apps (${hiddenPackages.size})"
                    }
                )
            }
        }

        if (isInitialLoading) {
            Text(
                text = if (showSystemApps) "Loading installed & system packages..." else "Loading installed apps...",
                color = TextMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(
                    items = filteredApps,
                    key = { it.packageName },
                    contentType = { "app_row" }
                ) { app ->
                    val isBusy = busyPackages.contains(app.packageName)
                    AppSuspendRow(
                        item = app,
                        showSystemBadge = showSystemApps && app.isSystemApp,
                        enabled = isDeviceOwner && !isBusy && !isUnhidingAll,
                        onToggle = { shouldSuspend -> onToggleSuspend(app, shouldSuspend) },
                        onToggleFreeze = { shouldHide -> onToggleFreeze(app, shouldHide) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Color(0xFF332615) else BgSurface)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = when {
                !enabled -> TextMuted
                active -> AccentAmber
                else -> TextSecondary
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AppSuspendRow(
    item: InstalledAppItem,
    showSystemBadge: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onToggleFreeze: (Boolean) -> Unit
) {
    val canTriggerFreeze = enabled && (item.isHidden || (!item.isProtectedFromFreeze && !item.isSystemApp))
    val freezeLabel = when {
        item.isHidden -> "Unfreeze"
        item.isProtectedFromFreeze -> "Protected"
        item.isSystemApp -> "System"
        else -> "Freeze"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (item.isHidden || item.isSuspended) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.label,
                    color = if (item.isHidden || item.isSuspended) AccentRed else TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.isHidden) {
                    Text(
                        text = "FROZEN",
                        color = AccentRed,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF3A1A20))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                if (showSystemBadge) {
                    Text(
                        text = "SYS",
                        color = AccentAmber,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF2B2418))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                if (item.isProtectedFromFreeze && !item.isHidden) {
                    Text(
                        text = "Protected",
                        color = TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(BgSurfaceAlt)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = item.packageName,
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        when {
                            item.isHidden -> Color(0xFF2E7D32)
                            canTriggerFreeze -> Color(0xFF283044)
                            else -> BgSurfaceAlt
                        }
                    )
                    .clickable(enabled = canTriggerFreeze) {
                        onToggleFreeze(!item.isHidden)
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = freezeLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = when {
                        item.isHidden && canTriggerFreeze -> TextPrimary
                        canTriggerFreeze -> AccentAmber
                        else -> TextMuted
                    },
                    maxLines = 1,
                    softWrap = false
                )
            }

            Switch(
                checked = item.isSuspended,
                onCheckedChange = onToggle,
                enabled = enabled
            )
        }
    }
}

@Composable
private fun LocksTab(
    isDeviceOwner: Boolean,
    isHydrating: Boolean,
    packageName: String,
    lockSpecs: List<LockFeatureSpec>,
    systemPolicyStatus: SystemPolicyStatus,
    bootShieldEnabled: Boolean,
    hideBootShieldExitButton: Boolean,
    preferredDurations: Map<String, Long>,
    armedDurations: Map<String, Long>,
    pendingCooldowns: Map<String, PendingCooldown>,
    cooldownRemainingByKey: Map<String, Long>,
    busyLockKeys: Set<String>,
    isBatchArming: Boolean,
    batchExpanded: Boolean,
    batchDurationMs: Long,
    batchSelectedKeys: Set<String>,
    dnsHostInput: String,
    showExitLockTaskButton: Boolean,
    isLockTaskActive: Boolean,
    isLockTaskStarting: Boolean,
    lockTaskRemainingSeconds: Int,
    lockTaskStatusMessage: String?,
    onStartLockTaskTest: () -> Unit,
    onExitLockTask: () -> Unit,
    onToggleBatchExpanded: () -> Unit,
    onSelectBatchDuration: (Long) -> Unit,
    onToggleBatchKey: (String) -> Unit,
    onSelectAllSafeBatch: () -> Unit,
    onClearBatchSelection: () -> Unit,
    onRequestBatchArm: () -> Unit,
    onSelectLockDuration: (String, Long) -> Unit,
    onToggleLock: (LockFeatureSpec, Boolean) -> Unit,
    onCancelCooldown: (String) -> Unit,
    onConfirmCooldownUnlock: (String) -> Unit,
    onUpdateChromePolicyConfig: (ChromePolicyConfig) -> Unit,
    onDnsHostInputChange: (String) -> Unit,
    onSelectDnsPresetHost: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val coreSpecs = remember(lockSpecs) {
        lockSpecs.filter { it.section == LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER }
    }
    val launcherNavSpecs = remember(lockSpecs) {
        lockSpecs.filter { it.section == LockSectionGroup.LAUNCHER_AND_NAVIGATION }
    }
    val browserDnsSpecs = remember(lockSpecs) {
        lockSpecs.filter { it.section == LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS }
    }
    val isAnyMutationBusy = isHydrating || isBatchArming || busyLockKeys.isNotEmpty()

    @Composable
    fun renderCard(spec: LockFeatureSpec) {
        val lockKey = spec.lockKey
        val isCardBusy = isHydrating || isBatchArming || busyLockKeys.contains(lockKey)
        val prefMs = preferredDurations[lockKey]
            ?: CooldownManager.defaultDurationForLockKey(lockKey)
        val extra: (@Composable () -> Unit)? = when (lockKey) {
            CooldownManager.LOCK_KEY_CHROME_POLICY -> {
                {
                    ChromePolicyConfigPanel(
                        config = systemPolicyStatus.browserDns.chromePolicyConfig,
                        isPolicyLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isBusy = isCardBusy,
                        onUpdateConfig = onUpdateChromePolicyConfig
                    )
                }
            }

            CooldownManager.LOCK_KEY_DNS -> {
                {
                    PrivateDnsConfigPanel(
                        dnsHostInput = dnsHostInput,
                        livePrivateDnsHost = systemPolicyStatus.browserDns.livePrivateDnsHost,
                        isDnsLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isBusy = isCardBusy,
                        onHostInputChange = onDnsHostInputChange,
                        onSelectPresetHost = onSelectDnsPresetHost
                    )
                }
            }

            else -> null
        }

        GuardedLockCard(
            spec = spec,
            preferredDurationMs = prefMs,
            armedDurationMs = armedDurations[lockKey],
            pendingCooldown = pendingCooldowns[lockKey],
            cooldownRemainingMs = cooldownRemainingByKey[lockKey] ?: 0L,
            isTimeTamperLockArmed = systemPolicyStatus.isTimeTamperLockArmed,
            isBusy = isCardBusy,
            onSelectDuration = { nextMs -> onSelectLockDuration(lockKey, nextMs) },
            onToggleLock = { shouldEnable -> onToggleLock(spec, shouldEnable) },
            onConfirmUnlock = { onConfirmCooldownUnlock(lockKey) },
            onCancelCooldown = { onCancelCooldown(lockKey) },
            extraContent = extra
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatusRow(label = "Device Owner", active = isDeviceOwner)

        if (!isDeviceOwner) {
            InfoBanner(
                title = "Device Owner Required for App Locks",
                body = "Switch Device Owner to FocusLock before enabling global restrictions:\nadb shell dpm set-device-owner $packageName/.DeviceOwnerReceiver",
                accentColor = AccentAmber
            )
        }

        BatchArmCard(
            specs = lockSpecs,
            armedDurations = armedDurations,
            preferredDurations = preferredDurations,
            expanded = batchExpanded,
            batchDurationMs = batchDurationMs,
            selectedLockKeys = batchSelectedKeys,
            isDeviceOwner = isDeviceOwner,
            isTimeTamperLockArmed = systemPolicyStatus.isTimeTamperLockArmed,
            isBusy = isAnyMutationBusy,
            onToggleExpanded = onToggleBatchExpanded,
            onSelectBatchDuration = onSelectBatchDuration,
            onToggleBatchKey = onToggleBatchKey,
            onSelectAllSafe = onSelectAllSafeBatch,
            onClearSelection = onClearBatchSelection,
            onArmSelected = onRequestBatchArm
        )

        PolicyStatusOverviewCard(
            policyStatus = systemPolicyStatus,
            bootShieldEnabled = bootShieldEnabled,
            hideBootShieldExitButton = hideBootShieldExitButton
        )

        LockSectionHeader("CORE SYSTEM & ANTI-TAMPER")

        for (spec in coreSpecs) {
            renderCard(spec)
            if (spec.lockKey == CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT) {
                LockTaskTestCard(
                    isLockTaskActive = isLockTaskActive,
                    isLockTaskStarting = isLockTaskStarting,
                    remainingSeconds = lockTaskRemainingSeconds,
                    statusMessage = lockTaskStatusMessage,
                    showExitButton = showExitLockTaskButton,
                    onStartTest = onStartLockTaskTest,
                    onExitLockTask = onExitLockTask
                )
            }
        }

        LockSectionHeader("LAUNCHER & NAVIGATION")

        for (spec in launcherNavSpecs) {
            renderCard(spec)
        }

        LockSectionHeader("BROWSER & NETWORK FORTRESS")

        for (spec in browserDnsSpecs) {
            renderCard(spec)
        }
    }
}

@Composable
private fun LockSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        color = TextSecondary,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun LockTaskTestCard(
    isLockTaskActive: Boolean,
    isLockTaskStarting: Boolean,
    remainingSeconds: Int,
    statusMessage: String?,
    showExitButton: Boolean,
    onStartTest: () -> Unit,
    onExitLockTask: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (isLockTaskActive) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Boot Shield — Lock Task Test",
            color = if (isLockTaskActive) AccentAmber else TextPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp
        )
        Text(
            text = "Manual-only Lock Task check with a hard 10s auto-exit failsafe.",
            color = TextSecondary,
            fontSize = 11.sp
        )

        if (isLockTaskActive) {
            Text(
                text = "LOCK TASK ACTIVE — AUTO-EXIT IN ${remainingSeconds}s",
                color = AccentAmber,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
            if (showExitButton) {
                Button(
                    onClick = onExitLockTask,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
                ) {
                    Text("Exit Lock Task Now")
                }
            } else {
                Text(
                    text = "Boot Shield exit hidden — 20s auto-exit failsafe active.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            OutlinedButton(
                onClick = onStartTest,
                enabled = !isLockTaskStarting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isLockTaskStarting) "Checking Lock Task..." else "Test Lock Task (10s)")
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Text(
                text = statusMessage,
                color = if (isLockTaskActive) AccentAmber else TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun LockTaskActiveBanner(
    remainingSeconds: Int,
    showExitButton: Boolean,
    onExitLockTask: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(Color(0xFF26171C))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "LOCK TASK ACTIVE — AUTO-EXIT IN ${remainingSeconds}s",
            color = AccentAmber,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        if (showExitButton) {
            Button(
                onClick = onExitLockTask,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
            ) {
                Text("Exit Lock Task Now")
            }
        } else {
            Text(
                text = "Boot Shield exit hidden — 20s auto-exit failsafe active.",
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun StatusRow(label: String, active: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = Color(0xFFCBD5E1), fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Text(
            text = if (active) "ACTIVE" else "INACTIVE",
            color = if (active) AccentGreen else AccentRed,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun InfoBanner(
    title: String,
    body: String,
    accentColor: Color,
    onClick: (() -> Unit)? = null
) {
    val baseModifier = Modifier
        .fillMaxWidth()
        .clip(RowShape)
        .background(BgSurfaceAlt)
    val finalModifier = if (onClick != null) {
        baseModifier.clickable(onClick = onClick)
    } else {
        baseModifier
    }

    Column(modifier = finalModifier.padding(12.dp)) {
        Text(text = title, color = accentColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = body, color = TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
