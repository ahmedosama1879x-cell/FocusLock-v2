package com.focuslock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.util.AtomicFile
import com.focuslock.app.domain.shield.SiteQuickBlockMath
import java.io.File

/**
 * Crash-safe Device Protected Storage (`AtomicFile`) store and next-expiry `AlarmManager`
 * scheduler for Temporary Website Blocks (`Site QuickBlock`).
 */
object SiteQuickBlockStore {
    private const val TAG = "FocusLockSiteQuickBlock"
    private const val FILE_NAME = "m20_site_quickblock.dat"
    private const val REQUEST_CODE_EXPIRE = 4115
    private const val ALARM_BUFFER_MS = 500L

    const val ACTION_SITE_QUICKBLOCK_EXPIRE = "com.focuslock.app.action.SITE_QUICKBLOCK_EXPIRE"

    private val ioLock = Any()

    private fun atomicFile(context: Context): AtomicFile = AtomicFile(
        File(context.applicationContext.createDeviceProtectedStorageContext().filesDir, FILE_NAME)
    )

    fun readActive(context: Context, nowMs: Long = System.currentTimeMillis()): Map<String, Long> =
        synchronized(ioLock) {
            val raw = readRawLocked(context)
            val active = SiteQuickBlockMath.pruneExpired(raw, nowMs)
            if (active.size != raw.size) {
                writeLocked(context, active)
                syncNextExpiryAlarm(context, active, nowMs)
            }
            active
        }

    fun addOrExtend(
        context: Context,
        rawInput: String,
        addedDurationMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): SiteQuickBlockMath.UpdateResult = synchronized(ioLock) {
        val current = readRawLocked(context)
        val result = SiteQuickBlockMath.addOrExtend(current, rawInput, addedDurationMs, nowMs)
        if (!result.success) return result
        writeLocked(context, result.updatedEntries)
        syncNextExpiryAlarm(context, result.updatedEntries, nowMs)
        result
    }

    /** Prunes any expired entries and always refreshes the next-expiry alarm. Returns true if any expired. */
    fun pruneExpiredAndSyncAlarm(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(ioLock) {
        val raw = readRawLocked(context)
        val active = SiteQuickBlockMath.pruneExpired(raw, nowMs)
        val pruned = active.size != raw.size
        if (pruned) {
            writeLocked(context, active)
        }
        syncNextExpiryAlarm(context, active, nowMs)
        pruned
    }

    fun clearAll(context: Context) = synchronized(ioLock) {
        writeLocked(context, emptyMap())
        syncNextExpiryAlarm(context, emptyMap())
    }

    fun syncNextExpiryAlarm(
        context: Context,
        entries: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE_EXPIRE,
            Intent(app, ScheduleAlarmReceiver::class.java).setAction(ACTION_SITE_QUICKBLOCK_EXPIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        val nextExpiry = SiteQuickBlockMath.nextExpiryEpochMs(entries, nowMs) ?: return
        val delayMs = (nextExpiry - nowMs).coerceAtLeast(0L) + ALARM_BUFFER_MS
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMs
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact && runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
            }.isSuccess
        ) {
            Log.i(TAG, "Scheduled exact Site QuickBlock expiry alarm in ${delayMs}ms")
            return
        }
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
            Log.i(TAG, "Scheduled inexact Site QuickBlock expiry alarm in ${delayMs}ms")
        }.onFailure { Log.w(TAG, "Failed scheduling Site QuickBlock expiry alarm", it) }
    }

    private fun readRawLocked(context: Context): Map<String, Long> {
        val file = atomicFile(context)
        if (!file.baseFile.exists()) return emptyMap()
        return runCatching {
            SiteQuickBlockMath.decode(String(file.readFully(), Charsets.UTF_8))
        }.onFailure {
            Log.w(TAG, "SiteQuickBlockStore read failed; treating as empty", it)
        }.getOrDefault(emptyMap())
    }

    private fun writeLocked(context: Context, entries: Map<String, Long>) {
        val payload = SiteQuickBlockMath.encode(entries)
        val file = atomicFile(context)
        val out = file.startWrite()
        try {
            out.write(payload.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (t: Throwable) {
            file.failWrite(out)
            Log.e(TAG, "SiteQuickBlockStore atomic write failed", t)
            throw t
        }
    }
}
