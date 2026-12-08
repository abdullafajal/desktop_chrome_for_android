package dev.deskbrowser.desktop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/** Keeps the browser running while the app is in the background. */
class ChromeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Engine.stop()
            sendBroadcast(Intent(ACTION_STOPPED).setPackage(packageName))
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification())
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from recents: stop everything.
        Engine.stop()
        stopSelf()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Browser running", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DesktopActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ChromeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Desktop Chrome is running")
            .setContentText("Tap to open")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Close browser", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "running"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "dev.deskbrowser.desktop.STOP"
        const val ACTION_STOPPED = "dev.deskbrowser.desktop.STOPPED"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, ChromeService::class.java))
        }
    }
}
