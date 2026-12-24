package com.focuslock.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class ScheduleAlarmReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "FocusLockSchedule"
        private const val ALARM_WORK_TIMEOUT_MS = 7_000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                withTimeout(ALARM_WORK_TIMEOUT_MS) {
                    ScheduleManager.reconcileAndScheduleNext(appContext, "alarm")
                }
            } catch (e: Exception) {
                Log.e(TAG, "ScheduleAlarmReceiver failed for action=${intent.action}", e)
            } finally {
                pendingResult.finish()
                scope.cancel()
            }
        }
    }
}
