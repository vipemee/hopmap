package io.github.vipemee.hopmap.location

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * BF1: the single place that switches recording on or off. It stores the flag and the time it
 * was switched off (for the map banner), writes the stop/start with its cause to the diagnostic
 * log and the event log, and (BF1-4, setting-driven, off by default) schedules a reminder.
 * Call from a background thread (SecureStore does Keystore disk I/O).
 */
object RecordingControl {
    private const val TAG = "RecordingControl"
    private const val CHANNEL = "recording_reminder"
    private const val NOTIF_ID = 4711
    private const val LIMITED_ID = 4712

    fun setActive(context: Context, active: Boolean, cause: String, nowMs: Long = System.currentTimeMillis()) {
        val was = SecureStore.loadSharingActive(context)
        SecureStore.saveSharingActive(context, active)
        SecureStore.saveRecordingOffSince(context, if (active) 0L else nowMs)
        val type = if (active) "recording_on" else "recording_off"
        SecureStore.logEvent(context, type, cause)
        LogFile.log(TAG, "$type cause=$cause (was ${if (was) "on" else "off"})")
        if (active) cancelReminder(context) else { scheduleReminder(context, nowMs); cancelLimited(context) }
    }

    private fun alarmIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 4711, Intent(context, RecordingReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun scheduleReminder(context: Context, nowMs: Long) {
        val hours = SecureStore.loadRecordingReminderHours(context)
        if (hours <= 0) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.set(AlarmManager.RTC, nowMs + RecordingPolicy.reminderDelayMs(hours), alarmIntent(context))
    }

    fun cancelReminder(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarmIntent(context))
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }

    /** R1: Android refused every start of the recording service: said once, taken back when the service runs again. */
    internal fun postLimited(context: Context) =
        post(context, LIMITED_ID, context.getString(R.string.recording_limited_title), context.getString(R.string.recording_limited_text))

    internal fun cancelLimited(context: Context) =
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(LIMITED_ID)

    internal fun postReminder(context: Context) =
        post(context, NOTIF_ID, context.getString(R.string.recording_reminder_title), context.getString(R.string.recording_reminder_text))

    private fun post(context: Context, id: Int, title: String, text: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.recording_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, io.github.vipemee.hopmap.ui.MapActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}

/** BF1-4: fires after N hours of recording off (N is a setting, 0 = never scheduled). */
class RecordingReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        LogFile.init(context)
        val pending = goAsync()
        Thread {
            try {
                val now = System.currentTimeMillis()
                val active = SecureStore.loadSharingActive(context)
                if (RecordingPolicy.reminderDue(active, SecureStore.loadRecordingOffSince(context), now, SecureStore.loadRecordingReminderHours(context))) {
                    RecordingControl.postReminder(context)
                    LogFile.log("RecordingControl", "reminder posted (recording still off)")
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
