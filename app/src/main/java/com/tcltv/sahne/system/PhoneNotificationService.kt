package com.tcltv.sahne.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.tcltv.sahne.R

/** Keeps the ntfy stream open while another app is in front, which is when messages matter most. */
class PhoneNotificationService : Service() {

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.phone_notifications), NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(getString(R.string.phone_notifications))
            .setContentText(getString(R.string.phone_notifications_running))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        PhoneNotifications.get(this).start()
        return START_STICKY
    }

    override fun onDestroy() {
        PhoneNotifications.get(this).stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "phone_notifications"
        private const val NOTIFICATION_ID = 8

        fun setRunning(context: Context, running: Boolean) {
            val intent = Intent(context, PhoneNotificationService::class.java)
            if (running) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
        }
    }
}
