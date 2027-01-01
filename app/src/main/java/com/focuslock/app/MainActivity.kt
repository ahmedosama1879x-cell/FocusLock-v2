package com.focuslock.app

import android.Manifest
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.focuslock.app.domain.PrivateDnsMode
import com.focuslock.app.ui.BehaviorGuardSection
import com.focuslock.app.ui.CockpitOverviewSection
import com.focuslock.app.ui.DigitalDetoxCard
import com.focuslock.app.ui.QuickBlockSection
import com.focuslock.app.ui.SelfUpdatePanel
import com.focuslock.app.ui.ShieldsControlSection
import com.focuslock.app.ui.components.PixelCrownSprite
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.ShieldIntegrityBar
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.components.clampShieldSegments
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalPalette
import com.focuslock.app.ui.theme.TacticalThemeId
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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

internal val BgCanvas = TacticalTokens.BgCanvas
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
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = TacticalTokens.BgCanvas,
                    surface = TacticalTokens.BgSurface
                )
            ) {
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
        runCatching { DarkRoomGuardManager.syncLifecycle(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { QuickBlockManager.reconcileActiveQuickBlocks(applicationContext) }
            runCatching { DigitalDetoxManager.reconcile(applicationContext) }
        }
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
    val recoveryStatus: RecoveryStatus,
    val defaultAppLockDurationMs: Long,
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

private data class SetupKeyModalState(
    val formattedKey: String,
    val isRotation: Boolean,
    val guardDurationMs: Long,
    val verifiedCurrentKeyInput: String? = null,
    val viaCooldown: Boolean = false
)

private enum class VerifyCurrentMode {
    DISABLE,
    ROTATE
}

private val HIGH_IMPACT_RATCHET_KEYS: Set<String> = setOf(
    CooldownManager.LOCK_KEY_ADB,
    CooldownManager.LOCK_KEY_INSTALL,
    CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
    CooldownManager.LOCK_KEY_DNS,
    CooldownManager.LOCK_KEY_APPS_CONTROL,
    CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD
)

private fun lockDisplayTitle(lockKey: String): String {
    return when (lockKey) {
        CooldownManager.LOCK_KEY_INSTALL -> "Global Install Lock"
        CooldownManager.LOCK_KEY_SELF_UPDATE -> "FocusLock Self-Update Lock"
        CooldownManager.LOCK_KEY_APP_STORES -> "Google Play & App Stores Lock"
        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES -> "Block APK Sideloading"
        CooldownManager.LOCK_KEY_SELF_UNINSTALL -> "FocusLock Uninstall Lock (Self-Protection)"
        CooldownManager.LOCK_KEY_UNINSTALL -> "Global Uninstall Lock"
        CooldownManager.LOCK_KEY_BOOT_SHIELD -> "Boot Shield (20s on Boot)"
        CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT -> "Hide Boot Shield Exit Button"
        CooldownManager.LOCK_KEY_TIME_TAMPER -> "Time Tamper Lock"
        CooldownManager.LOCK_KEY_USER_CONTROL -> "Force-Stop & Clear-Data Lock"
        CooldownManager.LOCK_KEY_COMPANION_SHIELD -> "Companion App Bundle Shield"
        CooldownManager.LOCK_KEY_WATCHDOG -> "Watchdog Protection Time Lock"
        CooldownManager.LOCK_KEY_OVERLAY_GUARD -> "Appear-on-Top Guard"
        CooldownManager.LOCK_KEY_ASSIST_KEYGUARD -> "Android 15 Assist, User-Switch & Shortcuts Shield"
        CooldownManager.LOCK_KEY_OEM_ESCAPE -> "One UI 7 Escape-Hatch Shield"
        CooldownManager.LOCK_KEY_APPS_CONTROL -> "Global App Control Lock"
        CooldownManager.LOCK_KEY_PROFILE -> "Block Private Space & New Users"
        CooldownManager.LOCK_KEY_SAFE_BOOT -> "Safe Mode Lock"
        CooldownManager.LOCK_KEY_ADB -> "ADB Debugging Lock"
        CooldownManager.LOCK_KEY_LAUNCHER -> "Lock Default Launcher"
        CooldownManager.LOCK_KEY_DEFAULT_APPS -> "Lock Default Apps Settings"
        CooldownManager.LOCK_KEY_RECENTS -> "Block Recent Apps"
        CooldownManager.LOCK_KEY_BROWSER -> "Chrome-Only Browser Lock"
        CooldownManager.LOCK_KEY_CHROME_POLICY -> "Managed Chrome Policy Lock v2"
        CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> "Chrome & Account Lock"
        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD -> "Per-App System WebView Shield"
        CooldownManager.LOCK_KEY_DNS -> "Custom Private DNS & VPN Lock"
        CooldownManager.LOCK_KEY_RECOVERY_KEY -> "Offline Emergency Recovery Key"
        else -> lockKey
    }
}

private fun batchExecutionOrder(lockKey: String): Int {
    return when (lockKey) {
        CooldownManager.LOCK_KEY_LAUNCHER -> 10
        CooldownManager.LOCK_KEY_BROWSER -> 20
        CooldownManager.LOCK_KEY_CHROME_POLICY -> 25
        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD -> 26
        CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> 27
        CooldownManager.LOCK_KEY_DNS -> 30
        CooldownManager.LOCK_KEY_DEFAULT_APPS -> 40
        CooldownManager.LOCK_KEY_RECENTS -> 50
        CooldownManager.LOCK_KEY_COMPANION_SHIELD -> 55
        CooldownManager.LOCK_KEY_WATCHDOG -> 56
        CooldownManager.LOCK_KEY_OVERLAY_GUARD -> 57
        CooldownManager.LOCK_KEY_ASSIST_KEYGUARD -> 58
        CooldownManager.LOCK_KEY_OEM_ESCAPE -> 59
        CooldownManager.LOCK_KEY_SELF_UNINSTALL -> 61
        CooldownManager.LOCK_KEY_APP_STORES -> 63
        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES -> 65
        CooldownManager.LOCK_KEY_SELF_UPDATE -> 67
        CooldownManager.LOCK_KEY_APPS_CONTROL -> 95
        CooldownManager.LOCK_KEY_ADB -> 100
        else -> 60
    }
}

private fun loadFullLockSnapshotOnIo(appContext: Context): LockPolicySnapshot {
    runCatching { SystemPolicyManager.reconcileInstallLockRestriction(appContext) }
    runCatching { AppStoreLockManager.restoreLegacyHeldPackagesIfAny(appContext) }
    runCatching { BrowserDnsPolicyManager.reconcileChromeDownloadRestrictionsIfActive(appContext) }
    val autoSuspendedBrowsers = BrowserDnsPolicyManager.sweepAndEnforceSecondaryBrowsersIfArmed(appContext)
    val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
    val status = SystemPolicyManager.getSystemPolicyStatus(appContext)
    val recoveryStatus = EmergencyRecoveryManager.getRecoveryStatus(appContext)
    val defaultAppDurationMs = WatchdogPreferences.getDefaultAppLockDurationMsDirectBoot(appContext)
    val bootShieldNow = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext)
    val hideExitNow = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
    val activeKeys = SystemPolicyManager.getActiveLockKeys(
        status = status,
        bootShieldEnabled = bootShieldNow,
        hideBootShieldExitButton = hideExitNow
    )

    val allSystemLockKeys = CooldownManager.ALL_LOCK_KEYS.toSet()
    val initialPending = CooldownManager.getAllPendingCooldowns(appContext)
    var prunedOrphan = false
    for (pendingKey in initialPending.keys) {
        if (CooldownManager.isAppLockKey(pendingKey) || CooldownManager.isShieldCardLockKey(pendingKey)) {
            // Never prune per-app SUSPEND or VAULT Shield card timers during LOCKS snapshot load
            continue
        }
        if (pendingKey == CooldownManager.LOCK_KEY_RECOVERY_KEY) {
            if (!recoveryStatus.isEnabled) {
                CooldownManager.cancelCooldown(appContext, pendingKey)
                CooldownManager.clearArmedDuration(appContext, pendingKey)
                prunedOrphan = true
            }
            continue
        }
        if (allSystemLockKeys.contains(pendingKey)) {
            val isPrefBackedKey = pendingKey == CooldownManager.LOCK_KEY_BOOT_SHIELD ||
                pendingKey == CooldownManager.LOCK_KEY_BOOT_SHIELD_EXIT ||
                pendingKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                pendingKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD ||
                pendingKey == CooldownManager.LOCK_KEY_SELF_UPDATE
            if (!activeKeys.contains(pendingKey) && (isOwner || isPrefBackedKey)) {
                CooldownManager.cancelCooldown(appContext, pendingKey)
                CooldownManager.clearArmedDuration(appContext, pendingKey)
                prunedOrphan = true
            }
        }
    }

    val keysToBackfill = if (recoveryStatus.isEnabled) {
        activeKeys + CooldownManager.LOCK_KEY_RECOVERY_KEY
    } else {
        activeKeys
    }
    val armed = CooldownManager.backfillMissingArmedDurations(appContext, keysToBackfill)
    val preferred = CooldownManager.getAllPreferredDurations(appContext)
    val pending = if (prunedOrphan) {
        CooldownManager.getAllPendingCooldowns(appContext)
    } else {
        initialPending
    }
    val remaining = CooldownManager.computeRemainingMap(appContext, pending)
    return LockPolicySnapshot(
        policyStatus = status,
        recoveryStatus = recoveryStatus,
        defaultAppLockDurationMs = defaultAppDurationMs,
        bootShieldEnabled = bootShieldNow,
        hideBootShieldExit = hideExitNow,
        pendingCooldowns = pending,
        remainingByKey = remaining,
        armedDurations = armed,
        preferredDurations = preferred,
        autoSuspendedBrowsers = autoSuspendedBrowsers
    )
}

private fun reconcileSuspendLocksOnIo(
    appContext: Context,
    loadedApps: List<InstalledAppItem>,
    browserStatus: BrowserDnsStatus
) {
    val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
    val isOwner = AppSuspensionManager.isDeviceOwner(appContext)
    val admin = if (isOwner) AppSuspensionManager.getAdminComponent(appContext) else null
    val browserManagedPkgs = if (browserStatus.isBrowserLockArmed) {
        browserStatus.discoveredSecondaryBrowsers.map { it.packageName }.toSet()
    } else {
        emptySet()
    }
    val browserOwnedSuspended = WatchdogPreferences.getBrowserLockSuspendedPackagesDirectBoot(appContext)
    val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
    val quickBlockOwned = QuickBlockManager.getActivePackages(appContext) +
        QuickBlockManager.getAppliedPackages(appContext)
    val detoxOwned = DigitalDetoxManager.getActiveOwnedPackages(appContext)
    val scheduleOwned = if (WatchdogPreferences.isScheduleAppliedActiveDirectBoot(appContext)) {
        WatchdogPreferences.getScheduleTargetPackagesDirectBoot(appContext)
    } else {
        emptySet()
    }
    val oemEscapeArmed = WatchdogPreferences.isOemEscapeLockEnabledDirectBoot(appContext)
    val oemEscapeOwnedHidden = WatchdogPreferences.getOemEscapeHiddenPackagesDirectBoot(appContext)
    val userHidden = WatchdogPreferences.getHiddenPackagesDirectBoot(appContext)

    // Upgrade backfill (zero lockout surprise): pre-Patch-2 suspended/hidden apps default to 30s.
    // Never backfill packages owned exclusively by Browser Lock, QuickBlock (incl. Dark-Room 15m),
    // Digital Detox, or Overnight Schedule into Shields manual userSuspendedPackages / CooldownManager keys.
    for (app in loadedApps) {
        if (app.isSuspended) {
            val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
            val hasManualRecord = userSuspended.contains(app.packageName) ||
                CooldownManager.hasRecordedArmedDuration(appContext, suspendKey)
            val exclusivelyBrowserOwned = browserStatus.isBrowserLockArmed &&
                (browserManagedPkgs.contains(app.packageName) || browserOwnedSuspended.contains(app.packageName)) &&
                !hasManualRecord
            val exclusivelyQuickBlockOwned = quickBlockOwned.contains(app.packageName) && !hasManualRecord
            val exclusivelyDetoxOwned = detoxOwned.contains(app.packageName) && !hasManualRecord
            val exclusivelyScheduleOwned = scheduleOwned.contains(app.packageName) && !hasManualRecord
            if (!exclusivelyBrowserOwned && !exclusivelyQuickBlockOwned && !exclusivelyDetoxOwned && !exclusivelyScheduleOwned) {
                if (!CooldownManager.hasRecordedArmedDuration(appContext, suspendKey)) {
                    CooldownManager.recordArmedDuration(
                        appContext,
                        suspendKey,
                        CooldownManager.DURATION_30S_MS
                    )
                }
                if (!userSuspended.contains(app.packageName)) {
                    WatchdogPreferences.addUserSuspendedPackageDirectBoot(appContext, app.packageName)
                }
            }
        }
        if (app.isHidden) {
            val freezeKey = CooldownManager.appFreezeLockKey(app.packageName)
            val exclusivelyOemEscapeOwned = oemEscapeArmed &&
                oemEscapeOwnedHidden.contains(app.packageName) &&
                !userHidden.contains(app.packageName) &&
                !CooldownManager.hasRecordedArmedDuration(appContext, freezeKey)
            if (!exclusivelyOemEscapeOwned && !CooldownManager.hasRecordedArmedDuration(appContext, freezeKey)) {
                CooldownManager.recordArmedDuration(
                    appContext,
                    freezeKey,
                    CooldownManager.DURATION_30S_MS
                )
            }
        }
    }

    // Prune orphaned app_suspend:* / app_freeze:* records if verified clear in DPM
    if (isOwner && dpm != null && admin != null) {
        val trackedKeys = (
            CooldownManager.getAllArmedDurations(appContext).keys +
                CooldownManager.getAllPendingCooldowns(appContext).keys
            ).filter { CooldownManager.isAppLockKey(it) }.toSet()

        for (key in trackedKeys) {
            if (key.startsWith(CooldownManager.APP_SUSPEND_KEY_PREFIX)) {
                val pkg = key.removePrefix(CooldownManager.APP_SUSPEND_KEY_PREFIX)
                val stillSuspended = runCatching { dpm.isPackageSuspended(admin, pkg) }.getOrDefault(false)
                if (!stillSuspended) {
                    CooldownManager.cancelCooldown(appContext, key)
                    CooldownManager.clearArmedDuration(appContext, key)
                    WatchdogPreferences.removeUserSuspendedPackageDirectBoot(appContext, pkg)
                }
            } else if (key.startsWith(CooldownManager.APP_FREEZE_KEY_PREFIX)) {
                val pkg = key.removePrefix(CooldownManager.APP_FREEZE_KEY_PREFIX)
                val stillHidden = runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)
                if (!stillHidden) {
                    CooldownManager.cancelCooldown(appContext, key)
                    CooldownManager.clearArmedDuration(appContext, key)
                }
            }
        }
    }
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

        CooldownManager.LOCK_KEY_SELF_UPDATE -> {
            val res = SystemPolicyManager.setSelfUpdateLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isSelfUpdateLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_APP_STORES -> {
            val res = SystemPolicyManager.setAppStoresLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isAppStoresLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES -> {
            val res = SystemPolicyManager.setUnknownSourcesLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isUnknownSourcesLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_SELF_UNINSTALL -> {
            val res = SystemPolicyManager.setSelfUninstallLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isSelfUninstallLockArmed,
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

        CooldownManager.LOCK_KEY_COMPANION_SHIELD -> {
            val res = SystemPolicyManager.setCompanionShieldLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isCompanionShieldLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_WATCHDOG -> {
            val res = SystemPolicyManager.setWatchdogLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isWatchdogLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_OVERLAY_GUARD -> {
            val res = SystemPolicyManager.setOverlayGuardLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isOverlayGuardLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_ASSIST_KEYGUARD -> {
            val res = SystemPolicyManager.setAssistKeyguardLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isAssistKeyguardLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_OEM_ESCAPE -> {
            val res = SystemPolicyManager.setOemEscapeLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isOemEscapeLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_APPS_CONTROL -> {
            val res = SystemPolicyManager.setAppsControlLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isAppsControlLockArmed,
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

        CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> {
            val res = SystemPolicyManager.setChromeAccountGuardLock(appContext, true)
            LockMutationOutcome(
                success = res.success,
                verifiedArmed = res.status.isChromeAccountGuardLockArmed,
                errorMessage = res.errorMessage
            )
        }

        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD -> {
            val res = WebViewPolicySyncManager.setWebViewShieldLock(appContext, true)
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

        CooldownManager.LOCK_KEY_SELF_UPDATE -> {
            val res = SystemPolicyManager.setSelfUpdateLock(appContext, false)
            (!res.status.isSelfUpdateLockArmed) to (res.errorMessage ?: "Failed to unlock FocusLock Self-Update Lock")
        }

        CooldownManager.LOCK_KEY_APP_STORES -> {
            val res = SystemPolicyManager.setAppStoresLock(appContext, false)
            (!res.status.isAppStoresLockArmed) to (res.errorMessage ?: "Failed to unlock Google Play & App Stores Lock")
        }

        CooldownManager.LOCK_KEY_UNKNOWN_SOURCES -> {
            val res = SystemPolicyManager.setUnknownSourcesLock(appContext, false)
            (!res.status.isUnknownSourcesLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock APK Sideloading Lock")
        }

        CooldownManager.LOCK_KEY_SELF_UNINSTALL -> {
            val res = SystemPolicyManager.setSelfUninstallLock(appContext, false)
            (!res.status.isSelfUninstallLockArmed) to (res.errorMessage ?: "Failed to unlock FocusLock Uninstall Lock")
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
            (!res.status.isUserControlLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Force-Stop Lock")
        }

        CooldownManager.LOCK_KEY_COMPANION_SHIELD -> {
            val res = SystemPolicyManager.setCompanionShieldLock(appContext, false)
            (!res.status.isCompanionShieldLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Companion Bundle Shield")
        }

        CooldownManager.LOCK_KEY_WATCHDOG -> {
            val res = SystemPolicyManager.setWatchdogLock(appContext, false)
            (!res.status.isWatchdogLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Watchdog Protection Time Lock")
        }

        CooldownManager.LOCK_KEY_OVERLAY_GUARD -> {
            val res = SystemPolicyManager.setOverlayGuardLock(appContext, false)
            (!res.status.isOverlayGuardLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Appear-on-Top Guard")
        }

        CooldownManager.LOCK_KEY_ASSIST_KEYGUARD -> {
            val res = SystemPolicyManager.setAssistKeyguardLock(appContext, false)
            (!res.status.isAssistKeyguardLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Assist, User-Switch & Shortcuts Shield")
        }

        CooldownManager.LOCK_KEY_OEM_ESCAPE -> {
            val res = SystemPolicyManager.setOemEscapeLock(appContext, false)
            (!res.status.isOemEscapeLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock One UI 7 Escape-Hatch Shield")
        }

        CooldownManager.LOCK_KEY_APPS_CONTROL -> {
            val res = SystemPolicyManager.setAppsControlLock(appContext, false)
            (!res.status.isAppsControlLockArmed && res.success) to (res.errorMessage ?: "Failed to unlock Global App Control Lock")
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

        CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> {
            val res = SystemPolicyManager.setChromeAccountGuardLock(appContext, false)
            (!res.status.isChromeAccountGuardLockArmed && res.success) to
                (res.errorMessage ?: "Failed to unlock Chrome & Account Lock")
        }

        CooldownManager.LOCK_KEY_WEBVIEW_SHIELD -> {
            val res = WebViewPolicySyncManager.setWebViewShieldLock(appContext, false)
            (!res.isArmed && res.success) to (res.errorMessage ?: "Failed to unlock Per-App System WebView Shield")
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
    var activeThemeId by remember { mutableStateOf(TacticalThemeId.loadDirectBoot(appContext)) }
    var expandOvernightRequestNonce by rememberSaveable { mutableIntStateOf(0) }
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
    var recoveryStatus by remember { mutableStateOf(RecoveryStatus()) }
    var defaultAppLockDurationMs by remember {
        mutableLongStateOf(WatchdogPreferences.DEFAULT_UNLOCK_COOLDOWN_MS)
    }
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
    var dnsCustomMode by rememberSaveable { mutableStateOf(false) }

    var isBatchAppMutating by remember { mutableStateOf(false) }
    var isRecoveryBusy by remember { mutableStateOf(false) }
    var setupKeyModalState by remember { mutableStateOf<SetupKeyModalState?>(null) }
    var showEmergencyUnlockDialog by remember { mutableStateOf(false) }
    var emergencyUnlockError by remember { mutableStateOf<String?>(null) }
    var verifyCurrentDialogMode by remember { mutableStateOf<VerifyCurrentMode?>(null) }
    var verifyCurrentError by remember { mutableStateOf<String?>(null) }
    var webViewSyncNotice by remember { mutableStateOf<String?>(null) }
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
    val initialWatchdogLockEnabled = remember(appContext) {
        WatchdogPreferences.isWatchdogLockEnabledDirectBoot(appContext)
    }
    val watchdogLockPrefEnabled by WatchdogPreferences.watchdogLockEnabledFlow(appContext)
        .collectAsState(initial = initialWatchdogLockEnabled)
    val guardComponentString = remember(appContext) {
        SettingsGuardAccessibilityService.componentName(appContext).flattenToString()
    }
    val openAccessibilitySettings: () -> Unit = {
        runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }.onFailure { err ->
            errorMessage = err.localizedMessage ?: "Failed to open Accessibility Settings."
        }
    }

    val showExitLockTaskButton = !(hideBootShieldExitButton && isLockTaskBootShield)

    val managedSecondaryBrowserPackages = remember(systemPolicyStatus.browserDns) {
        if (systemPolicyStatus.browserDns.isBrowserLockArmed) {
            systemPolicyStatus.browserDns.discoveredSecondaryBrowsers.map { it.packageName }.toSet()
        } else {
            emptySet()
        }
    }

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

    fun applyLockSnapshot(snapshot: LockPolicySnapshot) {
        systemPolicyStatus = snapshot.policyStatus
        recoveryStatus = snapshot.recoveryStatus
        defaultAppLockDurationMs = snapshot.defaultAppLockDurationMs
        pendingCooldowns = snapshot.pendingCooldowns
        cooldownRemainingByKey = snapshot.remainingByKey
        armedDurations = snapshot.armedDurations
        preferredDurations = snapshot.preferredDurations
        if (snapshot.policyStatus.isDnsLockArmed) {
            dnsHostInput = snapshot.policyStatus.browserDns.livePrivateDnsHost
                ?: snapshot.policyStatus.browserDns.configuredDnsHost
            dnsHostEditedLocally = false
            dnsCustomMode = false
        } else if (!dnsHostEditedLocally && !dnsCustomMode) {
            // Never overwrite preset/selected host with livePrivateDnsHost while unlocked
            dnsHostInput = snapshot.policyStatus.browserDns.configuredDnsHost
        }
        hasLoadedPolicyOnce = true
    }

    fun triggerAppsRefresh(includeSystem: Boolean) {
        jobHolder.appsRefreshJob?.cancel()
        val requestId = ++jobHolder.appsRequestId
        isRefreshingApps = true
        jobHolder.appsRefreshJob = scope.launch {
            val (apps, browserStatus, timerSnapshot) = withContext(Dispatchers.IO) {
                runCatching { QuickBlockManager.reconcileActiveQuickBlocks(appContext) }
                runCatching { DigitalDetoxManager.reconcile(appContext) }
                val loaded = AppSuspensionManager.loadApps(appContext, includeSystem = includeSystem)
                val browserDns = BrowserDnsPolicyManager.getBrowserDnsStatus(appContext)
                reconcileSuspendLocksOnIo(appContext, loaded, browserDns)
                val armedNow = CooldownManager.getAllArmedDurations(appContext)
                val prefNow = CooldownManager.getAllPreferredDurations(appContext)
                val pendingNow = CooldownManager.getAllPendingCooldowns(appContext)
                val remNow = CooldownManager.computeRemainingMap(appContext, pendingNow)
                val defaultAppMs = WatchdogPreferences.getDefaultAppLockDurationMsDirectBoot(appContext)
                Triple(
                    loaded,
                    browserDns,
                    Triple(Triple(armedNow, prefNow, pendingNow), remNow, defaultAppMs)
                )
            }
            if (requestId == jobHolder.appsRequestId) {
                installedApps = apps
                systemPolicyStatus = systemPolicyStatus.copy(browserDns = browserStatus)
                armedDurations = timerSnapshot.first.first
                preferredDurations = timerSnapshot.first.second
                pendingCooldowns = timerSnapshot.first.third
                cooldownRemainingByKey = timerSnapshot.second
                defaultAppLockDurationMs = timerSnapshot.third
                hasLoadedAppsOnce = true
                isRefreshingApps = false
            }
        }
    }

    fun triggerRefresh() {
        jobHolder.refreshJob?.cancel()
        val policyReqId = ++jobHolder.policyRequestId
        jobHolder.refreshJob = scope.launch {
            var shouldRefreshApps = false
            if (busyLockKeys.isEmpty() && !isBatchArming) {
                val snapshot = withContext(Dispatchers.IO) {
                    loadFullLockSnapshotOnIo(appContext)
                }
                if (policyReqId == jobHolder.policyRequestId &&
                    busyLockKeys.isEmpty() &&
                    !isBatchArming
                ) {
                    applyLockSnapshot(snapshot)
                    shouldRefreshApps = snapshot.autoSuspendedBrowsers
                }
            }

            val services = withContext(Dispatchers.IO) {
                loadInstalledAccessibilityServices(appContext)
            }
            installedServices = services
            if (shouldRefreshApps && busyPackages.isEmpty() && !isBatchAppMutating) {
                triggerAppsRefresh(showSystemApps)
            }
        }
        if (busyPackages.isEmpty() && !isBatchAppMutating) {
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
                    dnsCustomMode = false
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

    fun executeSingleRatchet(lockKey: String, nextDurationMs: Long) {
        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return
        errorMessage = null
        jobHolder.refreshJob?.cancel()
        jobHolder.policyRequestId++
        busyLockKeys = busyLockKeys + lockKey
        scope.launch {
            try {
                val (ratchetRes, snapshot) = withContext(Dispatchers.IO) {
                    val res = CooldownManager.ratchetArmedDurationUp(appContext, lockKey, nextDurationMs)
                    val snap = loadFullLockSnapshotOnIo(appContext)
                    res to snap
                }
                applyLockSnapshot(snapshot)
                if (!ratchetRes.success) {
                    errorMessage = ratchetRes.errorMessage ?: "Failed to extend ${lockDisplayTitle(lockKey)}"
                } else {
                    batchSelectedKeys = batchSelectedKeys - lockKey
                }
            } finally {
                busyLockKeys = busyLockKeys - lockKey
            }
        }
    }

    fun executeBatchArmAndRatchet(
        keysToProcess: List<String>,
        requestedBatchDurationMs: Long,
        dnsHostOverride: String? = null
    ) {
        if (!hasLoadedPolicyOnce || keysToProcess.isEmpty() || isBatchArming || busyLockKeys.isNotEmpty()) return
        errorMessage = null
        jobHolder.refreshJob?.cancel()
        jobHolder.policyRequestId++
        isBatchArming = true
        scope.launch {
            try {
                val (armedNowKeys, ratchetedKeys, failures, snapshot) = withContext(Dispatchers.IO) {
                    val armedList = ArrayList<String>()
                    val ratchetedList = ArrayList<String>()
                    val failedMessages = ArrayList<String>()
                    val orderedKeys = keysToProcess.sortedBy(::batchExecutionOrder)
                    var launcherFailedInBatch = false
                    for (lockKey in orderedKeys) {
                        val liveStatus = SystemPolicyManager.getSystemPolicyStatus(appContext)
                        val liveActive = SystemPolicyManager.getActiveLockKeys(
                            status = liveStatus,
                            bootShieldEnabled = WatchdogPreferences.isBootShieldEnabledDirectBoot(appContext),
                            hideBootShieldExitButton = WatchdogPreferences.isHideBootShieldExitButtonDirectBoot(appContext)
                        )
                        val resolvedMs = CooldownManager.resolveLockDurationMs(
                            lockKey,
                            requestedBatchDurationMs
                        )
                        if (liveActive.contains(lockKey)) {
                            val existingMs = maxOf(
                                CooldownManager.getArmedDurationMs(appContext, lockKey),
                                CooldownManager.getPendingCooldown(appContext, lockKey)?.durationMs ?: 0L
                            )
                            if (resolvedMs > existingMs) {
                                val rRes = CooldownManager.ratchetArmedDurationUp(
                                    appContext,
                                    lockKey,
                                    resolvedMs
                                )
                                if (rRes.success) {
                                    ratchetedList.add(lockKey)
                                } else {
                                    failedMessages.add(
                                        "${lockDisplayTitle(lockKey)}: ${rRes.errorMessage ?: "ratchet failed"}"
                                    )
                                }
                            }
                            continue
                        }
                        if (lockKey == CooldownManager.LOCK_KEY_RECENTS && launcherFailedInBatch) {
                            failedMessages.add(
                                "${lockDisplayTitle(lockKey)}: Skipped because Lock Default Launcher failed to arm"
                            )
                            continue
                        }
                        val res = armLockKeyOnIo(
                            appContext = appContext,
                            lockKey = lockKey,
                            requestedDurationMs = resolvedMs,
                            dnsHostOverride = if (lockKey == CooldownManager.LOCK_KEY_DNS) dnsHostOverride else null
                        )
                        if (res.verifiedArmed) {
                            armedList.add(lockKey)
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
                    data class BatchOut(
                        val armed: List<String>,
                        val ratcheted: List<String>,
                        val errors: List<String>,
                        val snapshot: LockPolicySnapshot
                    )
                    BatchOut(armedList, ratchetedList, failedMessages, snap)
                }
                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                if (armedNowKeys.contains(CooldownManager.LOCK_KEY_DNS)) {
                    dnsHostEditedLocally = false
                    dnsCustomMode = false
                }
                applyLockSnapshot(snapshot)
                val touchedKeys = (armedNowKeys + ratchetedKeys).toSet()
                if (touchedKeys.isNotEmpty()) {
                    batchSelectedKeys = batchSelectedKeys - touchedKeys
                    if ((armedNowKeys.contains(CooldownManager.LOCK_KEY_BROWSER) ||
                            armedNowKeys.contains(CooldownManager.LOCK_KEY_RECENTS)) &&
                        busyPackages.isEmpty()
                    ) {
                        triggerAppsRefresh(showSystemApps)
                    }
                }
                if (failures.isNotEmpty()) {
                    errorMessage =
                        "Armed ${armedNowKeys.size}, extended ${ratchetedKeys.size}; failed (${failures.size}): ${failures.joinToString(" | ")}"
                }
            } finally {
                isBatchArming = false
            }
        }
    }

    LaunchedEffect(pendingCooldowns, selectedTab, recoveryStatus.lockoutRemainingMs) {
        val hasSystemCooldowns = pendingCooldowns.keys.any { !CooldownManager.isAppLockKey(it) }
        val hasAppCooldowns = pendingCooldowns.keys.any { CooldownManager.isAppLockKey(it) }
        val hasWatchdogCooldown = pendingCooldowns.containsKey(CooldownManager.LOCK_KEY_WATCHDOG)
        val hasRecoveryLockout = recoveryStatus.lockoutRemainingMs > 0L
        val shouldTick = when (selectedTab) {
            0 -> hasWatchdogCooldown
            1 -> hasAppCooldowns
            2 -> hasSystemCooldowns || hasRecoveryLockout
            else -> false
        }
        if (!shouldTick) return@LaunchedEffect
        val recordsSnapshot = pendingCooldowns
        while (isActive) {
            val (remainingMap, updatedRecovery) = withContext(Dispatchers.IO) {
                val rem = CooldownManager.computeRemainingMap(appContext, recordsSnapshot)
                val rec = if (selectedTab == 2 && hasRecoveryLockout) {
                    EmergencyRecoveryManager.getRecoveryStatus(appContext)
                } else {
                    null
                }
                rem to rec
            }
            if (cooldownRemainingByKey != remainingMap) {
                cooldownRemainingByKey = remainingMap
            }
            if (updatedRecovery != null && updatedRecovery != recoveryStatus) {
                recoveryStatus = updatedRecovery
            }
            val cooldownsDone = when (selectedTab) {
                0 -> (remainingMap[CooldownManager.LOCK_KEY_WATCHDOG] ?: 0L) <= 0L
                1 -> remainingMap.filterKeys { CooldownManager.isAppLockKey(it) }.values.all { it <= 0L }
                2 -> remainingMap.filterKeys { !CooldownManager.isAppLockKey(it) }.values.all { it <= 0L }
                else -> true
            }
            val recoveryDone = (updatedRecovery?.lockoutRemainingMs ?: 0L) <= 0L
            if (cooldownsDone && recoveryDone) break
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

    val coreHealthyCount = listOf(
        isDeviceOwner,
        hasSecureSettings,
        isWatchdogRunning,
        systemPolicyStatus.settingsGuardAccessibilityEnabled
    ).count { it }
    val supportedLockCount = lockSpecs.count { it.isSupported }
    val armedLockCount = lockSpecs.count { it.isSupported && it.isArmed }
    val shieldHeaderMood = when {
        isLockTaskActive -> HudMood.LOCKED
        hasLoadedPolicyOnce && supportedLockCount > 0 && armedLockCount > 0 -> HudMood.FOCUS
        coreHealthyCount == 4 -> HudMood.READY
        else -> HudMood.RESET
    }
    val shieldHeaderSegments = if (hasLoadedPolicyOnce && supportedLockCount > 0 && armedLockCount > 0) {
        clampShieldSegments(
            ((armedLockCount * 10f) / supportedLockCount.toFloat()).roundToInt().coerceAtLeast(1),
            10
        )
    } else {
        clampShieldSegments((coreHealthyCount * 10) / 4, 10)
    }
    val shieldHeaderBadge = when {
        isLockTaskActive -> "LOCK TASK"
        hasLoadedPolicyOnce && supportedLockCount > 0 && armedLockCount > 0 -> "$armedLockCount/$supportedLockCount ARMED"
        coreHealthyCount == 4 -> "SHIELD READY"
        else -> "$coreHealthyCount/4 CORE"
    }
    val shieldHeaderMode = if (isDeviceOwner) {
        "DO ACTIVE · API ${Build.VERSION.SDK_INT}"
    } else {
        "STANDARD · API ${Build.VERSION.SDK_INT}"
    }

    CompositionLocalProvider(
        LocalTacticalPalette provides TacticalPalette(activeThemeId)
    ) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        containerColor = TacticalTokens.BgCanvas,
        bottomBar = {
            TacticalBottomNavBar(
                selectedTab = selectedTab,
                onSelectTab = { tabIndex ->
                    errorMessage = null
                    selectedTab = tabIndex
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TacticalShieldHeader(
                modeLabel = shieldHeaderMode,
                badgeText = shieldHeaderBadge,
                activeSegments = shieldHeaderSegments,
                mood = shieldHeaderMood
            )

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
                    activeThemeId = activeThemeId,
                    onSelectTheme = { nextTheme ->
                        activeThemeId = nextTheme
                        scope.launch(Dispatchers.IO) {
                            TacticalThemeId.saveDirectBoot(appContext, nextTheme)
                        }
                    },
                    isDeviceOwner = isDeviceOwner,
                    hasSecureSettings = hasSecureSettings,
                    hasNotifications = hasNotifications,
                    isWatchdogRunning = isWatchdogRunning,
                    isSettingsGuardEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled,
                    guardComponentString = guardComponentString,
                    isWatchdogLockArmed = watchdogLockPrefEnabled || systemPolicyStatus.isWatchdogLockArmed,
                    watchdogArmedDurationMs = pendingCooldowns[CooldownManager.LOCK_KEY_WATCHDOG]?.durationMs
                        ?: armedDurations[CooldownManager.LOCK_KEY_WATCHDOG]
                        ?: preferredDurations[CooldownManager.LOCK_KEY_WATCHDOG]
                        ?: CooldownManager.defaultDurationForLockKey(CooldownManager.LOCK_KEY_WATCHDOG),
                    watchdogPendingCooldown = pendingCooldowns[CooldownManager.LOCK_KEY_WATCHDOG],
                    watchdogCooldownRemainingMs = cooldownRemainingByKey[CooldownManager.LOCK_KEY_WATCHDOG] ?: 0L,
                    isOverlayGuardLockArmed = systemPolicyStatus.isOverlayGuardLockArmed ||
                        pendingCooldowns.containsKey(CooldownManager.LOCK_KEY_OVERLAY_GUARD),
                    isBrowserLockArmed = systemPolicyStatus.isBrowserLockArmed,
                    suspendedAppCount = installedApps.count { it.isSuspended },
                    privateDnsHost = systemPolicyStatus.browserDns.livePrivateDnsHost
                        ?: systemPolicyStatus.browserDns.configuredDnsHost,
                    isDnsLockArmed = systemPolicyStatus.isDnsLockArmed,
                    installedApps = installedApps,
                    onQuickBlockReconciled = { triggerAppsRefresh(showSystemApps) },
                    onNavigateToShields = { expandOvernight ->
                        errorMessage = null
                        if (expandOvernight) {
                            expandOvernightRequestNonce++
                        }
                        selectedTab = 1
                    },
                    onNavigateToVault = {
                        errorMessage = null
                        selectedTab = 2
                    },
                    packageName = appContext.packageName,
                    installedServices = installedServices,
                    guardedServices = guardedServices,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenAccessibilitySettings = openAccessibilitySettings,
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
                        scope.launch {
                            val blocked = withContext(Dispatchers.IO) {
                                WatchdogPreferences.isWatchdogLockLockedOrCoolingDownDirectBoot(appContext)
                            }
                            if (blocked) {
                                errorMessage = "Watchdog Time Lock is armed — unlock in LOCKS tab."
                            } else {
                                appContext.stopService(Intent(appContext, AccessibilityWatchdogService::class.java))
                            }
                        }
                    },
                    onToggleService = { componentString ->
                        errorMessage = null
                        scope.launch {
                            val ok = WatchdogPreferences.toggleService(appContext, componentString)
                            if (ok) {
                                withContext(Dispatchers.IO) {
                                    SystemPolicyManager.refreshPermittedAccessibilityServicesIfWatchdogArmed(appContext)
                                }
                            } else {
                                errorMessage = if (watchdogLockPrefEnabled || systemPolicyStatus.isWatchdogLockArmed) {
                                    "Watchdog Time Lock is armed — cannot remove guarded services until unlocked in LOCKS tab."
                                } else {
                                    "Appear-on-Top Guard is armed — cannot remove FocusLock Guard until unlocked in LOCKS tab."
                                }
                            }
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
                    isBatchAppMutating = isBatchAppMutating,
                    defaultAppLockDurationMs = defaultAppLockDurationMs,
                    preferredDurations = preferredDurations,
                    armedDurations = armedDurations,
                    pendingCooldowns = pendingCooldowns,
                    cooldownRemainingByKey = cooldownRemainingByKey,
                    isBrowserLockArmed = systemPolicyStatus.isBrowserLockArmed,
                    managedSecondaryBrowserPackages = managedSecondaryBrowserPackages,
                    onSearchQueryChange = { searchQuery = it },
                    onToggleShowSuspendedOnly = { showSuspendedOnly = !showSuspendedOnly },
                    onToggleShowSystem = {
                        if (busyPackages.isNotEmpty() || isBatchAppMutating) return@SuspendAppsTab
                        errorMessage = null
                        val nextShowSystem = !showSystemApps
                        showSystemApps = nextShowSystem
                        triggerAppsRefresh(nextShowSystem)
                    },
                    onApplyDefaultAppDuration = { nextMs ->
                        if (isBatchAppMutating) return@SuspendAppsTab
                        errorMessage = null
                        isBatchAppMutating = true
                        scope.launch {
                            try {
                                val (saved, prefMap, defaultMs) = withContext(Dispatchers.IO) {
                                    val ok = CooldownManager.applyDefaultAppLockDurationMs(appContext, nextMs)
                                    val prefs = CooldownManager.getAllPreferredDurations(appContext)
                                    val def = WatchdogPreferences.getDefaultAppLockDurationMsDirectBoot(appContext)
                                    Triple(ok, prefs, def)
                                }
                                preferredDurations = prefMap
                                defaultAppLockDurationMs = defaultMs
                                if (!saved) {
                                    errorMessage = "Failed to save default app lock timer."
                                }
                            } finally {
                                isBatchAppMutating = false
                            }
                        }
                    },
                    onBatchLockOrRatchetApps = { selectedPkgs, targetDurationMs, actionSuspend ->
                        if (isBatchAppMutating || busyPackages.isNotEmpty() || selectedPkgs.isEmpty()) {
                            return@SuspendAppsTab
                        }
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        isBatchAppMutating = true
                        scope.launch {
                            try {
                                val (lockedCount, ratchetedCount, failures) = withContext(Dispatchers.IO) {
                                    val browserStatus = BrowserDnsPolicyManager.getBrowserDnsStatus(appContext)
                                    val managedBrowsers = if (browserStatus.isBrowserLockArmed) {
                                        browserStatus.discoveredSecondaryBrowsers.map { it.packageName }.toSet()
                                    } else {
                                        emptySet()
                                    }
                                    val appMap = installedApps.associateBy { it.packageName }
                                    val newlySuspendedPkgs = ArrayList<String>()
                                    var locked = 0
                                    var ratcheted = 0
                                    val errs = ArrayList<String>()

                                    for (pkg in selectedPkgs) {
                                        val item = appMap[pkg] ?: continue
                                        val suspendKey = CooldownManager.appSuspendLockKey(pkg)
                                        val freezeKey = CooldownManager.appFreezeLockKey(pkg)
                                        val isChromeBlocked = browserStatus.isBrowserLockArmed &&
                                            pkg == BrowserDnsPolicyManager.CHROME_PACKAGE
                                        val isBrowserManaged = browserStatus.isBrowserLockArmed &&
                                            managedBrowsers.contains(pkg)

                                        if (item.isSuspended) {
                                            if (CooldownManager.hasRecordedArmedDuration(appContext, suspendKey)) {
                                                val currentMs = maxOf(
                                                    CooldownManager.getArmedDurationMs(appContext, suspendKey),
                                                    CooldownManager.getPendingCooldown(appContext, suspendKey)?.durationMs ?: 0L
                                                )
                                                if (targetDurationMs > currentMs) {
                                                    val r = CooldownManager.ratchetArmedDurationUp(
                                                        appContext,
                                                        suspendKey,
                                                        targetDurationMs
                                                    )
                                                    if (r.success) ratcheted++ else errs.add("${item.label}: ${r.errorMessage}")
                                                }
                                            } else if (isBrowserManaged) {
                                                CooldownManager.recordArmedDuration(appContext, suspendKey, targetDurationMs)
                                                CooldownManager.setPreferredDurationMs(appContext, suspendKey, targetDurationMs)
                                                newlySuspendedPkgs.add(pkg)
                                                locked++
                                            }
                                        }
                                        if (item.isHidden) {
                                            if (CooldownManager.hasRecordedArmedDuration(appContext, freezeKey)) {
                                                val currentMs = maxOf(
                                                    CooldownManager.getArmedDurationMs(appContext, freezeKey),
                                                    CooldownManager.getPendingCooldown(appContext, freezeKey)?.durationMs ?: 0L
                                                )
                                                if (targetDurationMs > currentMs) {
                                                    val r = CooldownManager.ratchetArmedDurationUp(
                                                        appContext,
                                                        freezeKey,
                                                        targetDurationMs
                                                    )
                                                    if (r.success) ratcheted++ else errs.add("${item.label} (freeze): ${r.errorMessage}")
                                                }
                                            }
                                        }
                                        if (!item.isSuspended && !item.isHidden) {
                                            if (isChromeBlocked) {
                                                errs.add("${item.label}: Blocked by Chrome-Only Browser Lock")
                                                continue
                                            }
                                            if (actionSuspend) {
                                                val res = AppSuspensionManager.setPackageSuspended(appContext, pkg, true)
                                                if (res.isSuccess) {
                                                    newlySuspendedPkgs.add(pkg)
                                                    CooldownManager.cancelCooldown(appContext, suspendKey)
                                                    CooldownManager.recordArmedDuration(appContext, suspendKey, targetDurationMs)
                                                    CooldownManager.setPreferredDurationMs(appContext, suspendKey, targetDurationMs)
                                                    locked++
                                                } else {
                                                    errs.add("${item.label}: ${res.exceptionOrNull()?.localizedMessage ?: "suspend failed"}")
                                                }
                                            } else if (!item.isProtectedFromFreeze && !item.isSystemApp) {
                                                val res = AppSuspensionManager.setPackageHiddenGuarded(
                                                    context = appContext,
                                                    packageName = pkg,
                                                    hidden = true,
                                                    allowSystemApp = false
                                                )
                                                if (res.isSuccess) {
                                                    CooldownManager.cancelCooldown(appContext, freezeKey)
                                                    CooldownManager.recordArmedDuration(appContext, freezeKey, targetDurationMs)
                                                    CooldownManager.setPreferredDurationMs(appContext, freezeKey, targetDurationMs)
                                                    locked++
                                                } else {
                                                    errs.add("${item.label}: ${res.exceptionOrNull()?.localizedMessage ?: "freeze failed"}")
                                                }
                                            }
                                        }
                                    }
                                    if (newlySuspendedPkgs.isNotEmpty()) {
                                        WatchdogPreferences.addUserSuspendedPackagesDirectBoot(
                                            appContext,
                                            newlySuspendedPkgs
                                        )
                                    }
                                    Triple(locked, ratcheted, errs)
                                }
                                if (failures.isNotEmpty()) {
                                    errorMessage = "Locked $lockedCount, extended $ratchetedCount; failed: ${failures.joinToString(" | ")}"
                                }
                                triggerAppsRefresh(showSystemApps)
                            } finally {
                                isBatchAppMutating = false
                            }
                        }
                    },
                    onStartCooldownForAllLocked = {
                        if (isBatchAppMutating || busyPackages.isNotEmpty()) return@SuspendAppsTab
                        errorMessage = null
                        isBatchAppMutating = true
                        scope.launch {
                            try {
                                val (pendingNow, remNow, armedNow) = withContext(Dispatchers.IO) {
                                    val browserStatus = BrowserDnsPolicyManager.getBrowserDnsStatus(appContext)
                                    val managedBrowsers = if (browserStatus.isBrowserLockArmed) {
                                        browserStatus.discoveredSecondaryBrowsers.map { it.packageName }.toSet()
                                    } else {
                                        emptySet()
                                    }
                                    val quickBlockActive = QuickBlockManager.getActivePackages(appContext)
                                    val userSuspended = WatchdogPreferences.getUserSuspendedPackagesDirectBoot(appContext)
                                    for (app in installedApps) {
                                        val suspendKey = CooldownManager.appSuspendLockKey(app.packageName)
                                        val freezeKey = CooldownManager.appFreezeLockKey(app.packageName)
                                        val isBrowserManaged = browserStatus.isBrowserLockArmed &&
                                            managedBrowsers.contains(app.packageName)
                                        val hasManualSuspend = userSuspended.contains(app.packageName) ||
                                            CooldownManager.hasRecordedArmedDuration(appContext, suspendKey)
                                        val isQuickBlockOnly = quickBlockActive.contains(app.packageName) && !hasManualSuspend
                                        val hasUserSuspend = app.isSuspended &&
                                            !isQuickBlockOnly &&
                                            (!isBrowserManaged || CooldownManager.hasRecordedArmedDuration(appContext, suspendKey))
                                        if (hasUserSuspend && CooldownManager.getPendingCooldown(appContext, suspendKey) == null) {
                                            CooldownManager.startSnapshottedUnlockCooldown(
                                                context = appContext,
                                                lockKey = suspendKey,
                                                fallbackDurationMs = CooldownManager.DURATION_30S_MS
                                            )
                                        }
                                        val isOemManaged = SystemPolicyManager.isManagedOemEscapePackageWhileArmed(
                                            appContext,
                                            app.packageName
                                        )
                                        val hasUserFreeze = app.isHidden &&
                                            (!isOemManaged || CooldownManager.hasRecordedArmedDuration(appContext, freezeKey))
                                        if (hasUserFreeze && CooldownManager.getPendingCooldown(appContext, freezeKey) == null) {
                                            CooldownManager.startSnapshottedUnlockCooldown(
                                                context = appContext,
                                                lockKey = freezeKey,
                                                fallbackDurationMs = CooldownManager.DURATION_30S_MS
                                            )
                                        }
                                    }
                                    val p = CooldownManager.getAllPendingCooldowns(appContext)
                                    val r = CooldownManager.computeRemainingMap(appContext, p)
                                    val a = CooldownManager.getAllArmedDurations(appContext)
                                    Triple(p, r, a)
                                }
                                pendingCooldowns = pendingNow
                                cooldownRemainingByKey = remNow
                                armedDurations = armedNow
                            } finally {
                                isBatchAppMutating = false
                            }
                        }
                    },
                    onSelectUnlockedAppDuration = { pkg, durationMs ->
                        if (isBatchAppMutating || busyPackages.contains(pkg)) return@SuspendAppsTab
                        errorMessage = null
                        busyPackages = busyPackages + pkg
                        scope.launch {
                            try {
                                val prefMap = withContext(Dispatchers.IO) {
                                    val sKey = CooldownManager.appSuspendLockKey(pkg)
                                    val fKey = CooldownManager.appFreezeLockKey(pkg)
                                    if (!CooldownManager.hasRecordedArmedDuration(appContext, sKey) &&
                                        CooldownManager.getPendingCooldown(appContext, sKey) == null
                                    ) {
                                        CooldownManager.setPreferredDurationMs(appContext, sKey, durationMs)
                                    }
                                    if (!CooldownManager.hasRecordedArmedDuration(appContext, fKey) &&
                                        CooldownManager.getPendingCooldown(appContext, fKey) == null
                                    ) {
                                        CooldownManager.setPreferredDurationMs(appContext, fKey, durationMs)
                                    }
                                    CooldownManager.getAllPreferredDurations(appContext)
                                }
                                preferredDurations = prefMap
                            } finally {
                                busyPackages = busyPackages - pkg
                            }
                        }
                    },
                    onRatchetAppDurationUp = { pkg, durationMs, isFreeze ->
                        if (isBatchAppMutating || busyPackages.contains(pkg)) return@SuspendAppsTab
                        errorMessage = null
                        busyPackages = busyPackages + pkg
                        scope.launch {
                            try {
                                val key = if (isFreeze) {
                                    CooldownManager.appFreezeLockKey(pkg)
                                } else {
                                    CooldownManager.appSuspendLockKey(pkg)
                                }
                                val (res, armedNow, prefNow, pendingNow, remNow) = withContext(Dispatchers.IO) {
                                    val r = CooldownManager.ratchetArmedDurationUp(appContext, key, durationMs)
                                    val a = CooldownManager.getAllArmedDurations(appContext)
                                    val pr = CooldownManager.getAllPreferredDurations(appContext)
                                    val p = CooldownManager.getAllPendingCooldowns(appContext)
                                    val rem = CooldownManager.computeRemainingMap(appContext, p)
                                    data class AppRatchetOut(
                                        val res: RatchetResult,
                                        val armed: Map<String, Long>,
                                        val pref: Map<String, Long>,
                                        val pending: Map<String, PendingCooldown>,
                                        val rem: Map<String, Long>
                                    )
                                    AppRatchetOut(r, a, pr, p, rem)
                                }
                                armedDurations = armedNow
                                preferredDurations = prefNow
                                pendingCooldowns = pendingNow
                                cooldownRemainingByKey = remNow
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to extend app timer."
                                }
                            } finally {
                                busyPackages = busyPackages - pkg
                            }
                        }
                    },
                    onLockAppWithBrowserTimer = { appItem, durationMs ->
                        if (isBatchAppMutating || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            try {
                                val (armedNow, prefNow) = withContext(Dispatchers.IO) {
                                    val key = CooldownManager.appSuspendLockKey(appItem.packageName)
                                    WatchdogPreferences.addUserSuspendedPackageDirectBoot(appContext, appItem.packageName)
                                    CooldownManager.recordArmedDuration(appContext, key, durationMs)
                                    CooldownManager.setPreferredDurationMs(appContext, key, durationMs)
                                    CooldownManager.getAllArmedDurations(appContext) to
                                        CooldownManager.getAllPreferredDurations(appContext)
                                }
                                armedDurations = armedNow
                                preferredDurations = prefNow
                            } finally {
                                busyPackages = busyPackages - appItem.packageName
                            }
                        }
                    },
                    onToggleSuspend = { appItem, shouldSuspend ->
                        if (isBatchAppMutating || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            try {
                                val suspendKey = CooldownManager.appSuspendLockKey(appItem.packageName)
                                if (shouldSuspend) {
                                    val result = withContext(Dispatchers.IO) {
                                        if (appItem.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE &&
                                            BrowserDnsPolicyManager.getBrowserDnsStatus(appContext).isBrowserLockArmed
                                        ) {
                                            Result.failure<Long>(
                                                IllegalStateException(
                                                    "Cannot suspend Google Chrome while Chrome-Only Browser Lock is armed."
                                                )
                                            )
                                        } else {
                                            val chosenMs = CooldownManager.getPreferredDurationMs(appContext, suspendKey)
                                            val suspendRes = AppSuspensionManager.setPackageSuspended(
                                                appContext,
                                                appItem.packageName,
                                                true
                                            )
                                            if (suspendRes.isSuccess) {
                                                val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
                                                val admin = AppSuspensionManager.getAdminComponent(appContext)
                                                val verified = runCatching {
                                                    dpm?.isPackageSuspended(admin, appItem.packageName) == true
                                                }.getOrDefault(false)
                                                if (verified) {
                                                    WatchdogPreferences.addUserSuspendedPackageDirectBoot(
                                                        appContext,
                                                        appItem.packageName
                                                    )
                                                    CooldownManager.cancelCooldown(appContext, suspendKey)
                                                    CooldownManager.recordArmedDuration(appContext, suspendKey, chosenMs)
                                                    Result.success(chosenMs)
                                                } else {
                                                    Result.failure(
                                                        IllegalStateException("Android did not confirm suspension for ${appItem.label}.")
                                                    )
                                                }
                                            } else {
                                                Result.failure(
                                                    suspendRes.exceptionOrNull()
                                                        ?: IllegalStateException("Suspension failed for ${appItem.label}.")
                                                )
                                            }
                                        }
                                    }
                                    result.onSuccess { chosenMs ->
                                        installedApps = installedApps.map { existing ->
                                            if (existing.packageName == appItem.packageName) {
                                                existing.copy(isSuspended = true)
                                            } else {
                                                existing
                                            }
                                        }
                                        armedDurations = armedDurations + (suspendKey to chosenMs)
                                        pendingCooldowns = pendingCooldowns - suspendKey
                                    }.onFailure { err ->
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = err.localizedMessage ?: "Suspension update failed"
                                    }
                                } else {
                                    // Unsuspending ALWAYS goes through per-app cooldown & browser_lock guard
                                    val (errMsg, pendingNow, remNow, armedNow) = withContext(Dispatchers.IO) {
                                        data class CooldownStartOut(
                                            val err: String?,
                                            val pending: Map<String, PendingCooldown>,
                                            val rem: Map<String, Long>,
                                            val armed: Map<String, Long>
                                        )
                                        if (BrowserDnsPolicyManager.isManagedSecondaryBrowserWhileArmed(
                                                appContext,
                                                appItem.packageName
                                            )
                                        ) {
                                            val p = CooldownManager.getAllPendingCooldowns(appContext)
                                            CooldownStartOut(
                                                "Cannot unsuspend ${appItem.label} while Chrome-Only Browser Lock is armed.",
                                                p,
                                                CooldownManager.computeRemainingMap(appContext, p),
                                                CooldownManager.getAllArmedDurations(appContext)
                                            )
                                        } else {
                                            if (!CooldownManager.hasRecordedArmedDuration(appContext, suspendKey)) {
                                                CooldownManager.recordArmedDuration(
                                                    appContext,
                                                    suspendKey,
                                                    CooldownManager.DURATION_30S_MS
                                                )
                                            }
                                            CooldownManager.startSnapshottedUnlockCooldown(
                                                context = appContext,
                                                lockKey = suspendKey,
                                                fallbackDurationMs = CooldownManager.DURATION_30S_MS
                                            )
                                            val p = CooldownManager.getAllPendingCooldowns(appContext)
                                            CooldownStartOut(
                                                null,
                                                p,
                                                CooldownManager.computeRemainingMap(appContext, p),
                                                CooldownManager.getAllArmedDurations(appContext)
                                            )
                                        }
                                    }
                                    pendingCooldowns = pendingNow
                                    cooldownRemainingByKey = remNow
                                    armedDurations = armedNow
                                    if (errMsg != null) {
                                        errorMessage = errMsg
                                    }
                                }
                            } finally {
                                busyPackages = busyPackages - appItem.packageName
                            }
                        }
                    },
                    onToggleFreeze = { appItem, shouldHide ->
                        if (isBatchAppMutating || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            try {
                                val freezeKey = CooldownManager.appFreezeLockKey(appItem.packageName)
                                if (shouldHide) {
                                    val result = withContext(Dispatchers.IO) {
                                        if (appItem.packageName == BrowserDnsPolicyManager.CHROME_PACKAGE &&
                                            BrowserDnsPolicyManager.getBrowserDnsStatus(appContext).isBrowserLockArmed
                                        ) {
                                            Result.failure<Long>(
                                                IllegalStateException(
                                                    "Cannot freeze Google Chrome while Chrome-Only Browser Lock is armed."
                                                )
                                            )
                                        } else {
                                            val chosenMs = CooldownManager.getPreferredDurationMs(appContext, freezeKey)
                                            val hideRes = AppSuspensionManager.setPackageHiddenGuarded(
                                                context = appContext,
                                                packageName = appItem.packageName,
                                                hidden = true,
                                                allowSystemApp = false
                                            )
                                            if (hideRes.isSuccess) {
                                                CooldownManager.cancelCooldown(appContext, freezeKey)
                                                CooldownManager.recordArmedDuration(appContext, freezeKey, chosenMs)
                                                Result.success(chosenMs)
                                            } else {
                                                Result.failure(
                                                    hideRes.exceptionOrNull()
                                                        ?: IllegalStateException("Freeze failed for ${appItem.label}.")
                                                )
                                            }
                                        }
                                    }
                                    result.onSuccess { chosenMs ->
                                        installedApps = installedApps.map { existing ->
                                            if (existing.packageName == appItem.packageName) {
                                                existing.copy(isHidden = true)
                                            } else {
                                                existing
                                            }
                                        }
                                        armedDurations = armedDurations + (freezeKey to chosenMs)
                                        pendingCooldowns = pendingCooldowns - freezeKey
                                    }.onFailure { err ->
                                        isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                        errorMessage = err.localizedMessage ?: "Freeze update failed"
                                    }
                                } else {
                                    // Unfreezing ALWAYS goes through per-app cooldown & oem_escape_lock guard
                                    val (errMsg, pendingNow, remNow, armedNow) = withContext(Dispatchers.IO) {
                                        data class FreezeCooldownOut(
                                            val err: String?,
                                            val pending: Map<String, PendingCooldown>,
                                            val rem: Map<String, Long>,
                                            val armed: Map<String, Long>
                                        )
                                        if (SystemPolicyManager.isManagedOemEscapePackageWhileArmed(
                                                appContext,
                                                appItem.packageName
                                            )
                                        ) {
                                            val p = CooldownManager.getAllPendingCooldowns(appContext)
                                            FreezeCooldownOut(
                                                "Cannot unfreeze ${appItem.label} while One UI 7 Escape-Hatch Shield is armed.",
                                                p,
                                                CooldownManager.computeRemainingMap(appContext, p),
                                                CooldownManager.getAllArmedDurations(appContext)
                                            )
                                        } else {
                                            if (!CooldownManager.hasRecordedArmedDuration(appContext, freezeKey)) {
                                                CooldownManager.recordArmedDuration(
                                                    appContext,
                                                    freezeKey,
                                                    CooldownManager.DURATION_30S_MS
                                                )
                                            }
                                            CooldownManager.startSnapshottedUnlockCooldown(
                                                context = appContext,
                                                lockKey = freezeKey,
                                                fallbackDurationMs = CooldownManager.DURATION_30S_MS
                                            )
                                            val p = CooldownManager.getAllPendingCooldowns(appContext)
                                            FreezeCooldownOut(
                                                null,
                                                p,
                                                CooldownManager.computeRemainingMap(appContext, p),
                                                CooldownManager.getAllArmedDurations(appContext)
                                            )
                                        }
                                    }
                                    pendingCooldowns = pendingNow
                                    cooldownRemainingByKey = remNow
                                    armedDurations = armedNow
                                    if (errMsg != null) {
                                        errorMessage = errMsg
                                    }
                                }
                            } finally {
                                busyPackages = busyPackages - appItem.packageName
                            }
                        }
                    },
                    onConfirmAppCooldownUnlock = { appItem, isFreeze ->
                        if (isBatchAppMutating || busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        jobHolder.appsRefreshJob?.cancel()
                        jobHolder.appsRequestId++
                        isRefreshingApps = false
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            try {
                                val key = if (isFreeze) {
                                    CooldownManager.appFreezeLockKey(appItem.packageName)
                                } else {
                                    CooldownManager.appSuspendLockKey(appItem.packageName)
                                }
                                val (ok, errMsg, pendingNow, remNow, armedNow) = withContext(Dispatchers.IO) {
                                    data class UnlockAppOut(
                                        val ok: Boolean,
                                        val err: String?,
                                        val pending: Map<String, PendingCooldown>,
                                        val rem: Map<String, Long>,
                                        val armed: Map<String, Long>
                                    )
                                    if (!isFreeze &&
                                        BrowserDnsPolicyManager.isManagedSecondaryBrowserWhileArmed(
                                            appContext,
                                            appItem.packageName
                                        )
                                    ) {
                                        val p = CooldownManager.getAllPendingCooldowns(appContext)
                                        return@withContext UnlockAppOut(
                                            false,
                                            "Cannot unsuspend ${appItem.label} while Chrome-Only Browser Lock is armed.",
                                            p,
                                            CooldownManager.computeRemainingMap(appContext, p),
                                            CooldownManager.getAllArmedDurations(appContext)
                                        )
                                    }
                                    if (isFreeze &&
                                        SystemPolicyManager.isManagedOemEscapePackageWhileArmed(
                                            appContext,
                                            appItem.packageName
                                        )
                                    ) {
                                        val p = CooldownManager.getAllPendingCooldowns(appContext)
                                        return@withContext UnlockAppOut(
                                            false,
                                            "Cannot unfreeze ${appItem.label} while One UI 7 Escape-Hatch Shield is armed.",
                                            p,
                                            CooldownManager.computeRemainingMap(appContext, p),
                                            CooldownManager.getAllArmedDurations(appContext)
                                        )
                                    }
                                    if (!CooldownManager.isReadyToUnlock(appContext, key)) {
                                        val remMs = CooldownManager.getRemainingMs(appContext, key)
                                        val p = CooldownManager.getAllPendingCooldowns(appContext)
                                        return@withContext UnlockAppOut(
                                            false,
                                            "Cooldown still active (${CooldownManager.formatRemainingTime(remMs)} remaining).",
                                            p,
                                            CooldownManager.computeRemainingMap(appContext, p),
                                            CooldownManager.getAllArmedDurations(appContext)
                                        )
                                    }
                                    val opRes = if (isFreeze) {
                                        AppSuspensionManager.setPackageHiddenGuarded(
                                            context = appContext,
                                            packageName = appItem.packageName,
                                            hidden = false,
                                            allowSystemApp = false
                                        )
                                    } else {
                                        val res = AppSuspensionManager.setPackageSuspended(
                                            appContext,
                                            appItem.packageName,
                                            false
                                        )
                                        if (res.isSuccess) {
                                            val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
                                            val admin = AppSuspensionManager.getAdminComponent(appContext)
                                            val stillSusp = runCatching {
                                                dpm?.isPackageSuspended(admin, appItem.packageName) == true
                                            }.getOrDefault(false)
                                            if (stillSusp) {
                                                Result.failure(
                                                    IllegalStateException("Android did not clear suspension for ${appItem.label}.")
                                                )
                                            } else {
                                                WatchdogPreferences.removeUserSuspendedPackageDirectBoot(
                                                    appContext,
                                                    appItem.packageName
                                                )
                                                Result.success(Unit)
                                            }
                                        } else {
                                            res
                                        }
                                    }
                                    if (opRes.isSuccess) {
                                        CooldownManager.consumeAndClearCooldown(appContext, key)
                                        CooldownManager.clearArmedDuration(appContext, key)
                                    }
                                    val p = CooldownManager.getAllPendingCooldowns(appContext)
                                    UnlockAppOut(
                                        opRes.isSuccess,
                                        opRes.exceptionOrNull()?.localizedMessage,
                                        p,
                                        CooldownManager.computeRemainingMap(appContext, p),
                                        CooldownManager.getAllArmedDurations(appContext)
                                    )
                                }
                                pendingCooldowns = pendingNow
                                cooldownRemainingByKey = remNow
                                armedDurations = armedNow
                                if (ok) {
                                    installedApps = installedApps.map { existing ->
                                        if (existing.packageName == appItem.packageName) {
                                            if (isFreeze) existing.copy(isHidden = false) else existing.copy(isSuspended = false)
                                        } else {
                                            existing
                                        }
                                    }
                                } else if (errMsg != null) {
                                    isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                                    errorMessage = errMsg
                                }
                            } finally {
                                busyPackages = busyPackages - appItem.packageName
                            }
                        }
                    },
                    onCancelAppCooldown = { pkg, isFreeze ->
                        if (isBatchAppMutating || busyPackages.contains(pkg)) return@SuspendAppsTab
                        errorMessage = null
                        busyPackages = busyPackages + pkg
                        scope.launch {
                            try {
                                val key = if (isFreeze) {
                                    CooldownManager.appFreezeLockKey(pkg)
                                } else {
                                    CooldownManager.appSuspendLockKey(pkg)
                                }
                                val (pendingNow, remNow) = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, key)
                                    val p = CooldownManager.getAllPendingCooldowns(appContext)
                                    p to CooldownManager.computeRemainingMap(appContext, p)
                                }
                                pendingCooldowns = pendingNow
                                cooldownRemainingByKey = remNow
                            } finally {
                                busyPackages = busyPackages - pkg
                            }
                        }
                    },
                    onScheduleReconciled = { triggerAppsRefresh(showSystemApps) },
                    expandOvernightRequestNonce = expandOvernightRequestNonce,
                    modifier = Modifier.weight(1f)
                )

                else -> LocksTab(
                    isDeviceOwner = isDeviceOwner,
                    isHydrating = !hasLoadedPolicyOnce,
                    packageName = appContext.packageName,
                    lockSpecs = lockSpecs,
                    systemPolicyStatus = systemPolicyStatus,
                    recoveryStatus = recoveryStatus,
                    bootShieldEnabled = bootShieldEnabled,
                    hideBootShieldExitButton = hideBootShieldExitButton,
                    preferredDurations = preferredDurations,
                    armedDurations = armedDurations,
                    pendingCooldowns = pendingCooldowns,
                    cooldownRemainingByKey = cooldownRemainingByKey,
                    busyLockKeys = busyLockKeys,
                    isBatchArming = isBatchArming,
                    isRecoveryBusy = isRecoveryBusy,
                    batchExpanded = batchExpanded,
                    batchDurationMs = batchDurationMs,
                    batchSelectedKeys = batchSelectedKeys,
                    dnsHostInput = dnsHostInput,
                    dnsCustomMode = dnsCustomMode,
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
                        if (!spec.isSupported) return@LocksTab
                        val hasCompanions = systemPolicyStatus.companionCandidates.any { it.isSelected && it.isInstalled }
                        val hasOemEscape = systemPolicyStatus.oemEscapeCandidates.any { it.isSelected && it.isInstalled }
                        val guardEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled
                        val requiresGuard = lockKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                            lockKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD
                        val resolvedTargetMs = CooldownManager.resolveLockDurationMs(lockKey, batchDurationMs)
                        val existingSnapMs = CooldownManager.resolveLockDurationMs(
                            lockKey,
                            pendingCooldowns[lockKey]?.durationMs
                                ?: armedDurations[lockKey]
                                ?: preferredDurations[lockKey]
                                ?: CooldownManager.defaultDurationForLockKey(lockKey)
                        )
                        val eligibleArm = !spec.isArmed && spec.canArm &&
                            (lockKey != CooldownManager.LOCK_KEY_COMPANION_SHIELD || hasCompanions) &&
                            (lockKey != CooldownManager.LOCK_KEY_OEM_ESCAPE || hasOemEscape) &&
                            (!requiresGuard || guardEnabled)
                        val eligibleRatchet = spec.isArmed && resolvedTargetMs > existingSnapMs
                        if (!eligibleArm && !eligibleRatchet) return@LocksTab
                        batchSelectedKeys = if (batchSelectedKeys.contains(lockKey)) {
                            batchSelectedKeys - lockKey
                        } else {
                            batchSelectedKeys + lockKey
                        }
                    },
                    onSelectAllSafeBatch = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        val hasCompanions = systemPolicyStatus.companionCandidates.any { it.isSelected && it.isInstalled }
                        val hasOemEscape = systemPolicyStatus.oemEscapeCandidates.any { it.isSelected && it.isInstalled }
                        val guardEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled
                        batchSelectedKeys = lockSpecs
                            .filter { spec ->
                                if (spec.excludedFromSafeBatch || !spec.isSupported) return@filter false
                                if (!spec.isArmed) {
                                    val requiresGuard = spec.lockKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                                        spec.lockKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD
                                    spec.canArm &&
                                        (spec.lockKey != CooldownManager.LOCK_KEY_COMPANION_SHIELD || hasCompanions) &&
                                        (spec.lockKey != CooldownManager.LOCK_KEY_OEM_ESCAPE || hasOemEscape) &&
                                        (!requiresGuard || guardEnabled)
                                } else {
                                    val targetMs = CooldownManager.resolveLockDurationMs(spec.lockKey, batchDurationMs)
                                    val currentMs = CooldownManager.resolveLockDurationMs(
                                        spec.lockKey,
                                        pendingCooldowns[spec.lockKey]?.durationMs
                                            ?: armedDurations[spec.lockKey]
                                            ?: preferredDurations[spec.lockKey]
                                            ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                                    )
                                    targetMs > currentMs
                                }
                            }
                            .map { it.lockKey }
                            .toSet()
                    },
                    onClearBatchSelection = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        batchSelectedKeys = emptySet()
                    },
                    onRequestBatchArm = {
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.isNotEmpty()) return@LocksTab
                        val hasCompanions = systemPolicyStatus.companionCandidates.any { it.isSelected && it.isInstalled }
                        val hasOemEscape = systemPolicyStatus.oemEscapeCandidates.any { it.isSelected && it.isInstalled }
                        val guardEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled
                        val eligibleSpecs = lockSpecs.filter { spec ->
                            if (!batchSelectedKeys.contains(spec.lockKey) || !spec.isSupported) return@filter false
                            if (!spec.isArmed) {
                                val requiresGuard = spec.lockKey == CooldownManager.LOCK_KEY_WATCHDOG ||
                                    spec.lockKey == CooldownManager.LOCK_KEY_OVERLAY_GUARD
                                spec.canArm &&
                                    (spec.lockKey != CooldownManager.LOCK_KEY_COMPANION_SHIELD || hasCompanions) &&
                                    (spec.lockKey != CooldownManager.LOCK_KEY_OEM_ESCAPE || hasOemEscape) &&
                                    (!requiresGuard || guardEnabled)
                            } else {
                                val targetMs = CooldownManager.resolveLockDurationMs(spec.lockKey, batchDurationMs)
                                val currentMs = CooldownManager.resolveLockDurationMs(
                                    spec.lockKey,
                                    pendingCooldowns[spec.lockKey]?.durationMs
                                        ?: armedDurations[spec.lockKey]
                                        ?: preferredDurations[spec.lockKey]
                                        ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                                )
                                targetMs > currentMs
                            }
                        }
                        if (eligibleSpecs.isEmpty()) return@LocksTab
                        val eligibleKeys = eligibleSpecs.map { it.lockKey }

                        val dnsSpecBeingArmed = eligibleSpecs.any { it.lockKey == CooldownManager.LOCK_KEY_DNS && !it.isArmed }
                        val validatedDnsHost = if (dnsSpecBeingArmed) {
                            val validation = BrowserDnsPolicyManager.validateDotHostname(dnsHostInput)
                            if (!validation.isValid) {
                                errorMessage = "Private DNS & VPN Lock: ${validation.errorMessage ?: "Invalid DoT hostname"}"
                                return@LocksTab
                            }
                            validation.normalizedHost
                        } else {
                            null
                        }

                        var armCount = 0
                        var ratchetCount = 0
                        val highImpactItems = ArrayList<BatchHighImpactItem>()
                        for (spec in eligibleSpecs) {
                            val targetMs = CooldownManager.resolveLockDurationMs(spec.lockKey, batchDurationMs)
                            val prevMs = if (spec.isArmed) {
                                CooldownManager.resolveLockDurationMs(
                                    spec.lockKey,
                                    pendingCooldowns[spec.lockKey]?.durationMs
                                        ?: armedDurations[spec.lockKey]
                                        ?: preferredDurations[spec.lockKey]
                                        ?: CooldownManager.defaultDurationForLockKey(spec.lockKey)
                                )
                            } else {
                                null
                            }
                            if (spec.isArmed) ratchetCount++ else armCount++
                            val isHighImpactOp = when {
                                spec.lockKey == CooldownManager.LOCK_KEY_ADB -> true
                                spec.lockKey == CooldownManager.LOCK_KEY_APPS_CONTROL -> true
                                spec.lockKey == CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> true
                                spec.isArmed && HIGH_IMPACT_RATCHET_KEYS.contains(spec.lockKey) -> true
                                spec.lockKey == CooldownManager.LOCK_KEY_INSTALL &&
                                    targetMs >= CooldownManager.INSTALL_LOCK_CONFIRM_MIN_DURATION_MS -> true
                                spec.lockKey == CooldownManager.LOCK_KEY_UNKNOWN_SOURCES &&
                                    targetMs >= CooldownManager.UNKNOWN_SOURCES_CONFIRM_MIN_DURATION_MS -> true
                                spec.lockKey == CooldownManager.LOCK_KEY_DNS &&
                                    targetMs >= CooldownManager.DNS_LOCK_CONFIRM_MIN_DURATION_MS -> true
                                else -> false
                            }
                            if (isHighImpactOp) {
                                highImpactItems.add(
                                    BatchHighImpactItem(
                                        lockKey = spec.lockKey,
                                        title = lockDisplayTitle(spec.lockKey),
                                        targetDurationMs = targetMs,
                                        isRatchetUp = spec.isArmed,
                                        previousDurationMs = prevMs,
                                        cancelsCooldown = spec.isArmed && pendingCooldowns.containsKey(spec.lockKey)
                                    )
                                )
                            }
                        }

                        if (highImpactItems.isNotEmpty()) {
                            pendingConfirmation = PendingArmConfirmation.BatchHighImpact(
                                selectedLockKeys = eligibleKeys,
                                armCount = armCount,
                                ratchetCount = ratchetCount,
                                batchDurationMs = batchDurationMs,
                                highImpactItems = highImpactItems,
                                dnsHostname = validatedDnsHost,
                                isAdbEffective = systemPolicyStatus.isAdbLockArmed ||
                                    eligibleKeys.contains(CooldownManager.LOCK_KEY_ADB),
                                isInstallEffective = systemPolicyStatus.isInstallLockArmed ||
                                    eligibleKeys.contains(CooldownManager.LOCK_KEY_INSTALL)
                            )
                        } else {
                            executeBatchArmAndRatchet(eligibleKeys, batchDurationMs, validatedDnsHost)
                        }
                    },
                    onSelectLockDuration = { lockKey, nextDurationMs ->
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(lockKey)) return@LocksTab
                        val spec = lockSpecs.firstOrNull { it.lockKey == lockKey } ?: return@LocksTab
                        val isLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey)
                        if (isLocked) {
                            val currentArmedMs = CooldownManager.resolveLockDurationMs(
                                lockKey,
                                pendingCooldowns[lockKey]?.durationMs
                                    ?: armedDurations[lockKey]
                                    ?: preferredDurations[lockKey]
                                    ?: CooldownManager.defaultDurationForLockKey(lockKey)
                            )
                            val resolvedNextMs = CooldownManager.resolveLockDurationMs(lockKey, nextDurationMs)
                            if (resolvedNextMs <= currentArmedMs) return@LocksTab
                            if (HIGH_IMPACT_RATCHET_KEYS.contains(lockKey)) {
                                pendingConfirmation = PendingArmConfirmation.SingleRatchetUp(
                                    lockKey = lockKey,
                                    title = lockDisplayTitle(lockKey),
                                    fromDurationMs = currentArmedMs,
                                    toDurationMs = resolvedNextMs,
                                    cancelsActiveCooldown = pendingCooldowns.containsKey(lockKey)
                                )
                            } else {
                                executeSingleRatchet(lockKey, resolvedNextMs)
                            }
                            return@LocksTab
                        }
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

                                lockKey == CooldownManager.LOCK_KEY_UNKNOWN_SOURCES &&
                                    resolvedMs >= CooldownManager.UNKNOWN_SOURCES_CONFIRM_MIN_DURATION_MS -> {
                                    pendingConfirmation = PendingArmConfirmation.SingleUnknownSources(
                                        resolvedDurationMs = resolvedMs,
                                        isAdbAlreadyArmed = systemPolicyStatus.isAdbLockArmed
                                    )
                                }

                                lockKey == CooldownManager.LOCK_KEY_APPS_CONTROL -> {
                                    pendingConfirmation = PendingArmConfirmation.SingleAppsControl(
                                        resolvedDurationMs = resolvedMs
                                    )
                                }

                                lockKey == CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD -> {
                                    pendingConfirmation = PendingArmConfirmation.SingleChromeAccountGuard(
                                        resolvedDurationMs = resolvedMs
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
                                        lockKey == CooldownManager.LOCK_KEY_RECENTS ||
                                        lockKey == CooldownManager.LOCK_KEY_OEM_ESCAPE) &&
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
                    onUpdateProtectedCompanions = { nextPackages ->
                        val shieldKey = CooldownManager.LOCK_KEY_COMPANION_SHIELD
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(shieldKey)) {
                            return@LocksTab
                        }
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + shieldKey
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val out = SystemPolicyManager.updateProtectedCompanions(appContext, nextPackages)
                                    out to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to update protected companions."
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - shieldKey
                            }
                        }
                    },
                    onUpdateOemEscapePackages = { nextPackages ->
                        val escapeKey = CooldownManager.LOCK_KEY_OEM_ESCAPE
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(escapeKey)) {
                            return@LocksTab
                        }
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + escapeKey
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val out = SystemPolicyManager.updateOemEscapePackages(appContext, nextPackages)
                                    out to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to update One UI 7 escape-hatch selection."
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - escapeKey
                            }
                        }
                    },
                    webViewSyncNotice = webViewSyncNotice,
                    onResyncWebViewShield = {
                        val wvKey = CooldownManager.LOCK_KEY_WEBVIEW_SHIELD
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(wvKey)) {
                            return@LocksTab
                        }
                        errorMessage = null
                        webViewSyncNotice = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + wvKey
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val out = WebViewPolicySyncManager.syncWebViewPolicies(appContext)
                                    out to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (res.success) {
                                    webViewSyncNotice = "Synced WebView policies to ${res.syncedCount} app(s)."
                                } else {
                                    errorMessage = res.errorMessage ?: "WebView policy sync failed."
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - wvKey
                            }
                        }
                    },
                    onUpdateOverlayGuardBlockEntireScreen = { blockEntire ->
                        val overlayKey = CooldownManager.LOCK_KEY_OVERLAY_GUARD
                        if (!hasLoadedPolicyOnce || isBatchArming || busyLockKeys.contains(overlayKey)) {
                            return@LocksTab
                        }
                        errorMessage = null
                        jobHolder.refreshJob?.cancel()
                        jobHolder.policyRequestId++
                        busyLockKeys = busyLockKeys + overlayKey
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val out = SystemPolicyManager.setOverlayGuardBlockEntireScreen(
                                        appContext,
                                        blockEntire
                                    )
                                    out to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to update Appear-on-Top Guard scope."
                                }
                            } finally {
                                busyLockKeys = busyLockKeys - overlayKey
                            }
                        }
                    },
                    onOpenAccessibilitySettings = openAccessibilitySettings,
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
                                } else if (!res.noticeMessage.isNullOrBlank()) {
                                    webViewSyncNotice = res.noticeMessage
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
                        val validation = BrowserDnsPolicyManager.validateDotHostname(nextHost)
                        if (validation.isValid) {
                            val validHost = validation.normalizedHost
                            scope.launch(Dispatchers.IO) {
                                BrowserDnsPolicyManager.savePreferredDnsHost(appContext, validHost)
                            }
                        }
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
                        dnsCustomMode = false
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
                    onSelectDnsCustomMode = {
                        val dnsKey = CooldownManager.LOCK_KEY_DNS
                        if (!hasLoadedPolicyOnce || isBatchArming ||
                            busyLockKeys.contains(dnsKey) ||
                            systemPolicyStatus.isDnsLockArmed ||
                            pendingCooldowns.containsKey(dnsKey)
                        ) {
                            return@LocksTab
                        }
                        errorMessage = null
                        dnsCustomMode = true
                        dnsHostEditedLocally = true
                        val trimmed = dnsHostInput.trim().lowercase()
                        if (trimmed == BrowserDnsPolicyManager.DNS_HOST_ADGUARD_FAMILY ||
                            trimmed == BrowserDnsPolicyManager.DNS_HOST_CLOUDFLARE_FAMILY
                        ) {
                            dnsHostInput = ""
                        }
                    },
                    onSelectRecoveryGuardDuration = { nextMs ->
                        val recKey = CooldownManager.LOCK_KEY_RECOVERY_KEY
                        if (!hasLoadedPolicyOnce || isRecoveryBusy || isBatchArming) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val (errMsg, snapshot) = withContext(Dispatchers.IO) {
                                    val err = if (EmergencyRecoveryManager.isRecoveryEnabled(appContext)) {
                                        val r = CooldownManager.ratchetArmedDurationUp(appContext, recKey, nextMs)
                                        if (r.success) null else r.errorMessage
                                    } else {
                                        CooldownManager.setPreferredDurationMs(appContext, recKey, nextMs)
                                        null
                                    }
                                    err to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (errMsg != null) errorMessage = errMsg
                            } finally {
                                isRecoveryBusy = false
                            }
                        }
                    },
                    onOpenGenerateRecoverySetup = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val generated = withContext(Dispatchers.Default) {
                                    EmergencyRecoveryManager.generateNewRecoveryKey()
                                }
                                val guardMs = CooldownManager.resolveLockDurationMs(
                                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                                    preferredDurations[CooldownManager.LOCK_KEY_RECOVERY_KEY]
                                        ?: CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                )
                                setupKeyModalState = SetupKeyModalState(
                                    formattedKey = generated,
                                    isRotation = false,
                                    guardDurationMs = guardMs
                                )
                            } finally {
                                isRecoveryBusy = false
                            }
                        }
                    },
                    onOpenEmergencyUnlock = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        emergencyUnlockError = null
                        showEmergencyUnlockDialog = true
                    },
                    onOpenVerifyCurrentForDisable = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        verifyCurrentError = null
                        verifyCurrentDialogMode = VerifyCurrentMode.DISABLE
                    },
                    onOpenVerifyCurrentForRotate = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        verifyCurrentError = null
                        verifyCurrentDialogMode = VerifyCurrentMode.ROTATE
                    },
                    onStartRecoveryGuardCooldown = {
                        val recKey = CooldownManager.LOCK_KEY_RECOVERY_KEY
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    CooldownManager.startSnapshottedUnlockCooldown(
                                        context = appContext,
                                        lockKey = recKey,
                                        fallbackDurationMs = CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS,
                                        minDurationMs = CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                    )
                                    loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                            } finally {
                                isRecoveryBusy = false
                            }
                        }
                    },
                    onCancelRecoveryGuardCooldown = {
                        val recKey = CooldownManager.LOCK_KEY_RECOVERY_KEY
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    CooldownManager.cancelCooldown(appContext, recKey)
                                    loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                            } finally {
                                isRecoveryBusy = false
                            }
                        }
                    },
                    onConfirmCooldownDisableRecovery = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val (res, snapshot) = withContext(Dispatchers.IO) {
                                    val r = EmergencyRecoveryManager.disableRecoveryKeyAfterCooldown(appContext)
                                    r to loadFullLockSnapshotOnIo(appContext)
                                }
                                applyLockSnapshot(snapshot)
                                if (!res.success) {
                                    errorMessage = res.errorMessage ?: "Failed to disable recovery key."
                                }
                            } finally {
                                isRecoveryBusy = false
                            }
                        }
                    },
                    onConfirmCooldownRotateRecovery = {
                        if (!hasLoadedPolicyOnce || isRecoveryBusy) return@LocksTab
                        errorMessage = null
                        isRecoveryBusy = true
                        scope.launch {
                            try {
                                val generated = withContext(Dispatchers.Default) {
                                    EmergencyRecoveryManager.generateNewRecoveryKey()
                                }
                                val guardMs = CooldownManager.resolveLockDurationMs(
                                    CooldownManager.LOCK_KEY_RECOVERY_KEY,
                                    preferredDurations[CooldownManager.LOCK_KEY_RECOVERY_KEY]
                                        ?: CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                )
                                setupKeyModalState = SetupKeyModalState(
                                    formattedKey = generated,
                                    isRotation = true,
                                    guardDurationMs = guardMs,
                                    viaCooldown = true
                                )
                            } finally {
                                isRecoveryBusy = false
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

                    is PendingArmConfirmation.SingleUnknownSources -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
                            confirmation.resolvedDurationMs
                        )
                    }

                    is PendingArmConfirmation.SingleAppsControl -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_APPS_CONTROL,
                            confirmation.resolvedDurationMs
                        )
                    }

                    is PendingArmConfirmation.SingleChromeAccountGuard -> {
                        executeSingleArm(
                            CooldownManager.LOCK_KEY_CHROME_ACCOUNT_GUARD,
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

                    is PendingArmConfirmation.SingleRatchetUp -> {
                        executeSingleRatchet(
                            confirmation.lockKey,
                            confirmation.toDurationMs
                        )
                    }

                    is PendingArmConfirmation.BatchHighImpact -> {
                        executeBatchArmAndRatchet(
                            confirmation.selectedLockKeys,
                            confirmation.batchDurationMs,
                            confirmation.dnsHostname
                        )
                    }
                }
            }
        )
    }

    setupKeyModalState?.let { modal ->
        RecoveryKeySetupDialog(
            formattedKey = modal.formattedKey,
            isRotation = modal.isRotation,
            guardDurationMs = modal.guardDurationMs,
            isBusy = isRecoveryBusy,
            onDismiss = {
                if (!isRecoveryBusy) {
                    setupKeyModalState = null
                }
            },
            onConfirmActivated = {
                if (isRecoveryBusy) return@RecoveryKeySetupDialog
                isRecoveryBusy = true
                errorMessage = null
                scope.launch {
                    try {
                        val (res, snapshot) = withContext(Dispatchers.IO) {
                            val r = when {
                                !modal.isRotation -> EmergencyRecoveryManager.activateInitialRecoveryKey(
                                    context = appContext,
                                    formattedKey = modal.formattedKey,
                                    guardDurationMs = modal.guardDurationMs
                                )
                                modal.viaCooldown -> EmergencyRecoveryManager.rotateRecoveryKeyAfterCooldown(
                                    context = appContext,
                                    newFormattedKey = modal.formattedKey,
                                    requestedGuardDurationMs = modal.guardDurationMs
                                )
                                else -> EmergencyRecoveryManager.rotateRecoveryKeyWithCurrentKey(
                                    context = appContext,
                                    currentKeyInput = modal.verifiedCurrentKeyInput ?: "",
                                    newFormattedKey = modal.formattedKey,
                                    requestedGuardDurationMs = modal.guardDurationMs
                                )
                            }
                            r to loadFullLockSnapshotOnIo(appContext)
                        }
                        applyLockSnapshot(snapshot)
                        setupKeyModalState = null
                        if (!res.success) {
                            errorMessage = res.errorMessage ?: "Failed to activate recovery key."
                        }
                    } finally {
                        isRecoveryBusy = false
                    }
                }
            }
        )
    }

    if (showEmergencyUnlockDialog) {
        EmergencyRecoveryUnlockDialog(
            recoveryStatus = recoveryStatus,
            isBusy = isRecoveryBusy,
            errorText = emergencyUnlockError,
            onDismiss = {
                if (!isRecoveryBusy) {
                    showEmergencyUnlockDialog = false
                    emergencyUnlockError = null
                }
            },
            onSubmit = { candidateInput, scopeChoice ->
                if (isRecoveryBusy) return@EmergencyRecoveryUnlockDialog
                isRecoveryBusy = true
                emergencyUnlockError = null
                errorMessage = null
                scope.launch {
                    try {
                        val (res, snapshot) = withContext(Dispatchers.IO) {
                            val r = EmergencyRecoveryManager.verifyAndExecuteEmergencyRecovery(
                                context = appContext,
                                candidateInput = candidateInput,
                                scope = scopeChoice
                            )
                            r to loadFullLockSnapshotOnIo(appContext)
                        }
                        applyLockSnapshot(snapshot)
                        if (res.success) {
                            showEmergencyUnlockDialog = false
                            emergencyUnlockError = null
                            if (busyPackages.isEmpty()) {
                                triggerAppsRefresh(showSystemApps)
                            }
                        } else {
                            emergencyUnlockError = res.errorMessage ?: "Emergency recovery failed."
                            if (res.releasedLocks.isNotEmpty() && busyPackages.isEmpty()) {
                                triggerAppsRefresh(showSystemApps)
                            }
                        }
                    } finally {
                        isRecoveryBusy = false
                    }
                }
            }
        )
    }

    verifyCurrentDialogMode?.let { mode ->
        RecoveryVerifyCurrentKeyDialog(
            isRotateAction = mode == VerifyCurrentMode.ROTATE,
            recoveryStatus = recoveryStatus,
            isBusy = isRecoveryBusy,
            errorText = verifyCurrentError,
            onDismiss = {
                if (!isRecoveryBusy) {
                    verifyCurrentDialogMode = null
                    verifyCurrentError = null
                }
            },
            onSubmit = { currentInput ->
                if (isRecoveryBusy) return@RecoveryVerifyCurrentKeyDialog
                isRecoveryBusy = true
                verifyCurrentError = null
                errorMessage = null
                scope.launch {
                    try {
                        if (mode == VerifyCurrentMode.DISABLE) {
                            val (res, snapshot) = withContext(Dispatchers.IO) {
                                val r = EmergencyRecoveryManager.disableRecoveryKeyWithCurrentKey(
                                    appContext,
                                    currentInput
                                )
                                r to loadFullLockSnapshotOnIo(appContext)
                            }
                            applyLockSnapshot(snapshot)
                            if (res.success) {
                                verifyCurrentDialogMode = null
                                verifyCurrentError = null
                            } else {
                                verifyCurrentError = res.errorMessage ?: "Verification failed."
                            }
                        } else {
                            val verifyRes = withContext(Dispatchers.IO) {
                                EmergencyRecoveryManager.verifyCurrentKeyOnly(appContext, currentInput)
                            }
                            recoveryStatus = verifyRes.status
                            if (verifyRes.success) {
                                val generated = withContext(Dispatchers.Default) {
                                    EmergencyRecoveryManager.generateNewRecoveryKey()
                                }
                                val guardMs = maxOf(
                                    CooldownManager.getArmedDurationMs(
                                        appContext,
                                        CooldownManager.LOCK_KEY_RECOVERY_KEY
                                    ),
                                    CooldownManager.MINIMUM_HIGH_SECURITY_DURATION_MS
                                )
                                verifyCurrentDialogMode = null
                                verifyCurrentError = null
                                setupKeyModalState = SetupKeyModalState(
                                    formattedKey = generated,
                                    isRotation = true,
                                    guardDurationMs = guardMs,
                                    verifiedCurrentKeyInput = currentInput,
                                    viaCooldown = false
                                )
                            } else {
                                verifyCurrentError = verifyRes.errorMessage ?: "Verification failed."
                            }
                        }
                    } finally {
                        isRecoveryBusy = false
                    }
                }
            }
        )
    }
    }
}

