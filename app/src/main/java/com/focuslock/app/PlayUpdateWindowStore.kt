package com.focuslock.app

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import com.focuslock.app.domain.PlayStoreLockMath.PlayUpdateWindowState
import java.io.File
import java.security.SecureRandom

/**
 * Crash-safe Device Protected Storage (`AtomicFile`) store for Play Store & Install Lock's
 * hidden weekly auto-update window (M20.3a).
 *
 * Strict secrecy invariant: NEVER log or expose the secretSeed, chosen weekday, backup weekday,
 * or next scheduled date/time.
 */
object PlayUpdateWindowStore {
    private const val TAG = "FocusLockPlayStore"
    private const val FILE_NAME = "play_update_window_state.dat"

    private const val KEY_SEED = "secretSeed"
    private const val KEY_COMPLETED_WEEK = "completedIsoWeekKey"
    private const val KEY_RETRY_COUNT = "retryCount"
    private const val KEY_WINDOW_UNTIL = "windowActiveUntilEpochMs"
    private const val KEY_AUTO_ENABLED = "autoUpdateWindowEnabled"

    private val ioLock = Any()

    private fun atomicFile(context: Context): AtomicFile = AtomicFile(
        File(context.applicationContext.createDeviceProtectedStorageContext().filesDir, FILE_NAME)
    )

    fun readOrCreate(context: Context): PlayUpdateWindowState = synchronized(ioLock) {
        val existing = readRaw(context)
        if (existing != null && existing.secretSeed != 0L) {
            return existing
        }
        val seed = generateNonZeroSeed()
        val created = PlayUpdateWindowState(
            secretSeed = seed,
            completedIsoWeekKey = existing?.completedIsoWeekKey ?: "",
            retryCount = existing?.retryCount ?: 0,
            windowActiveUntilEpochMs = existing?.windowActiveUntilEpochMs ?: 0L,
            autoUpdateWindowEnabled = existing?.autoUpdateWindowEnabled ?: true
        )
        writeLocked(context, created)
        return created
    }

    fun write(context: Context, state: PlayUpdateWindowState) = synchronized(ioLock) {
        val safeState = if (state.secretSeed == 0L) {
            state.copy(secretSeed = generateNonZeroSeed())
        } else {
            state
        }
        writeLocked(context, safeState)
    }

    fun setAutoUpdateWindowEnabled(context: Context, enabled: Boolean): PlayUpdateWindowState =
        synchronized(ioLock) {
            val current = readOrCreate(context)
            val updated = current.copy(
                autoUpdateWindowEnabled = enabled,
                windowActiveUntilEpochMs = if (enabled) current.windowActiveUntilEpochMs else 0L
            )
            writeLocked(context, updated)
            updated
        }

    fun clearActiveWindow(context: Context): PlayUpdateWindowState = synchronized(ioLock) {
        val current = readOrCreate(context)
        if (current.windowActiveUntilEpochMs == 0L) return current
        val updated = current.copy(windowActiveUntilEpochMs = 0L)
        writeLocked(context, updated)
        updated
    }

    private fun readRaw(context: Context): PlayUpdateWindowState? {
        val file = atomicFile(context)
        if (!file.baseFile.exists()) return null
        return runCatching {
            val lines = String(file.readFully(), Charsets.UTF_8).lineSequence()
            val map = HashMap<String, String>()
            for (line in lines) {
                val idx = line.indexOf('=')
                if (idx > 0) {
                    map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                }
            }
            PlayUpdateWindowState(
                secretSeed = map[KEY_SEED]?.toLongOrNull() ?: 0L,
                completedIsoWeekKey = map[KEY_COMPLETED_WEEK].orEmpty(),
                retryCount = map[KEY_RETRY_COUNT]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                windowActiveUntilEpochMs = map[KEY_WINDOW_UNTIL]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                autoUpdateWindowEnabled = map[KEY_AUTO_ENABLED]?.toBooleanStrictOrNull() ?: true
            )
        }.onFailure {
            Log.w(TAG, "PlayUpdateWindowStore read failed; regenerating state")
        }.getOrNull()
    }

    private fun writeLocked(context: Context, state: PlayUpdateWindowState) {
        val payload = buildString {
            append(KEY_SEED).append('=').append(state.secretSeed).append('\n')
            append(KEY_COMPLETED_WEEK).append('=').append(state.completedIsoWeekKey).append('\n')
            append(KEY_RETRY_COUNT).append('=').append(state.retryCount.coerceAtLeast(0)).append('\n')
            append(KEY_WINDOW_UNTIL).append('=').append(state.windowActiveUntilEpochMs.coerceAtLeast(0L)).append('\n')
            append(KEY_AUTO_ENABLED).append('=').append(state.autoUpdateWindowEnabled).append('\n')
        }
        val file = atomicFile(context)
        val out = file.startWrite()
        try {
            out.write(payload.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (t: Throwable) {
            file.failWrite(out)
            Log.e(TAG, "PlayUpdateWindowStore atomic write failed", t)
            throw t
        }
    }

    private fun generateNonZeroSeed(): Long {
        val rng = SecureRandom()
        var seed = rng.nextLong()
        while (seed == 0L) {
            seed = rng.nextLong()
        }
        return seed
    }
}
