package com.ouor.resetup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent

/** Does nothing itself. While it runs, Android neither freezes nor kills the app in the background. */
class WorkService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("work", "진행 중인 작업", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_fg).setContentTitle("작업 중").setContentIntent(open).setOngoing(true).build()
        // Refused when the user has already left the app; the work then goes on without the protection.
        runCatching { startForeground(1, notification) }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    companion object {
        /** Plain startService: with startForegroundService, work that ends at once would crash the app. */
        fun set(context: Context, on: Boolean) {
            val intent = Intent(context, WorkService::class.java)
            runCatching { if (on) context.startService(intent) else context.stopService(intent) }
        }
    }
}
