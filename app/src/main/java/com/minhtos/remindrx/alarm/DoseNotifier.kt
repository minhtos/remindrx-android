package com.minhtos.remindrx.alarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.minhtos.remindrx.MainActivity
import com.minhtos.remindrx.R
import com.minhtos.remindrx.domain.Directions
import com.minhtos.remindrx.domain.MedicationInfo
import com.minhtos.remindrx.domain.Summary

/** Posts and clears dose notifications (Take / Snooze / Skip). */
class DoseNotifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /** False when the user denied POST_NOTIFICATIONS (API 33+) or switched notifications off. */
    fun canPost(): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && manager.areNotificationsEnabled()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_doses), NotificationManager.IMPORTANCE_HIGH)
            .apply { description = context.getString(R.string.channel_doses_description) }
        manager.createNotificationChannel(channel)
    }

    private fun tag(requestId: Long) = "request-$requestId"

    private fun notificationId(doseAt: Long): Int = doseAt.hashCode()

    private fun action(kind: String, requestId: Long, doseAt: Long): PendingIntent {
        val intent = Intent(context, DoseActionReceiver::class.java)
            .setAction(kind)
            .setData(Uri.parse("remindrx://action/$kind/$requestId/$doseAt"))
            .putExtra(AlarmController.EXTRA_REQUEST_ID, requestId)
            .putExtra(AlarmController.EXTRA_DOSE_AT, doseAt)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun post(requestId: Long, doseAt: Long, med: MedicationInfo, directions: Directions) {
        if (!canPost()) return
        ensureChannel()
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(context.getString(R.string.notification_title))
            .setContentText(Summary.notificationText(med, directions))
            .setStyle(NotificationCompat.BigTextStyle().bigText(Summary.notificationText(med, directions)))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(false)
            .addAction(0, context.getString(R.string.action_take), action(ACTION_TAKE, requestId, doseAt))
            .addAction(0, context.getString(R.string.action_snooze), action(ACTION_SNOOZE, requestId, doseAt))
            .addAction(0, context.getString(R.string.action_skip), action(ACTION_SKIP, requestId, doseAt))
            .build()
        try {
            manager.notify(tag(requestId), notificationId(doseAt), notification)
        } catch (_: SecurityException) {
            // Permission revoked after canPost(); the Today banner explains it.
        }
    }

    fun cancel(requestId: Long, doseAt: Long) = manager.cancel(tag(requestId), notificationId(doseAt))

    /** Clear every delivered notification of a deleted request. */
    fun cancelAll(requestId: Long) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.activeNotifications.filter { it.tag == tag(requestId) }.forEach { nm.cancel(it.tag, it.id) }
    }

    companion object {
        const val CHANNEL_ID = "doses"
        const val ACTION_TAKE = "com.minhtos.remindrx.action.TAKE"
        const val ACTION_SNOOZE = "com.minhtos.remindrx.action.SNOOZE"
        const val ACTION_SKIP = "com.minhtos.remindrx.action.SKIP"
    }
}
