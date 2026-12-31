package com.focuslock.app

import android.content.Context
import androidx.core.util.AtomicFile
import java.io.File

/** Crash-safe 5-minute "Network Login / Captive Portal" lease, persisted in Device Protected Storage via [AtomicFile]. */
object CaptiveLeaseStore {
    private const val FILE_NAME = "m20_captive_lease.bin"

    private fun file(c: Context): AtomicFile = AtomicFile(
        File(c.applicationContext.createDeviceProtectedStorageContext().filesDir, FILE_NAME)
    )

    /** Lease expiry (epoch ms), or 0 when absent/corrupt. */
    fun read(c: Context): Long = runCatching { String(file(c).readFully(), Charsets.UTF_8).trim().toLong() }.getOrDefault(0L)

    fun write(c: Context, untilMs: Long) {
        val f = file(c)
        val out = f.startWrite()
        try {
            out.write(untilMs.toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (t: Throwable) {
            f.failWrite(out)
            throw t
        }
    }
}
