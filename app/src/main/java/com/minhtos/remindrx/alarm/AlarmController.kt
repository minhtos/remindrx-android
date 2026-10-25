package com.minhtos.remindrx.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.minhtos.remindrx.data.AnchorsStore
import com.minhtos.remindrx.data.AppDatabase
import com.minhtos.remindrx.data.ScheduledAlarmEntity
import com.minhtos.remindrx.data.authoredOn
import com.minhtos.remindrx.data.toDirections
import com.minhtos.remindrx.domain.DoseStatus
import com.minhtos.remindrx.domain.RequestStatus
import com.minhtos.remindrx.domain.ScheduleEngine
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Owns every AlarmManager call. Each pending alarm is mirrored in the `scheduled_alarm` table so it can be
 * cancelled exactly (even after anchors or directions changed). Exact alarms when allowed, inexact otherwise.
 */
class AlarmController(
    private val context: Context,
    private val db: AppDatabase,
    private val anchors: AnchorsStore,
) {
    private val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    /** False only on Android 12+ when the user has not allowed exact alarms. */
    fun canScheduleExact(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

    private fun pendingIntent(requestId: Long, doseAt: Long, triggerAt: Long): PendingIntent {
        val intent = Intent(context, DoseAlarmReceiver::class.java)
            .setAction(ACTION_FIRE)
            .setData(Uri.parse("remindrx://alarm/$requestId/$doseAt/$triggerAt"))
            .putExtra(EXTRA_REQUEST_ID, requestId)
            .putExtra(EXTRA_DOSE_AT, doseAt)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun arm(requestId: Long, doseAt: Long, triggerAt: Long) {
        val pi = pendingIntent(requestId, doseAt, triggerAt)
        if (canScheduleExact()) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                return
            } catch (_: SecurityException) {
                // Permission revoked between the check and the call: fall through to inexact.
            }
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    private fun disarm(a: ScheduledAlarmEntity) = am.cancel(pendingIntent(a.requestId, a.doseAtMillis, a.triggerAtMillis))

    /** Cancel every alarm for a request (edit, delete, stop). */
    suspend fun cancelRequest(requestId: Long) {
        db.alarms().forRequest(requestId).forEach(::disarm)
        db.alarms().deleteForRequest(requestId)
    }

    /** Cancel the dose's own alarm and any snooze for it (Take or Skip answered it). */
    suspend fun cancelDose(requestId: Long, doseAt: Long) {
        db.alarms().forRequest(requestId).filter { it.doseAtMillis == doseAt }.forEach {
            disarm(it)
            db.alarms().delete(it.requestId, it.doseAtMillis, it.triggerAtMillis)
        }
    }

    /** Make sure the next 7 days of doses for [requestId] are armed. Idempotent; the fire handler calls it. */
    suspend fun topUp(requestId: Long, now: Instant = Instant.now()) {
        val request = db.medications().request(requestId)?.takeIf { it.status == RequestStatus.ACTIVE } ?: return
        val from = maxOf(now, request.authoredOn)
        val doses = ScheduleEngine.rollingWindow(request.toDirections(), anchors.get(), ZoneId.systemDefault(), from)
        val armed = db.alarms().forRequest(requestId).filter { it.triggerAtMillis == it.doseAtMillis }.map { it.doseAtMillis }.toSet()
        for (dose in doses) {
            val millis = dose.toEpochMilli()
            if (millis in armed) continue
            val answered = db.doseEvents().forDose(requestId, millis)
                .any { it.status == DoseStatus.TAKEN || it.status == DoseStatus.SKIPPED }
            if (answered) continue
            db.alarms().insert(ScheduledAlarmEntity(requestId, millis, millis))
            arm(requestId, millis, millis)
        }
    }

    /** Boot, time change, permission change, app update, app start: disarm everything and re-arm from scratch. */
    suspend fun rebuildAll(now: Instant = Instant.now()) {
        val existing = db.alarms().all()
        existing.forEach(::disarm)
        db.alarms().deleteAll()
        // A snooze still in the future must survive the rebuild (it is not derivable from the directions).
        existing.filter { it.triggerAtMillis != it.doseAtMillis && it.triggerAtMillis > now.toEpochMilli() }.forEach {
            db.alarms().insert(it)
            arm(it.requestId, it.doseAtMillis, it.triggerAtMillis)
        }
        db.medications().activeRequests().forEach { topUp(it.id, now) }
    }

    /** Re-notify for a dose after [SNOOZE] (replaces any snooze already pending for it). */
    suspend fun snooze(requestId: Long, doseAt: Long, now: Instant = Instant.now()) {
        db.alarms().forRequest(requestId).filter { it.doseAtMillis == doseAt && it.triggerAtMillis != doseAt }.forEach {
            disarm(it)
            db.alarms().delete(it.requestId, it.doseAtMillis, it.triggerAtMillis)
        }
        val trigger = now.plus(SNOOZE).toEpochMilli()
        db.alarms().insert(ScheduledAlarmEntity(requestId, doseAt, trigger))
        arm(requestId, doseAt, trigger)
    }

    companion object {
        const val ACTION_FIRE = "com.minhtos.remindrx.action.FIRE"
        const val EXTRA_REQUEST_ID = "requestId"
        const val EXTRA_DOSE_AT = "doseAt"
        /** iOS parity. */
        val SNOOZE: Duration = Duration.ofMinutes(10)
    }
}
