package com.tcltv.sahne.airplay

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

/** Keeps the AirPlay receiver running while Matinee is not in front, so phones can still find the TV. */
class AirPlayService : Service() {

    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.airplay_channel), NotificationManager.IMPORTANCE_MIN),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(getString(R.string.airplay_notification_title))
            .setContentText(getString(R.string.airplay_notification_text))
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
        AirPlayReceiver.get(this).start(intent?.getStringExtra(EXTRA_NAME) ?: DEFAULT_NAME)
        // Not restarted by Android after the process is killed: that restart happens in the background, where Android
        // 12+ no longer lets it run in the foreground. Matinee starts it again when its home screen opens.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AirPlayReceiver.get(this).stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** Set when Android refused to run the service in the foreground, so the home screen can start it again. */
        @Volatile
        var refused = false
            private set

        private const val TAG = "AirPlayService"
        private const val CHANNEL = "airplay"
        private const val NOTIFICATION_ID = 7
        private const val EXTRA_NAME = "name"
        private const val DEFAULT_NAME = "Matinee"

        /**
         * The name phones list this TV under: the TV's own device name, so two TVs in one home can be told apart, with
         * Matinee after it so it isn't confused with a receiver built into the TV. DNS-SD names stop at 63 bytes.
         */
        fun receiverName(context: Context): String {
            val device = (
                runCatching { android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull()
                    ?.let(::safeName)?.takeIf { it.isNotEmpty() }
                    ?: safeName(Build.MODEL).takeIf { it.isNotEmpty() }
                ) ?: return DEFAULT_NAME
            var name = "$device ($DEFAULT_NAME)"
            while (name.toByteArray(Charsets.UTF_8).size > 63 && name.length > DEFAULT_NAME.length + 4) {
                name = name.substring(0, name.length - DEFAULT_NAME.length - 4).trimEnd() + " ($DEFAULT_NAME)"
            }
            return name
        }

        /**
         * Keeps letters, digits, spaces and a few plain marks. Makers put slashes and dots in model names
         * ("55PUS7304/62"); the name doubles as a DNS-SD instance name, where such characters are escaped differently
         * by different mDNS stacks, and an iPhone may then never list the TV.
         */
        private fun safeName(raw: String): String =
            raw.map { c -> if (c.isLetterOrDigit() || c == ' ' || c == '-' || c == '(' || c == ')') c else '-' }
                .joinToString("")
                .replace(Regex("-{2,}"), "-")
                .trim(' ', '-')

        fun setRunning(context: Context, running: Boolean, name: String) {
            val intent = Intent(context, AirPlayService::class.java).putExtra(EXTRA_NAME, name)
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
