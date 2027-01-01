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
                    when (intent.action) {
                        QuickBlockManager.ACTION_QUICK_BLOCK_EXPIRE -> {
                            Log.i(QuickBlockManager.TAG, "ScheduleAlarmReceiver: ACTION_QUICK_BLOCK_EXPIRE fired")
                            QuickBlockManager.reconcileActiveQuickBlocks(appContext)
                        }
                        DigitalDetoxManager.ACTION_DIGITAL_DETOX_EXPIRE -> {
                            Log.i(DigitalDetoxManager.TAG, "ScheduleAlarmReceiver: ACTION_DIGITAL_DETOX_EXPIRE fired")
                            DigitalDetoxManager.reconcile(appContext)
                        }
                        DetoxScheduleReconciler.ACTION_DETOX_SCHEDULE_BOUNDARY -> {
                            Log.i(DetoxScheduleReconciler.TAG, "ScheduleAlarmReceiver: ACTION_DETOX_SCHEDULE_BOUNDARY fired")
                            DetoxScheduleReconciler.onBoundaryAlarm(appContext)
                        }
                        DarkRoomEnforcementHelper.ACTION_DARK_ROOM_SUSPEND_EXPIRE ->
                            DarkRoomEnforcementHelper.reconcileLegacyM18cSuspensions(appContext, "legacy_alarm_expire")
                        PlayStoreLockManager.ACTION_PLAY_UPDATE_WINDOW_START ->
                            PlayStoreLockManager.onUpdateWindowStartAlarm(appContext)
                        PlayStoreLockManager.ACTION_PLAY_UPDATE_WINDOW_END ->
                            PlayStoreLockManager.onUpdateWindowEndAlarm(appContext)
                        SiteQuickBlockStore.ACTION_SITE_QUICKBLOCK_EXPIRE ->
                            BrowserSearchPuzzleManager.onSiteQuickBlockExpireAlarm(appContext)
                        else ->
                            ScheduleManager.reconcileAndScheduleNext(appContext, "alarm")
                    }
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