@Composable
private fun TacticalShieldHeader(
    modeLabel: String,
    badgeText: String,
    activeSegments: Int,
    mood: HudMood,
    modifier: Modifier = Modifier
) {
    val palette = LocalTacticalPalette.current
    val accent = palette.accent
    val shape = RoundedCornerShape(TacticalTokens.CardRadius)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(shape)
                        .background(TacticalTokens.BgElevated)
                        .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), shape),
                    contentAlignment = Alignment.Center
                ) {
                    PixelShieldSprite(
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "FOCUS LOCK",
                        color = TacticalTokens.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = modeLabel,
                        color = TacticalTokens.TextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Text(
                text = badgeText,
                color = accent,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(shape)
                    .background(accent.copy(alpha = 0.14f))
                    .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), shape)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SHIELD",
                color = TacticalTokens.TextMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
            ShieldIntegrityBar(
                activeSegments = activeSegments,
                totalSegments = 10,
                mood = mood,
                activeColor = accent,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TacticalBottomNavBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(TacticalTokens.BgSurface)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(TacticalTokens.BorderWidth)
                .background(TacticalTokens.BorderHairline)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TacticalBottomNavItem(
                label = "COCKPIT",
                selected = selectedTab == 0,
                modifier = Modifier.weight(1f),
                onClick = { onSelectTab(0) },
                icon = { tint ->
                    PixelCrownSprite(
                        tint = tint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            TacticalBottomNavItem(
                label = "SHIELDS",
                selected = selectedTab == 1,
                modifier = Modifier.weight(1f),
                onClick = { onSelectTab(1) },
                icon = { tint ->
                    PixelShieldSprite(
                        tint = tint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            TacticalBottomNavItem(
                label = "VAULT",
                selected = selectedTab == 2,
                modifier = Modifier.weight(1f),
                onClick = { onSelectTab(2) },
                icon = { tint ->
                    PixelLockSprite(
                        tint = tint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun TacticalBottomNavItem(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    val palette = LocalTacticalPalette.current
    val accent = palette.accent
    val shape = RoundedCornerShape(TacticalTokens.CardRadius)
    val contentTint = if (selected) accent else TacticalTokens.TextMuted

    Column(
        modifier = modifier
            .heightIn(min = TacticalTokens.MinTouchTarget)
            .clip(shape)
            .background(
                if (selected) accent.copy(alpha = 0.14f) else Color.Transparent
            )
            .border(
                width = TacticalTokens.BorderWidth,
                color = if (selected) accent else Color.Transparent,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        icon(contentTint)
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = contentTint,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun WatchdogTab(
    activeThemeId: TacticalThemeId,
    onSelectTheme: (TacticalThemeId) -> Unit,
    isDeviceOwner: Boolean,
    hasSecureSettings: Boolean,
    hasNotifications: Boolean,
    isWatchdogRunning: Boolean,
    isSettingsGuardEnabled: Boolean,
    guardComponentString: String,
    isWatchdogLockArmed: Boolean,
    watchdogArmedDurationMs: Long,
    watchdogPendingCooldown: PendingCooldown?,
    watchdogCooldownRemainingMs: Long,
    isOverlayGuardLockArmed: Boolean,
    isBrowserLockArmed: Boolean,
    suspendedAppCount: Int,
    privateDnsHost: String?,
    isDnsLockArmed: Boolean,
    installedApps: List<InstalledAppItem>,
    onQuickBlockReconciled: () -> Unit,
    onNavigateToShields: (expandOvernight: Boolean) -> Unit,
    onNavigateToVault: () -> Unit,
    packageName: String,
    installedServices: List<InstalledAccessibilityItem>,
    guardedServices: Set<String>,
    onRequestNotifications: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartWatchdog: () -> Unit,
    onStopWatchdog: () -> Unit,
    onToggleService: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalTacticalPalette.current
    val watchdogLocked = isWatchdogLockArmed || watchdogPendingCooldown != null
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    val guardComponent = remember(guardComponentString) {
        ComponentName.unflattenFromString(guardComponentString)
    }
    val canonicalGuardedComponents = remember(guardedServices) {
        guardedServices.mapNotNull { ComponentName.unflattenFromString(it.trim()) }.toSet()
    }
    val coreHealthyCount = listOf(
        isDeviceOwner,
        hasSecureSettings,
        isWatchdogRunning,
        isSettingsGuardEnabled
    ).count { it }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp)
    ) {
        if (watchdogLocked) {
            item(key = "watchdog_lock_banner") {
                val durationLabel = CooldownManager.formatDurationShort(watchdogArmedDurationMs)
                val bodyText = if (watchdogPendingCooldown != null) {
                    "Unlock cooldown active: ${CooldownManager.formatRemainingTime(watchdogCooldownRemainingMs)} remaining (complete unlock in VAULT tab). Adding new guarded services remains allowed."
                } else {
                    "Stopping Watchdog or removing guarded services is blocked. Adding new guarded services remains allowed."
                }
                InfoBanner(
                    title = "WATCHDOG TIME-LOCKED ($durationLabel) — Unlock in VAULT tab",
                    body = bodyText,
                    accentColor = AccentAmber
                )
            }
        }

        item(key = "cockpit_overview") {
            CockpitOverviewSection(
                context = LocalContext.current,
                activeThemeId = activeThemeId,
                onSelectTheme = onSelectTheme,
                isDeviceOwner = isDeviceOwner,
                isSettingsGuardEnabled = isSettingsGuardEnabled,
                suspendedAppCount = suspendedAppCount,
                privateDnsHost = privateDnsHost,
                isDnsLockArmed = isDnsLockArmed,
                onQuickBlockReconciled = onQuickBlockReconciled,
                onNavigateToShields = onNavigateToShields,
                onNavigateToVault = onNavigateToVault
            )
        }

        item(key = "quick_block_section") {
            QuickBlockSection(
                context = LocalContext.current,
                isDeviceOwner = isDeviceOwner,
                installedApps = installedApps,
                isBrowserLockArmed = isBrowserLockArmed,
                onQuickBlockReconciled = onQuickBlockReconciled
            )
        }

        item(key = "digital_detox_section") {
            DigitalDetoxCard(
                context = LocalContext.current,
                isDeviceOwner = isDeviceOwner,
                installedApps = installedApps,
                onDetoxReconciled = onQuickBlockReconciled
            )
        }

        item(key = "behavior_guard_section") {
            BehaviorGuardSection(context = LocalContext.current)
        }

        item(key = "diagnostics_accordion_header") {
            TacticalCard(
                accentOverride = if (diagnosticsExpanded) palette.accent else TacticalTokens.BorderStrong,
                borderColor = if (diagnosticsExpanded) palette.accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
                contentPadding = PaddingValues(0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TacticalTokens.MinTouchTarget)
                        .clickable { diagnosticsExpanded = !diagnosticsExpanded }
                        .padding(horizontal = TacticalTokens.CardPadding, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "DIAGNOSTICS & GUARDED ACCESSIBILITY",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = TacticalTokens.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$coreHealthyCount/4 core checks · ${guardedServices.size} guarded services",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = TacticalTokens.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (diagnosticsExpanded) "[HIDE]" else "[EXPAND]",
                        color = palette.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }

        if (diagnosticsExpanded) {
            item(key = "watchdog_diagnostics") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusRow(label = "Device Owner", active = isDeviceOwner)
                    StatusRow(label = "WRITE_SECURE_SETTINGS", active = hasSecureSettings)
                    StatusRow(label = "Watchdog Service", active = isWatchdogRunning)
                    StatusRow(label = "FocusLock Guard (Accessibility)", active = isSettingsGuardEnabled)

                    if (!isSettingsGuardEnabled) {
                        OutlinedButton(
                            onClick = onOpenAccessibilitySettings,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Accessibility Settings")
                        }
                    }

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
                            enabled = isWatchdogRunning && !watchdogLocked,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (watchdogLocked) "Stop [Locked]" else "Stop")
                        }
                    }

                    com.focuslock.app.ui.DetoxRestoredHomeDiagnosticsRow()
                }
            }

            item(key = "one_ui_persistence_checklist") {
                OneUiPersistenceChecklistCard(packageName = packageName)
            }

            item(key = "guarded_services_header") {
                Text(
                    text = "GUARDED ACCESSIBILITY SERVICES (${guardedServices.size})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = TextSecondary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(
                items = installedServices,
                key = { it.componentString },
                contentType = { "accessibility_row" }
            ) { item ->
                val itemComponent = ComponentName.unflattenFromString(item.componentString.trim())
                val isChecked = guardedServices.contains(item.componentString) ||
                    (itemComponent != null && canonicalGuardedComponents.contains(itemComponent))
                val isGuardService = item.componentString == guardComponentString ||
                    (guardComponent != null && itemComponent == guardComponent)
                val isRowLocked = isChecked && (
                    watchdogLocked || (isOverlayGuardLockArmed && isGuardService)
                    )
                AccessibilityServiceRow(
                    item = item,
                    checked = isChecked,
                    lockedOn = isRowLocked,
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
    lockedOn: Boolean,
    onToggle: () -> Unit
) {
    val canInteract = !lockedOn
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (lockedOn) Color(0xFF26171C) else BgSurface)
            .clickable(enabled = canInteract, onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            enabled = canInteract,
            onCheckedChange = if (canInteract) {
                { onToggle() }
            } else {
                null
            }
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.label,
                    color = if (lockedOn) TextSecondary else TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (lockedOn) {
                    LockSmallTag(
                        text = "LOCKED ON",
                        textColor = AccentAmber,
                        bgColor = Color(0xFF2B2418)
                    )
                }
            }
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
internal fun FilterPill(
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
private fun LocksTab(
    isDeviceOwner: Boolean,
    isHydrating: Boolean,
    packageName: String,
    lockSpecs: List<LockFeatureSpec>,
    systemPolicyStatus: SystemPolicyStatus,
    recoveryStatus: RecoveryStatus,
    bootShieldEnabled: Boolean,
    hideBootShieldExitButton: Boolean,
    preferredDurations: Map<String, Long>,
    armedDurations: Map<String, Long>,
    pendingCooldowns: Map<String, PendingCooldown>,
    cooldownRemainingByKey: Map<String, Long>,
    busyLockKeys: Set<String>,
    isBatchArming: Boolean,
    isRecoveryBusy: Boolean,
    batchExpanded: Boolean,
    batchDurationMs: Long,
    batchSelectedKeys: Set<String>,
    dnsHostInput: String,
    dnsCustomMode: Boolean,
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
    onUpdateProtectedCompanions: (Set<String>) -> Unit,
    onUpdateOemEscapePackages: (Set<String>) -> Unit,
    webViewSyncNotice: String?,
    onResyncWebViewShield: () -> Unit,
    onUpdateOverlayGuardBlockEntireScreen: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onUpdateChromePolicyConfig: (ChromePolicyConfig) -> Unit,
    onDnsHostInputChange: (String) -> Unit,
    onSelectDnsPresetHost: (String) -> Unit,
    onSelectDnsCustomMode: () -> Unit,
    onSelectRecoveryGuardDuration: (Long) -> Unit,
    onOpenGenerateRecoverySetup: () -> Unit,
    onOpenEmergencyUnlock: () -> Unit,
    onOpenVerifyCurrentForDisable: () -> Unit,
    onOpenVerifyCurrentForRotate: () -> Unit,
    onStartRecoveryGuardCooldown: () -> Unit,
    onCancelRecoveryGuardCooldown: () -> Unit,
    onConfirmCooldownDisableRecovery: () -> Unit,
    onConfirmCooldownRotateRecovery: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current.applicationContext
    val installSideloadKeys = remember {
        setOf(
            CooldownManager.LOCK_KEY_INSTALL,
            CooldownManager.LOCK_KEY_SELF_UPDATE,
            CooldownManager.LOCK_KEY_UNKNOWN_SOURCES,
            CooldownManager.LOCK_KEY_SELF_UNINSTALL,
            CooldownManager.LOCK_KEY_UNINSTALL
        )
    }
    val installSideloadSpecs = remember(lockSpecs) {
        lockSpecs.filter { it.lockKey in installSideloadKeys }
    }
    val coreSpecs = remember(lockSpecs) {
        lockSpecs.filter {
            it.section == LockSectionGroup.CORE_SYSTEM_AND_ANTI_TAMPER &&
                it.lockKey !in installSideloadKeys
        }
    }
    val launcherBrowserNetworkSpecs = remember(lockSpecs) {
        lockSpecs.filter {
            it.section == LockSectionGroup.LAUNCHER_AND_NAVIGATION ||
                it.section == LockSectionGroup.BROWSER_AND_NETWORK_FORTRESS
        }
    }
    var shieldsExpanded by rememberSaveable { mutableStateOf(false) }
    var installExpanded by rememberSaveable { mutableStateOf(false) }
    var coreExpanded by rememberSaveable { mutableStateOf(false) }
    var networkExpanded by rememberSaveable { mutableStateOf(false) }
    var recoveryExpanded by rememberSaveable { mutableStateOf(false) }
    var tacticalShieldsArmedCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(appContext, isDeviceOwner, systemPolicyStatus.isDnsLockArmed, shieldsExpanded) {
        tacticalShieldsArmedCount = withContext(Dispatchers.IO) {
            val dnsActive = systemPolicyStatus.isDnsLockArmed ||
                PrivateDnsManager.readObservedState(appContext).mode == PrivateDnsMode.STRICT_HOST
            val historyActive = BrowserDnsPolicyManager.isHistoryAccountabilityLockActive(appContext)
            val zenActive = ZenRuleManager.isZenActive(appContext) || ZenRuleManager.isGrayscaleObservedOn(appContext)
            listOf(dnsActive, historyActive, zenActive).count { it }
        }
    }

    val isAnyMutationBusy = isHydrating || isBatchArming || isRecoveryBusy || busyLockKeys.isNotEmpty()
    val hasInstalledSelectedCompanions = remember(systemPolicyStatus.companionCandidates) {
        systemPolicyStatus.companionCandidates.any { it.isSelected && it.isInstalled }
    }
    val hasInstalledSelectedOemEscape = remember(systemPolicyStatus.oemEscapeCandidates) {
        systemPolicyStatus.oemEscapeCandidates.any { it.isSelected && it.isInstalled }
    }

    @Composable
    fun renderCard(spec: LockFeatureSpec) {
        val lockKey = spec.lockKey
        val isCardBusy = isHydrating || isBatchArming || isRecoveryBusy || busyLockKeys.contains(lockKey)
        val prefMs = preferredDurations[lockKey]
            ?: CooldownManager.defaultDurationForLockKey(lockKey)
        val extra: (@Composable () -> Unit)? = when (lockKey) {
            CooldownManager.LOCK_KEY_SELF_UPDATE -> {
                {
                    SelfUpdatePanel(
                        isSelfUpdateLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isDeviceOwner = isDeviceOwner,
                        isBusy = isCardBusy
                    )
                }
            }

            CooldownManager.LOCK_KEY_COMPANION_SHIELD -> {
                {
                    CompanionShieldConfigPanel(
                        candidates = systemPolicyStatus.companionCandidates,
                        isShieldLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isBusy = isCardBusy,
                        onUpdateSelectedPackages = onUpdateProtectedCompanions
                    )
                }
            }

            CooldownManager.LOCK_KEY_WATCHDOG -> {
                if (!systemPolicyStatus.settingsGuardAccessibilityEnabled) {
                    {
                        AccessibilityEnableHintPanel(
                            message = "Enable FocusLock Accessibility Watchdog in Android Settings first before arming Watchdog Time Lock.",
                            isBusy = isCardBusy,
                            onOpenAccessibilitySettings = onOpenAccessibilitySettings
                        )
                    }
                } else {
                    null
                }
            }

            CooldownManager.LOCK_KEY_OVERLAY_GUARD -> {
                {
                    OverlayGuardConfigPanel(
                        blockEntireScreen = systemPolicyStatus.overlayGuardBlockEntireScreen,
                        isGuardLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isAccessibilityEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled,
                        isBusy = isCardBusy,
                        onUpdateBlockEntireScreen = onUpdateOverlayGuardBlockEntireScreen,
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings
                    )
                }
            }

            CooldownManager.LOCK_KEY_OEM_ESCAPE -> {
                {
                    OemEscapeConfigPanel(
                        candidates = systemPolicyStatus.oemEscapeCandidates,
                        isShieldLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isBusy = isCardBusy,
                        onUpdateSelectedPackages = onUpdateOemEscapePackages
                    )
                }
            }

            CooldownManager.LOCK_KEY_CHROME_POLICY -> {
                {
                    val webViewLocked = systemPolicyStatus.isWebViewShieldLockArmed ||
                        pendingCooldowns.containsKey(CooldownManager.LOCK_KEY_WEBVIEW_SHIELD)
                    ChromePolicyConfigPanel(
                        config = systemPolicyStatus.browserDns.chromePolicyConfig,
                        isPolicyLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey) || webViewLocked,
                        isBusy = isCardBusy,
                        onUpdateConfig = onUpdateChromePolicyConfig
                    )
                }
            }

            CooldownManager.LOCK_KEY_WEBVIEW_SHIELD -> {
                {
                    WebViewShieldConfigPanel(
                        status = systemPolicyStatus.webViewShield,
                        isLocked = spec.isArmed || pendingCooldowns.containsKey(lockKey),
                        isBusy = isCardBusy,
                        syncNotice = webViewSyncNotice,
                        onResyncNow = onResyncWebViewShield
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

    val installArmed = installSideloadSpecs.count { it.isSupported && it.isArmed }
    val installTotal = installSideloadSpecs.count { it.isSupported }.coerceAtLeast(installSideloadSpecs.size)
    val coreArmed = coreSpecs.count { it.isSupported && it.isArmed }
    val coreTotal = coreSpecs.count { it.isSupported }.coerceAtLeast(coreSpecs.size)
    val networkArmed = launcherBrowserNetworkSpecs.count { it.isSupported && it.isArmed }
    val networkTotal = launcherBrowserNetworkSpecs.count { it.isSupported }.coerceAtLeast(launcherBrowserNetworkSpecs.size)
    val recoveryBadge = when {
        recoveryStatus.isLockedOut -> "LOCKOUT"
        recoveryStatus.isEnabled -> "ARMED"
        else -> "OPT-IN"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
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
            pendingCooldowns = pendingCooldowns,
            hasInstalledSelectedCompanions = hasInstalledSelectedCompanions,
            hasInstalledSelectedOemEscape = hasInstalledSelectedOemEscape,
            isSettingsGuardEnabled = systemPolicyStatus.settingsGuardAccessibilityEnabled,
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
            recoveryStatus = recoveryStatus,
            bootShieldEnabled = bootShieldEnabled,
            hideBootShieldExitButton = hideBootShieldExitButton
        )

        VaultAccordionSection(
            title = "01 // TACTICAL SHIELDS & ZEN",
            badgeText = "$tacticalShieldsArmedCount/3",
            hasActiveLocks = tacticalShieldsArmedCount > 0,
            expanded = shieldsExpanded,
            onToggle = { shieldsExpanded = !shieldsExpanded }
        ) {
            ShieldsControlSection(
                context = LocalContext.current,
                isDeviceOwner = isDeviceOwner,
                onPrivateDnsHostApplied = onSelectDnsPresetHost
            )
        }

        VaultAccordionSection(
            title = "02 // INSTALL & SIDELOAD",
            badgeText = "$installArmed/$installTotal",
            hasActiveLocks = installArmed > 0,
            expanded = installExpanded,
            onToggle = { installExpanded = !installExpanded }
        ) {
            for (spec in installSideloadSpecs) {
                renderCard(spec)
                if (spec.lockKey == CooldownManager.LOCK_KEY_INSTALL) {
                    com.focuslock.app.ui.PlayStoreLockCard(appContext = appContext, isDeviceOwner = isDeviceOwner)
                    com.focuslock.app.ui.ContentShieldCard(appContext = appContext, isDeviceOwner = isDeviceOwner)
                }
            }
        }

        VaultAccordionSection(
            title = "03 // CORE SYSTEM & ANTI-TAMPER",
            badgeText = "$coreArmed/$coreTotal",
            hasActiveLocks = coreArmed > 0,
            expanded = coreExpanded,
            onToggle = { coreExpanded = !coreExpanded }
        ) {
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
        }

        VaultAccordionSection(
            title = "04 // LAUNCHER, BROWSER & NETWORK",
            badgeText = "$networkArmed/$networkTotal",
            hasActiveLocks = networkArmed > 0,
            expanded = networkExpanded,
            onToggle = { networkExpanded = !networkExpanded }
        ) {
            for (spec in launcherBrowserNetworkSpecs) {
                renderCard(spec)
            }
        }

        VaultAccordionSection(
            title = "05 // OFFLINE RECOVERY VAULT",
            badgeText = recoveryBadge,
            hasActiveLocks = recoveryStatus.isEnabled,
            expanded = recoveryExpanded,
            onToggle = { recoveryExpanded = !recoveryExpanded }
        ) {
            val recoveryGuardKey = CooldownManager.LOCK_KEY_RECOVERY_KEY
            EmergencyRecoveryVaultCard(
                recoveryStatus = recoveryStatus,
                preferredGuardMs = preferredDurations[recoveryGuardKey]
                    ?: CooldownManager.defaultDurationForLockKey(recoveryGuardKey),
                armedGuardMs = armedDurations[recoveryGuardKey],
                guardPendingCooldown = pendingCooldowns[recoveryGuardKey],
                guardCooldownRemainingMs = cooldownRemainingByKey[recoveryGuardKey] ?: 0L,
                isBusy = isHydrating || isBatchArming || isRecoveryBusy || busyLockKeys.contains(recoveryGuardKey),
                onSelectGuardDuration = onSelectRecoveryGuardDuration,
                onOpenGenerateSetup = onOpenGenerateRecoverySetup,
                onOpenEmergencyUnlock = onOpenEmergencyUnlock,
                onOpenVerifyCurrentForDisable = onOpenVerifyCurrentForDisable,
                onOpenVerifyCurrentForRotate = onOpenVerifyCurrentForRotate,
                onStartGuardCooldown = onStartRecoveryGuardCooldown,
                onCancelGuardCooldown = onCancelRecoveryGuardCooldown,
                onConfirmCooldownDisable = onConfirmCooldownDisableRecovery,
                onConfirmCooldownRotate = onConfirmCooldownRotateRecovery
            )
        }
    }
}

@Composable
private fun VaultAccordionSection(
    title: String,
    badgeText: String,
    hasActiveLocks: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    val palette = LocalTacticalPalette.current
    val accent = if (hasActiveLocks) palette.accent else TacticalTokens.TextSecondary
    val shape = RoundedCornerShape(TacticalTokens.CardRadius)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TacticalCard(
            accentOverride = if (expanded || hasActiveLocks) palette.accent else TacticalTokens.BorderStrong,
            borderColor = if (expanded) palette.accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
            contentPadding = PaddingValues(0.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = TacticalTokens.MinTouchTarget)
                    .clickable(onClick = onToggle)
                    .padding(horizontal = TacticalTokens.CardPadding, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = TacticalTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(accent.copy(alpha = 0.14f))
                            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), shape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = badgeText,
                            color = accent,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Text(
                        text = if (expanded) "[HIDE]" else "[EXPAND]",
                        color = palette.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                content()
            }
        }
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
internal fun InfoBanner(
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
