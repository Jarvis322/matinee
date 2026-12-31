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
import android.util.Log
import androidx.core.content.ContextCompat
import com.tcltv.sahne.R

/** Keeps the ntfy stream open while another app is in front, which is when messages matter most. */
class PhoneNotificationService : Service() {

    private var foreground = false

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
        foreground = try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            refused = false
            true
        } catch (e: IllegalStateException) {
            // Android 12+ refuses a foreground service started while Matinee is in the background; Matinee starts it
            // again the next time its home screen opens.
            Log.w(TAG, "not allowed to run in the foreground now: ${e.message}")
            refused = true
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground) {
            stopSelf()
            return START_NOT_STICKY
        }
        PhoneNotifications.get(this).start()
        // Not restarted by Android after the process is killed: that restart happens in the background, where Android
        // 12+ no longer lets it run in the foreground. Matinee starts it again when its home screen opens.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        PhoneNotifications.get(this).stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** Set when Android refused to run the service in the foreground, so the home screen can start it again. */
        @Volatile
        var refused = false
            private set

        private const val TAG = "PhoneNotificationService"
        private const val CHANNEL = "phone_notifications"
        private const val NOTIFICATION_ID = 8

        fun setRunning(context: Context, running: Boolean) {
            val intent = Intent(context, PhoneNotificationService::class.java)
            if (!running) {
                context.stopService(intent)
                return
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "not allowed to start now: ${e.message}")
                refused = true
            }
        }
    }
}
