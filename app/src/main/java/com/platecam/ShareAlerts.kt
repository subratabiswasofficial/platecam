package com.platecam

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat

/** Tells the user, with sound, that the video stopped without them turning it off. */
object ShareAlerts {
    private const val CHANNEL = "share_alerts"
    private const val ID = 43

    /** PlateCam itself is gone. "Start again" works from the notification: a tap there lets Android reopen the camera. */
    fun stopped(ctx: Context, why: String = "The phone closed PlateCam.") = show(
        ctx, if (PlateCam.share.value.enabled) "Sharing to Workbench stopped" else "PlateCam stopped",
        "$why Tap to start it again.", restart = true,
    )

    fun show(ctx: Context, title: String, text: String, restart: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Video stopped", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alerts you when nobody can watch any more"
            }
        )
        nm.notify(
            ID,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_cam)
                .setColor(0xFFF26100.toInt())
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setContentIntent(
                    PendingIntent.getActivity(
                        ctx, 2, Intent(ctx, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                .apply {
                    if (restart) addAction(
                        0, "Start again",
                        PendingIntent.getForegroundService(
                            ctx, 3, Intent(ctx, StreamService::class.java),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                    )
                }
                .build()
        )
    }

    fun clear(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID)
}

/**
 * An alarm that a living service keeps pushing back. It only ever goes off when the phone has
 * closed PlateCam, and then the user hears about it within ten minutes instead of after the print.
 */
object Watchdog {
    const val ACTION = "com.platecam.CHECK"
    private const val DELAY_MS = 4 * 60_000L

    private fun intent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 4, Intent(ctx, RestartReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun arm(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)
        .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + DELAY_MS, intent(ctx))

    fun cancel(ctx: Context) = ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx))
}

/** Android doesn't let an app reopen the camera by itself after a reboot, update or kill, so ask the user to. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!PlateCam.on.value || StreamService.instance != null) return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> ShareAlerts.stopped(ctx, "The phone restarted.")
            Intent.ACTION_MY_PACKAGE_REPLACED -> ShareAlerts.stopped(ctx, "PlateCam was updated.")
            Watchdog.ACTION -> ShareAlerts.stopped(ctx)
        }
    }
}
