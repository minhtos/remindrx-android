package com.minhtos.remindrx.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.minhtos.remindrx.RemindRxApp
import com.minhtos.remindrx.domain.DoseStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Runs [block] off the main thread while keeping the broadcast alive. */
private fun BroadcastReceiver.async(block: suspend () -> Unit) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            block()
        } finally {
            pending.finish()
        }
    }
}

/** An alarm fired: post the dose notification and schedule the successor (self-perpetuating chain). */
class DoseAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getLongExtra(AlarmController.EXTRA_REQUEST_ID, -1)
        val doseAt = intent.getLongExtra(AlarmController.EXTRA_DOSE_AT, -1)
        // data is remindrx://alarm/<request>/<dose>/<trigger>
        val trigger = intent.data?.lastPathSegment?.toLongOrNull() ?: doseAt
        if (requestId < 0 || doseAt < 0) return
        val service = (context.applicationContext as RemindRxApp).graph.service
        async { service.onAlarm(requestId, doseAt, trigger) }
    }
}

/** Take / Snooze / Skip tapped on a notification. Works without opening the app. */
class DoseActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getLongExtra(AlarmController.EXTRA_REQUEST_ID, -1)
        val doseAt = intent.getLongExtra(AlarmController.EXTRA_DOSE_AT, -1)
        if (requestId < 0 || doseAt < 0) return
        val status = when (intent.action) {
            DoseNotifier.ACTION_TAKE -> DoseStatus.TAKEN
            DoseNotifier.ACTION_SNOOZE -> DoseStatus.SNOOZED
            DoseNotifier.ACTION_SKIP -> DoseStatus.SKIPPED
            else -> return
        }
        val service = (context.applicationContext as RemindRxApp).graph.service
        async { service.recordDose(requestId, doseAt, status) }
    }
}

/**
 * Boot, app update, clock or time-zone change, or exact-alarm permission change: alarms are gone or wrong,
 * so rebuild every active request's window.
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val handled = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
        if (intent.action !in handled) return
        val alarms = (context.applicationContext as RemindRxApp).graph.alarms
        async { alarms.rebuildAll() }
    }
}
