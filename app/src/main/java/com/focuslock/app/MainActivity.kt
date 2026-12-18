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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
}

private val BgCanvas = Color(0xFF0E0F14)
private val BgSurface = Color(0xFF171923)
private val BgSurfaceAlt = Color(0xFF1B1E2B)
private val AccentGreen = Color(0xFF66BB6A)
private val AccentRed = Color(0xFFEF5350)
private val AccentAmber = Color(0xFFFFB74D)
private val TextPrimary = Color(0xFFE6E8F0)
private val TextSecondary = Color(0xFF94A3B8)
private val TextMuted = Color(0xFF64748B)
private val RowShape = RoundedCornerShape(10.dp)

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

    var lockState by remember { mutableStateOf(DeviceLockState()) }
    var isLockBusy by remember { mutableStateOf(false) }
    var systemPolicyStatus by remember { mutableStateOf(SystemPolicyStatus()) }
    var pendingCooldowns by remember { mutableStateOf<Map<String, PendingCooldown>>(emptyMap()) }
    var cooldownRemainingByKey by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var armedDurations by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var isPolicyBusy by remember { mutableStateOf(false) }
    var showAdbLockConfirmDialog by remember { mutableStateOf(false) }
    var isUnhidingAll by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val isWatchdogRunning by AccessibilityWatchdogService.isRunning.collectAsState()
    val guardedServices by WatchdogPreferences.guardedServicesFlow(appContext)
        .collectAsState(initial = emptySet())
    val bootShieldEnabled by WatchdogPreferences.bootShieldEnabledFlow(appContext)
        .collectAsState(initial = false)
    val hiddenPackages by WatchdogPreferences.hiddenPackagesFlow(appContext)
        .collectAsState(initial = emptySet())
    val selectedCooldownMs by WatchdogPreferences.unlockCooldownMsFlow(appContext)
        .collectAsState(initial = CooldownManager.TEST_DURATION_MS)
    val initialHideBootShieldExit = remember(appContext) {
        WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
    }
    val hideBootShieldExitButton by WatchdogPreferences.hideBootShieldExitButtonFlow(appContext)
        .collectAsState(initial = initialHideBootShieldExit)

    val showExitLockTaskButton = !(hideBootShieldExitButton && isLockTaskBootShield)
    val isDurationSelectorLocked =
        systemPolicyStatus.dateTimeRestricted ||
            systemPolicyStatus.focusLockUserControlDisabled ||
            hideBootShieldExitButton ||
            systemPolicyStatus.adbOwnRestricted ||
            systemPolicyStatus.adbRestricted ||
            systemPolicyStatus.safeBootOwnRestricted ||
            systemPolicyStatus.safeBootRestricted ||
            pendingCooldowns.isNotEmpty()

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifications = granted
    }

    suspend fun refreshCooldownSnapshot() {
        val (allPending, remainingMap, armedMap) = withContext(Dispatchers.IO) {
            val pending = CooldownManager.getAllPendingCooldowns(appContext)
            val remaining = pending.keys.associateWith { key ->
                CooldownManager.getRemainingMs(appContext, key)
            }
            val armed = CooldownManager.getAllArmedDurations(appContext)
            Triple(pending, remaining, armed)
        }
        pendingCooldowns = allPending
        cooldownRemainingByKey = remainingMap
        armedDurations = armedMap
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

    fun triggerRefresh() {
        jobHolder.refreshJob?.cancel()
        jobHolder.refreshJob = scope.launch {
            val services = withContext(Dispatchers.IO) {
                loadInstalledAccessibilityServices(appContext)
            }
            installedServices = services

            lockState = withContext(Dispatchers.IO) {
                AppSuspensionManager.getLockState(appContext)
            }
            systemPolicyStatus = withContext(Dispatchers.IO) {
                SystemPolicyManager.getSystemPolicyStatus(appContext)
            }
            refreshCooldownSnapshot()
        }
        if (busyPackages.isEmpty()) {
            triggerAppsRefresh(showSystemApps)
        }
    }

    LaunchedEffect(pendingCooldowns.keys, selectedTab) {
        if (pendingCooldowns.isEmpty() || selectedTab != 2) return@LaunchedEffect
        while (isActive) {
            val keysSnapshot = pendingCooldowns.keys.toList()
            val remainingMap = withContext(Dispatchers.IO) {
                keysSnapshot.associateWith { key ->
                    CooldownManager.getRemainingMs(appContext, key)
                }
            }
            cooldownRemainingByKey = remainingMap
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
                                AppSuspensionManager.setPackageSuspended(
                                    appContext,
                                    appItem.packageName,
                                    shouldSuspend
                                )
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
                    isBusy = isLockBusy,
                    isPolicyBusy = isPolicyBusy,
                    packageName = appContext.packageName,
                    lockState = lockState,
                    systemPolicyStatus = systemPolicyStatus,
                    selectedCooldownMs = selectedCooldownMs,
                    isDurationSelectorLocked = isDurationSelectorLocked,
                    pendingCooldowns = pendingCooldowns,
                    cooldownRemainingByKey = cooldownRemainingByKey,
                    armedDurations = armedDurations,
                    hideBootShieldExitButton = hideBootShieldExitButton,
                    showExitLockTaskButton = showExitLockTaskButton,
                    onSelectCooldownDuration = { durationMs ->
                        if (isDurationSelectorLocked || isPolicyBusy) return@LocksTab
                        scope.launch {
                            WatchdogPreferences.setUnlockCooldownMs(appContext, durationMs)
                        }
                    },
                    onToggleTimeTamperLock = { shouldEnable ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            if (shouldEnable) {
                                val result = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_TIME_TAMPER)
                                    val enableResult = SystemPolicyManager.setTimeTamperLock(appContext, true)
                                    if (enableResult.status.dateTimeRestricted) {
                                        CooldownManager.recordArmedDuration(
                                            appContext,
                                            CooldownManager.LOCK_KEY_TIME_TAMPER,
                                            selectedCooldownMs
                                        )
                                    }
                                    enableResult
                                }
                                systemPolicyStatus = result.status
                                refreshCooldownSnapshot()
                                if (!result.success) {
                                    isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                    errorMessage = result.errorMessage ?: "Failed to enable Time Tamper Lock"
                                }
                            } else {
                                val statusNow = withContext(Dispatchers.IO) {
                                    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                    if (status.dateTimeRestricted) {
                                        CooldownManager.startSnapshottedUnlockCooldown(
                                            appContext,
                                            CooldownManager.LOCK_KEY_TIME_TAMPER,
                                            fallbackDurationMs = selectedCooldownMs
                                        )
                                    } else {
                                        CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_TIME_TAMPER)
                                        CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_TIME_TAMPER)
                                    }
                                    status
                                }
                                systemPolicyStatus = statusNow
                                refreshCooldownSnapshot()
                            }
                            isPolicyBusy = false
                        }
                    },
                    onToggleUserControlLock = { shouldEnable ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            if (shouldEnable) {
                                val result = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_USER_CONTROL)
                                    val enableResult = SystemPolicyManager.setUserControlLock(appContext, true)
                                    if (enableResult.status.focusLockUserControlDisabled) {
                                        CooldownManager.recordArmedDuration(
                                            appContext,
                                            CooldownManager.LOCK_KEY_USER_CONTROL,
                                            selectedCooldownMs
                                        )
                                    }
                                    enableResult
                                }
                                systemPolicyStatus = result.status
                                refreshCooldownSnapshot()
                                if (!result.success) {
                                    isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                    errorMessage = result.errorMessage ?: "Failed to enable Force-Stop Lock"
                                }
                            } else {
                                val statusNow = withContext(Dispatchers.IO) {
                                    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                    if (status.focusLockUserControlDisabled) {
                                        CooldownManager.startSnapshottedUnlockCooldown(
                                            appContext,
                                            CooldownManager.LOCK_KEY_USER_CONTROL,
                                            fallbackDurationMs = selectedCooldownMs
                                        )
                                    } else {
                                        CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_USER_CONTROL)
                                        CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_USER_CONTROL)
                                    }
                                    status
                                }
                                systemPolicyStatus = statusNow
                                refreshCooldownSnapshot()
                            }
                            isPolicyBusy = false
                        }
                    },
                    onToggleHideBootShieldExit = { shouldHide ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            if (shouldHide) {
                                val committed = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)
                                    val saved = WatchdogPreferences.setHideBootShieldExitButtonDirectBoot(appContext, true)
                                    if (saved) {
                                        CooldownManager.recordArmedDuration(
                                            appContext,
                                            CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT,
                                            selectedCooldownMs
                                        )
                                    }
                                    saved
                                }
                                refreshCooldownSnapshot()
                                if (!committed) {
                                    errorMessage = "Failed to save Boot Shield exit hide preference"
                                }
                            } else {
                                withContext(Dispatchers.IO) {
                                    if (WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)) {
                                        CooldownManager.startSnapshottedUnlockCooldown(
                                            appContext,
                                            CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT,
                                            fallbackDurationMs = selectedCooldownMs
                                        )
                                    } else {
                                        CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)
                                        CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)
                                    }
                                }
                                refreshCooldownSnapshot()
                            }
                            isPolicyBusy = false
                        }
                    },
                    onToggleSafeBootLock = { shouldEnable ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            if (shouldEnable) {
                                val resolvedDurationMs = CooldownManager.resolveLockDurationMs(
                                    CooldownManager.LOCK_KEY_SAFE_BOOT,
                                    selectedCooldownMs
                                )
                                val result = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_SAFE_BOOT)
                                    val enableResult = SystemPolicyManager.setSafeBootLock(appContext, true)
                                    if (enableResult.status.safeBootOwnRestricted || enableResult.status.safeBootRestricted) {
                                        CooldownManager.recordArmedDuration(
                                            appContext,
                                            CooldownManager.LOCK_KEY_SAFE_BOOT,
                                            resolvedDurationMs
                                        )
                                    }
                                    enableResult
                                }
                                systemPolicyStatus = result.status
                                refreshCooldownSnapshot()
                                if (!result.success) {
                                    isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                    errorMessage = result.errorMessage ?: "Failed to enable Safe Mode Lock"
                                }
                            } else {
                                val statusNow = withContext(Dispatchers.IO) {
                                    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                    if (status.safeBootOwnRestricted || status.safeBootRestricted) {
                                        CooldownManager.startSnapshottedUnlockCooldown(
                                            appContext,
                                            CooldownManager.LOCK_KEY_SAFE_BOOT,
                                            fallbackDurationMs = selectedCooldownMs,
                                            minDurationMs = CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                        )
                                    } else {
                                        CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_SAFE_BOOT)
                                        CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_SAFE_BOOT)
                                    }
                                    status
                                }
                                systemPolicyStatus = statusNow
                                refreshCooldownSnapshot()
                            }
                            isPolicyBusy = false
                        }
                    },
                    onToggleAdbLock = { shouldEnable ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        if (shouldEnable) {
                            showAdbLockConfirmDialog = true
                        } else {
                            isPolicyBusy = true
                            scope.launch {
                                val statusNow = withContext(Dispatchers.IO) {
                                    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
                                    if (status.adbOwnRestricted || status.adbRestricted) {
                                        CooldownManager.startSnapshottedUnlockCooldown(
                                            appContext,
                                            CooldownManager.LOCK_KEY_ADB,
                                            fallbackDurationMs = selectedCooldownMs,
                                            minDurationMs = CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                        )
                                    } else {
                                        CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_ADB)
                                        CooldownManager.clearArmedDuration(appContext, CooldownManager.LOCK_KEY_ADB)
                                    }
                                    status
                                }
                                systemPolicyStatus = statusNow
                                refreshCooldownSnapshot()
                                isPolicyBusy = false
                            }
                        }
                    },
                    onCancelCooldown = { lockKey ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                // Cancel pending unlock only; NEVER clear armed duration snapshot on cancel
                                CooldownManager.cancelCooldown(appContext, lockKey)
                            }
                            refreshCooldownSnapshot()
                            isPolicyBusy = false
                        }
                    },
                    onConfirmCooldownUnlock = { lockKey ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            val (ready, remainingNow) = withContext(Dispatchers.IO) {
                                val isReady = CooldownManager.isReadyToUnlock(appContext, lockKey)
                                val rem = CooldownManager.getRemainingMs(appContext, lockKey)
                                isReady to rem
                            }
                            if (!ready) {
                                refreshCooldownSnapshot()
                                errorMessage =
                                    "Cooldown still active (${CooldownManager.formatRemainingTime(remainingNow)} remaining)."
                                isPolicyBusy = false
                                return@launch
                            }

                            when (lockKey) {
                                CooldownManager.LOCK_KEY_TIME_TAMPER -> {
                                    val result = withContext(Dispatchers.IO) {
                                        val unlockResult = SystemPolicyManager.setTimeTamperLock(appContext, false)
                                        if (!unlockResult.status.dateTimeRestricted) {
                                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                            CooldownManager.clearArmedDuration(appContext, lockKey)
                                        }
                                        unlockResult
                                    }
                                    systemPolicyStatus = result.status
                                    refreshCooldownSnapshot()
                                    if (!result.success) {
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = result.errorMessage ?: "Failed to unlock Time Tamper Lock"
                                    }
                                }

                                CooldownManager.LOCK_KEY_USER_CONTROL -> {
                                    val result = withContext(Dispatchers.IO) {
                                        val unlockResult = SystemPolicyManager.setUserControlLock(appContext, false)
                                        if (!unlockResult.status.focusLockUserControlDisabled) {
                                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                            CooldownManager.clearArmedDuration(appContext, lockKey)
                                        }
                                        unlockResult
                                    }
                                    systemPolicyStatus = result.status
                                    refreshCooldownSnapshot()
                                    if (!result.success) {
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = result.errorMessage ?: "Failed to unlock Force-Stop Lock"
                                    }
                                }

                                CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> {
                                    val unlocked = withContext(Dispatchers.IO) {
                                        val saved = WatchdogPreferences.setHideBootShieldExitButtonDirectBoot(
                                            appContext,
                                            false
                                        )
                                        val verifiedOff = !WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                                        if (saved && verifiedOff) {
                                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                            CooldownManager.clearArmedDuration(appContext, lockKey)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    refreshCooldownSnapshot()
                                    if (!unlocked) {
                                        errorMessage = "Failed to restore Boot Shield exit button"
                                    }
                                }

                                CooldownManager.LOCK_KEY_SAFE_BOOT -> {
                                    val result = withContext(Dispatchers.IO) {
                                        val unlockResult = SystemPolicyManager.setSafeBootLock(appContext, false)
                                        if (!unlockResult.status.safeBootOwnRestricted) {
                                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                            CooldownManager.clearArmedDuration(appContext, lockKey)
                                        }
                                        unlockResult
                                    }
                                    systemPolicyStatus = result.status
                                    refreshCooldownSnapshot()
                                    if (!result.success) {
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = result.errorMessage ?: "Failed to unlock Safe Mode Lock"
                                    }
                                }

                                CooldownManager.LOCK_KEY_ADB -> {
                                    val result = withContext(Dispatchers.IO) {
                                        val unlockResult = SystemPolicyManager.setAdbLock(appContext, false)
                                        if (!unlockResult.status.adbOwnRestricted) {
                                            CooldownManager.consumeAndClearCooldown(appContext, lockKey)
                                            CooldownManager.clearArmedDuration(appContext, lockKey)
                                        }
                                        unlockResult
                                    }
                                    systemPolicyStatus = result.status
                                    refreshCooldownSnapshot()
                                    if (!result.success) {
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = result.errorMessage ?: "Failed to unlock ADB Debugging Lock"
                                    }
                                }
                            }
                            isPolicyBusy = false
                        }
                    },
                    onToggleProfileBlock = { shouldBlock ->
                        if (isPolicyBusy) return@LocksTab
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                SystemPolicyManager.setProfileCreationBlocked(appContext, shouldBlock)
                            }
                            systemPolicyStatus = result.status
                            if (!result.success) {
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = result.errorMessage ?: "Failed to update profile creation block"
                            }
                            isPolicyBusy = false
                        }
                    },
                    bootShieldEnabled = bootShieldEnabled,
                    onToggleBootShield = { enabled ->
                        scope.launch {
                            WatchdogPreferences.setBootShieldEnabled(appContext, enabled)
                            if (enabled) {
                                withContext(Dispatchers.IO) {
                                    val permitted = AppSuspensionManager.ensureLockTaskAllowlisted(appContext)
                                    Log.i(
                                        "FocusLock",
                                        "BootShield toggle ON: pre-allowlist complete (permitted=$permitted, elapsedMs=${SystemClock.elapsedRealtime()})"
                                    )
                                }
                            }
                        }
                    },
                    isLockTaskActive = isLockTaskActive,
                    isLockTaskStarting = isLockTaskStarting,
                    lockTaskRemainingSeconds = lockTaskRemainingSeconds,
                    lockTaskStatusMessage = lockTaskStatusMessage,
                    onStartLockTaskTest = onStartLockTaskTest,
                    onExitLockTask = onExitLockTask,
                    onToggleInstallLock = { shouldLock ->
                        if (isLockBusy) return@LocksTab
                        errorMessage = null
                        isLockBusy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                AppSuspensionManager.setInstallLocked(appContext, shouldLock)
                            }
                            result.onFailure { err ->
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = err.localizedMessage ?: "Install lock update failed"
                            }
                            lockState = withContext(Dispatchers.IO) {
                                AppSuspensionManager.getLockState(appContext)
                            }
                            isLockBusy = false
                        }
                    },
                    onToggleUninstallLock = { shouldLock ->
                        if (isLockBusy) return@LocksTab
                        errorMessage = null
                        isLockBusy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                AppSuspensionManager.setUninstallLocked(appContext, shouldLock)
                            }
                            result.onFailure { err ->
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = err.localizedMessage ?: "Uninstall lock update failed"
                            }
                            lockState = withContext(Dispatchers.IO) {
                                AppSuspensionManager.getLockState(appContext)
                            }
                            isLockBusy = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (showAdbLockConfirmDialog) {
        val resolvedAdbMs = CooldownManager.resolveLockDurationMs(
            CooldownManager.LOCK_KEY_ADB,
            selectedCooldownMs
        )
        val resolvedAdbLabel = CooldownManager.formatDurationShort(resolvedAdbMs)
        AlertDialog(
            onDismissRequest = {
                if (!isPolicyBusy) {
                    showAdbLockConfirmDialog = false
                }
            },
            containerColor = BgSurface,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = {
                Text(
                    text = "Lock ADB Debugging ($resolvedAdbLabel)?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = "USB and Wireless ADB will cut off immediately.\n\n" +
                        "Unlocking requires waiting out the full $resolvedAdbLabel cooldown (minimum 12h enforced). " +
                        "While locked, future APK updates require local on-device install or waiting out the cooldown.",
                    fontSize = 13.sp
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showAdbLockConfirmDialog = false },
                    enabled = !isPolicyBusy
                ) {
                    Text("Cancel", color = TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isPolicyBusy) return@Button
                        showAdbLockConfirmDialog = false
                        errorMessage = null
                        isPolicyBusy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                CooldownManager.cancelCooldown(appContext, CooldownManager.LOCK_KEY_ADB)
                                val enableResult = SystemPolicyManager.setAdbLock(appContext, true)
                                if (enableResult.status.adbOwnRestricted || enableResult.status.adbRestricted) {
                                    CooldownManager.recordArmedDuration(
                                        appContext,
                                        CooldownManager.LOCK_KEY_ADB,
                                        resolvedAdbMs
                                    )
                                }
                                enableResult
                            }
                            systemPolicyStatus = result.status
                            refreshCooldownSnapshot()
                            if (!result.success) {
                                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                errorMessage = result.errorMessage ?: "Failed to enable ADB Debugging Lock"
                            }
                            isPolicyBusy = false
                        }
                    },
                    enabled = !isPolicyBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
                ) {
                    Text("Lock ADB ($resolvedAdbLabel)")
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
    isBusy: Boolean,
    isPolicyBusy: Boolean,
    packageName: String,
    lockState: DeviceLockState,
    systemPolicyStatus: SystemPolicyStatus,
    selectedCooldownMs: Long,
    isDurationSelectorLocked: Boolean,
    pendingCooldowns: Map<String, PendingCooldown>,
    cooldownRemainingByKey: Map<String, Long>,
    armedDurations: Map<String, Long>,
    hideBootShieldExitButton: Boolean,
    showExitLockTaskButton: Boolean,
    onSelectCooldownDuration: (Long) -> Unit,
    onToggleTimeTamperLock: (Boolean) -> Unit,
    onToggleUserControlLock: (Boolean) -> Unit,
    onToggleHideBootShieldExit: (Boolean) -> Unit,
    onToggleSafeBootLock: (Boolean) -> Unit,
    onToggleAdbLock: (Boolean) -> Unit,
    onCancelCooldown: (String) -> Unit,
    onConfirmCooldownUnlock: (String) -> Unit,
    onToggleProfileBlock: (Boolean) -> Unit,
    bootShieldEnabled: Boolean,
    onToggleBootShield: (Boolean) -> Unit,
    isLockTaskActive: Boolean,
    isLockTaskStarting: Boolean,
    lockTaskRemainingSeconds: Int,
    lockTaskStatusMessage: String?,
    onStartLockTaskTest: () -> Unit,
    onExitLockTask: () -> Unit,
    onToggleInstallLock: (Boolean) -> Unit,
    onToggleUninstallLock: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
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

        LockControlRow(
            title = "Global Install Lock",
            subtitle = "Blocks Play Store downloads and sideloaded APK installs (DISALLOW_INSTALL_APPS).",
            checked = lockState.installLocked,
            enabled = isDeviceOwner && !isBusy,
            onToggle = onToggleInstallLock
        )

        if (lockState.installLocked) {
            InfoBanner(
                title = "ADB Update Reminder",
                body = "Install Lock also blocks adb install updates for FocusLock itself. Switch Global Install Lock OFF before pushing your next Milestone APK.",
                accentColor = AccentAmber
            )
        }

        LockControlRow(
            title = "Global Uninstall Lock",
            subtitle = "Blocks uninstalling FocusLock and all other apps from Settings or the launcher (DISALLOW_UNINSTALL_APPS + self-lock).",
            checked = lockState.uninstallLocked,
            enabled = isDeviceOwner && !isBusy,
            onToggle = onToggleUninstallLock
        )

        LockControlRow(
            title = "Boot Shield (20s on Boot)",
            subtitle = "Runs the 20s Lock Task shield once after device unlock on boot (opt-in, Device Owner only).",
            checked = bootShieldEnabled,
            enabled = isDeviceOwner || bootShieldEnabled,
            onToggle = onToggleBootShield
        )

        LockTaskTestCard(
            isLockTaskActive = isLockTaskActive,
            isLockTaskStarting = isLockTaskStarting,
            remainingSeconds = lockTaskRemainingSeconds,
            statusMessage = lockTaskStatusMessage,
            showExitButton = showExitLockTaskButton,
            onStartTest = onStartLockTaskTest,
            onExitLockTask = onExitLockTask
        )

        SystemHardeningSection(
            isDeviceOwner = isDeviceOwner,
            isPolicyBusy = isPolicyBusy,
            policyStatus = systemPolicyStatus,
            selectedCooldownMs = selectedCooldownMs,
            isDurationSelectorLocked = isDurationSelectorLocked,
            pendingCooldowns = pendingCooldowns,
            cooldownRemainingByKey = cooldownRemainingByKey,
            armedDurations = armedDurations,
            hideBootShieldExitButton = hideBootShieldExitButton,
            onSelectCooldownDuration = onSelectCooldownDuration,
            onToggleTimeTamperLock = onToggleTimeTamperLock,
            onToggleUserControlLock = onToggleUserControlLock,
            onToggleHideBootShieldExit = onToggleHideBootShieldExit,
            onToggleSafeBootLock = onToggleSafeBootLock,
            onToggleAdbLock = onToggleAdbLock,
            onCancelCooldown = onCancelCooldown,
            onConfirmCooldownUnlock = onConfirmCooldownUnlock,
            onToggleProfileBlock = onToggleProfileBlock
        )
    }
}

