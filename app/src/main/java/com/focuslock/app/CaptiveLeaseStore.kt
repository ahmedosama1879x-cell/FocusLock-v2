package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.util.AtomicFile
import java.io.File

/**
 * Crash-safe Device Protected Storage (`AtomicFile`) persistence and idempotent `AlarmManager`
 * re-lock scheduling for M20 timed passes (5m Captive Portal lease & 15m Play Store Update Window).
 */
object CaptiveLeaseStore {
    private const val TAG = "FocusLockContentShield"
    private const val CAPTIVE_FILE = "m20_captive_lease.bin"
    private const val PLAY_FILE = "m20_play_update_window.bin"
    private const val REQUEST_CODE_PASS_EXPIRE = 4107
    private const val ALARM_BUFFER_MS = 500L

    private fun atomicFile(c: Context, name: String): AtomicFile = AtomicFile(
        File(c.applicationContext.createDeviceProtectedStorageContext().filesDir, name)
    )

    private fun readLong(c: Context, name: String): Long =
        runCatching { String(atomicFile(c, name).readFully(), Charsets.UTF_8).trim().toLong() }.getOrDefault(0L)

    private fun writeLong(c: Context, name: String, value: Long) {
        val f = atomicFile(c, name)
        val out = f.startWrite()
        try {
            out.write(value.toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (t: Throwable) {
            f.failWrite(out)
            throw t
        }
    }

    /** Captive Portal lease expiry (epoch ms), or 0 when absent/corrupt. */
    fun read(c: Context): Long = readLong(c, CAPTIVE_FILE)

    fun write(c: Context, untilMs: Long) = writeLong(c, CAPTIVE_FILE, untilMs)

    /** Play Store 15m Update Window expiry (epoch ms), or 0 when absent/corrupt. */
    fun readPlayWindow(c: Context): Long = readLong(c, PLAY_FILE)

    fun writePlayWindow(c: Context, untilMs: Long) = writeLong(c, PLAY_FILE, untilMs)

    /** Schedules a single idempotent AlarmManager re-lock for the earliest active M20 pass, or cancels if none. */
    fun syncRelockAlarm(c: Context, nextExpiryEpochMs: Long) {
        val app = c.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE_PASS_EXPIRE,
            Intent(app, ScheduleAlarmReceiver::class.java).setAction(ContentShieldManager.ACTION_CONTENT_SHIELD_PASS_EXPIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        if (nextExpiryEpochMs <= 0L) return
        val delayMs = (nextExpiryEpochMs - System.currentTimeMillis()).coerceAtLeast(0L) + ALARM_BUFFER_MS
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMs
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact && runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
            }.isSuccess) {
            Log.i(TAG, "Scheduled exact M20 pass re-lock alarm in ${delayMs}ms")
            return
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
            Log.i(TAG, "Scheduled inexact M20 pass re-lock alarm in ${delayMs}ms")
        }.onFailure { Log.w(TAG, "Failed scheduling M20 pass re-lock alarm", it) }
    }
}
