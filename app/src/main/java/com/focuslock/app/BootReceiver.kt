package com.focuslock.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val guarded = WatchdogPreferences.getGuardedServicesOnce(context.applicationContext)
                if (guarded.isNotEmpty()) {
                    val serviceIntent = Intent(context, AccessibilityWatchdogService::class.java)
                    ContextCompat.startForegroundService(context, serviceIntent)
                }
            } catch (e: Exception) {
                Log.e("FocusLockBoot", "Failed to start watchdog from $action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