@Composable
private fun SystemHardeningSection(
    isDeviceOwner: Boolean,
    isPolicyBusy: Boolean,
    policyStatus: SystemPolicyStatus,
    selectedCooldownMs: Long,
    isDurationSelectorLocked: Boolean,
    pendingCooldowns: Map<String, PendingCooldown>,
    cooldownRemainingByKey: Map<String, Long>,
    armedDurations: Map<String, Long>,
    hideBootShieldExitButton: Boolean,
    onSelectCooldownDuration: (Long) -> Unit,
    onToggleTimeTamperLock: (Boolean) -> Unit,
    onToggleUserControlLock: (Boolean) -> Unit,
    onToggleHideBootShieldExit: (Boolean) -> Unit,
    onToggleSafeBootLock: (Boolean) -> Unit,
    onToggleAdbLock: (Boolean) -> Unit,
    onCancelCooldown: (String) -> Unit,
    onConfirmCooldownUnlock: (String) -> Unit,
    onToggleProfileBlock: (Boolean) -> Unit
) {
    val profileBlockActive = policyStatus.addUserRestricted &&
        (!policyStatus.isApi35OrHigher || policyStatus.privateProfileOwnRestricted)
    val privateSpaceLabel = when {
        !policyStatus.isApi35OrHigher -> "N/A (< API 35)"
        policyStatus.privateProfileOwnRestricted -> "BLOCKED (API 35)"
        policyStatus.addPrivateProfileRestricted -> "OS-blocked (FocusLock: OPEN)"
        else -> "OPEN (API 35)"
    }
    val userControlLabel = when {
        !policyStatus.userControlSupported -> "N/A (< API 30)"
        policyStatus.focusLockUserControlDisabled -> "LOCKED"
        else -> "OPEN"
    }
    val safeBootLocked = policyStatus.safeBootOwnRestricted || policyStatus.safeBootRestricted
    val adbLocked = policyStatus.adbOwnRestricted || policyStatus.adbRestricted

    val timeLockCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_TIME_TAMPER]
    val userControlCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_USER_CONTROL]
    val bootShieldExitCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT]
    val safeBootCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_SAFE_BOOT]
    val adbCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_ADB]

    fun armedBadgeText(lockKey: String): String {
        val ms = CooldownManager.resolveLockDurationMs(
            lockKey = lockKey,
            selectedDurationMs = armedDurations[lockKey] ?: selectedCooldownMs
        )
        return "Locked with ${CooldownManager.formatDurationShort(ms)}"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "SYSTEM HARDENING & COOLDOWNS",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = TextSecondary,
            modifier = Modifier.padding(top = 4.dp)
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(BgSurface)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PolicyStatusLine(
                label = "Auto Time",
                value = if (policyStatus.autoTimeEnabled) "ON" else "OFF",
                valueColor = if (policyStatus.autoTimeEnabled) AccentGreen else TextMuted
            )
            PolicyStatusLine(
                label = "Auto Time Zone",
                value = if (policyStatus.autoTimeZoneEnabled) "ON" else "OFF",
                valueColor = if (policyStatus.autoTimeZoneEnabled) AccentGreen else TextMuted
            )
            PolicyStatusLine(
                label = "Date/Time Lock",
                value = if (policyStatus.dateTimeRestricted) "LOCKED" else "OPEN",
                valueColor = if (policyStatus.dateTimeRestricted) AccentRed else TextMuted
            )
            PolicyStatusLine(
                label = "Force-Stop Lock",
                value = userControlLabel,
                valueColor = if (policyStatus.focusLockUserControlDisabled) AccentRed else TextMuted
            )
            PolicyStatusLine(
                label = "Boot Shield Exit Button",
                value = if (hideBootShieldExitButton) "HIDDEN" else "VISIBLE",
                valueColor = if (hideBootShieldExitButton) AccentAmber else TextMuted
            )
            PolicyStatusLine(
                label = "Safe Mode Lock",
                value = if (safeBootLocked) "LOCKED" else "OPEN",
                valueColor = if (safeBootLocked) AccentRed else TextMuted
            )
            PolicyStatusLine(
                label = "ADB Debugging Lock",
                value = if (adbLocked) "LOCKED" else "OPEN",
                valueColor = if (adbLocked) AccentRed else TextMuted
            )
            PolicyStatusLine(
                label = "Add User Block",
                value = if (policyStatus.addUserRestricted) "BLOCKED" else "OPEN",
                valueColor = if (policyStatus.addUserRestricted) AccentRed else TextMuted
            )
            PolicyStatusLine(
                label = "Private Space Block",
                value = privateSpaceLabel,
                valueColor = when {
                    !policyStatus.isApi35OrHigher -> TextMuted
                    policyStatus.privateProfileOwnRestricted -> AccentRed
                    policyStatus.addPrivateProfileRestricted -> AccentAmber
                    else -> TextMuted
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(BgSurface)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Cooldown Duration",
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterPill(
                    label = "30s Test",
                    active = selectedCooldownMs == CooldownManager.TEST_DURATION_MS,
                    enabled = !isDurationSelectorLocked && !isPolicyBusy,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectCooldownDuration(CooldownManager.TEST_DURATION_MS) }
                )
                FilterPill(
                    label = "12h",
                    active = selectedCooldownMs == CooldownManager.TWELVE_HOURS_MS,
                    enabled = !isDurationSelectorLocked && !isPolicyBusy,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectCooldownDuration(CooldownManager.TWELVE_HOURS_MS) }
                )
                FilterPill(
                    label = "24h",
                    active = selectedCooldownMs == CooldownManager.TWENTY_FOUR_HOURS_MS,
                    enabled = !isDurationSelectorLocked && !isPolicyBusy,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectCooldownDuration(CooldownManager.TWENTY_FOUR_HOURS_MS) }
                )
            }
            Text(
                text = if (isDurationSelectorLocked) {
                    "Duration locked while a protection is armed"
                } else {
                    "Delay snapshotted when arming a protection (use 30s Test before switching to 12h/24h)."
                },
                color = if (isDurationSelectorLocked) AccentAmber else TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = "ADB & Safe Mode always enforce min 12h",
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        LockControlRow(
            title = "Time Tamper Lock",
            subtitle = if (policyStatus.dateTimeRestricted) {
                "${armedBadgeText(CooldownManager.LOCK_KEY_TIME_TAMPER)} · Blocks Date & Time edits (DISALLOW_CONFIG_DATE_TIME)."
            } else {
                "Forces automatic time/timezone and blocks Date & Time edits (DISALLOW_CONFIG_DATE_TIME). Disabling requires cooldown."
            },
            checked = policyStatus.dateTimeRestricted,
            enabled = isDeviceOwner && !isPolicyBusy && timeLockCooldown == null,
            onToggle = onToggleTimeTamperLock
        )

        if (timeLockCooldown != null) {
            CooldownActionCard(
                labelPrefix = "TIME LOCK",
                remainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_TIME_TAMPER] ?: 0L,
                canConfirm = isDeviceOwner && !isPolicyBusy,
                canCancel = !isPolicyBusy,
                onConfirm = { onConfirmCooldownUnlock(CooldownManager.LOCK_KEY_TIME_TAMPER) },
                onCancel = { onCancelCooldown(CooldownManager.LOCK_KEY_TIME_TAMPER) }
            )
        }

        LockControlRow(
            title = "Force-Stop & Clear-Data Lock (FocusLock)",
            subtitle = if (policyStatus.focusLockUserControlDisabled) {
                "${armedBadgeText(CooldownManager.LOCK_KEY_USER_CONTROL)} · Status: $userControlLabel · Blocks manual Force stop & Clear data for FocusLock."
            } else {
                "Status: $userControlLabel · Blocks manual Force stop & Clear data for FocusLock only (setUserControlDisabledPackages)."
            },
            checked = policyStatus.focusLockUserControlDisabled,
            enabled = isDeviceOwner && policyStatus.userControlSupported && !isPolicyBusy && userControlCooldown == null,
            onToggle = onToggleUserControlLock
        )

        if (userControlCooldown != null) {
            CooldownActionCard(
                labelPrefix = "FORCE-STOP LOCK",
                remainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_USER_CONTROL] ?: 0L,
                canConfirm = isDeviceOwner && !isPolicyBusy,
                canCancel = !isPolicyBusy,
                onConfirm = { onConfirmCooldownUnlock(CooldownManager.LOCK_KEY_USER_CONTROL) },
                onCancel = { onCancelCooldown(CooldownManager.LOCK_KEY_USER_CONTROL) }
            )
        }

        LockControlRow(
            title = "Hide Boot Shield Exit Button",
            subtitle = if (hideBootShieldExitButton) {
                "${armedBadgeText(CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT)} · Hides Exit button during Boot Shield only (20s failsafe always active)."
            } else {
                "Hides Exit Lock Task Now during Boot Shield only (20s failsafe always active; manual 10s test keeps Exit)."
            },
            checked = hideBootShieldExitButton,
            enabled = (isDeviceOwner || hideBootShieldExitButton) && !isPolicyBusy && bootShieldExitCooldown == null,
            onToggle = onToggleHideBootShieldExit
        )

        if (bootShieldExitCooldown != null) {
            CooldownActionCard(
                labelPrefix = "BOOT SHIELD EXIT HIDE",
                remainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT] ?: 0L,
                canConfirm = !isPolicyBusy,
                canCancel = !isPolicyBusy,
                onConfirm = { onConfirmCooldownUnlock(CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT) },
                onCancel = { onCancelCooldown(CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT) }
            )
        }

        LockControlRow(
            title = "Safe Mode Lock",
            subtitle = if (safeBootLocked) {
                "${armedBadgeText(CooldownManager.LOCK_KEY_SAFE_BOOT)} · Status: LOCKED · min 12h enforced · Blocks Safe Mode boot (DISALLOW_SAFE_BOOT)."
            } else {
                "Status: OPEN · min 12h enforced · Blocks booting into Safe Mode (DISALLOW_SAFE_BOOT)."
            },
            checked = safeBootLocked,
            enabled = isDeviceOwner && !isPolicyBusy && safeBootCooldown == null,
            onToggle = onToggleSafeBootLock
        )

        if (safeBootCooldown != null) {
            CooldownActionCard(
                labelPrefix = "SAFE MODE LOCK",
                remainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_SAFE_BOOT] ?: 0L,
                canConfirm = isDeviceOwner && !isPolicyBusy,
                canCancel = !isPolicyBusy,
                onConfirm = { onConfirmCooldownUnlock(CooldownManager.LOCK_KEY_SAFE_BOOT) },
                onCancel = { onCancelCooldown(CooldownManager.LOCK_KEY_SAFE_BOOT) }
            )
        }

        LockControlRow(
            title = "ADB Debugging Lock",
            subtitle = if (adbLocked) {
                "${armedBadgeText(CooldownManager.LOCK_KEY_ADB)} · Status: LOCKED · min 12h enforced · Blocks USB & Wireless ADB (DISALLOW_DEBUGGING_FEATURES)."
            } else {
                "Status: OPEN · min 12h enforced · Blocks USB & Wireless ADB (DISALLOW_DEBUGGING_FEATURES)."
            },
            checked = adbLocked,
            enabled = isDeviceOwner && !isPolicyBusy && adbCooldown == null,
            onToggle = onToggleAdbLock
        )

        if (adbCooldown != null) {
            CooldownActionCard(
                labelPrefix = "ADB DEBUGGING LOCK",
                remainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_ADB] ?: 0L,
                canConfirm = isDeviceOwner && !isPolicyBusy,
                canCancel = !isPolicyBusy,
                onConfirm = { onConfirmCooldownUnlock(CooldownManager.LOCK_KEY_ADB) },
                onCancel = { onCancelCooldown(CooldownManager.LOCK_KEY_ADB) }
            )
        }

        LockControlRow(
            title = "Block Private Space & New Users",
            subtitle = "Add User: ${if (policyStatus.addUserRestricted) "BLOCKED" else "OPEN"} | Private Space: $privateSpaceLabel",
            checked = profileBlockActive,
            enabled = isDeviceOwner && !isPolicyBusy,
            onToggle = onToggleProfileBlock
        )
    }
}

@Composable
private fun CooldownActionCard(
    labelPrefix: String,
    remainingMs: Long,
    canConfirm: Boolean,
    canCancel: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val isReady = remainingMs <= 0L
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(Color(0xFF26171C))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (isReady) {
                "$labelPrefix UNLOCK READY"
            } else {
                "$labelPrefix UNLOCK COOLDOWN: ${CooldownManager.formatRemainingTime(remainingMs)}"
            },
            color = if (isReady) AccentGreen else AccentAmber,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        Button(
            onClick = onConfirm,
            enabled = canConfirm && isReady,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
        ) {
            Text("Confirm Unlock Now")
        }
        OutlinedButton(
            onClick = onCancel,
            enabled = canCancel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Cancel Unlock (Keep Locked)")
        }
    }
}

@Composable
private fun PolicyStatusLine(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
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
private fun LockControlRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (checked) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                color = if (checked) AccentRed else TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = subtitle,
                color = TextSecondary,
                fontSize = 11.sp
            )
        }

        Switch(
            checked = checked,
            onCheckedChange = onToggle,
            enabled = enabled
        )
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
