package com.tcltv.sahne.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Puts the TV to sleep after a chosen number of minutes, whatever is on screen by then. A minute before, a small
 * window offers to keep watching. The timer is kept in an alarm, so it fires even if the launcher's process was
 * reclaimed while an app played; turning the TV off takes Automatic ADB, since no ordinary app may do it.
 */
class SleepTimer private constructor(context: Context) {

    /** [endsAt] is a wall-clock time; [minutes] is the choice that set it, for the menu to step on from. */
    data class Running(val endsAt: Long, val minutes: Int)

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE)
    private val alarms = appContext.getSystemService(AlarmManager::class.java)
    private val adb = LocalAdb(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _running = MutableStateFlow(saved())
    val running: StateFlow<Running?> = _running.asStateFlow()

    init {
        // Alarms don't survive a restart of the TV; a timer still due is set again when Matinee starts.
        _running.value?.let { schedule(it.endsAt) } ?: clearSaved()
    }

    fun canTurnOff(): Boolean = adb.isSetUp()

    /**
     * Starts or restarts the timer from now; false, with nothing set, when the TV won't take adb from Matinee, since
     * the timer could then never turn it off. Blocks on adb, so it is called off the main thread.
     */
    fun start(minutes: Int): Boolean {
        if (!adb.isAllowed()) return false
        allowExactAlarms()
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        prefs.edit().putLong(KEY_ENDS_AT, endsAt).putInt(KEY_MINUTES, minutes).apply()
        _running.value = Running(endsAt, minutes)
        schedule(endsAt)
        return true
    }

    /** Another [EXTEND_MINUTES] from now, for the warning window, which closes before adb answers. */
    fun extend() {
        scope.launch { start(EXTEND_MINUTES) }
    }

    fun cancel() {
        alarms.cancel(alarm(ACTION_WARN, 0L))
        alarms.cancel(alarm(ACTION_SLEEP, 0L))
        clearSaved()
        _running.value = null
    }

    private fun schedule(endsAt: Long) {
        val warnAt = endsAt - WARNING_MS
        if (warnAt > System.currentTimeMillis()) setAlarm(warnAt, alarm(ACTION_WARN, endsAt)) else alarms.cancel(alarm(ACTION_WARN, 0L))
        setAlarm(endsAt, alarm(ACTION_SLEEP, endsAt))
    }

    private fun setAlarm(at: Long, operation: PendingIntent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        } else {
            // Without exact alarms Android may run this one some minutes late, which beats not at all.
            alarms.setWindow(AlarmManager.RTC_WAKEUP, at, INEXACT_WINDOW_MS, operation)
        }
    }

    /** Exact alarms are off by default for new apps on Android 14; with Automatic ADB Matinee turns them on itself. */
    private fun allowExactAlarms() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms() || !adb.isSetUp()) return
        adb.runQuietly("appops set ${appContext.packageName} SCHEDULE_EXACT_ALARM allow")
    }

    /** The extra carries the end time each alarm was set for, so an alarm left from an older timer does nothing. */
    private fun alarm(action: String, endsAt: Long): PendingIntent = PendingIntent.getBroadcast(
        appContext,
        action.hashCode(),
        Intent(appContext, SleepTimerReceiver::class.java).setAction(action).putExtra(EXTRA_ENDS_AT, endsAt),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun saved(): Running? {
        val endsAt = prefs.getLong(KEY_ENDS_AT, 0L)
        return if (endsAt > System.currentTimeMillis()) Running(endsAt, prefs.getInt(KEY_MINUTES, 0)) else null
    }

    private fun clearSaved() {
        prefs.edit().remove(KEY_ENDS_AT).remove(KEY_MINUTES).apply()
    }

    internal fun onAlarm(action: String, endsAt: Long) {
        val current = _running.value ?: return
        if (current.endsAt != endsAt) return
        // Already off (the user turned it off, or it slept on its own): nothing to warn about or to send.
        val awake = appContext.getSystemService(PowerManager::class.java).isInteractive
        when (action) {
            ACTION_WARN -> if (awake) {
                val warning = ComponentName(appContext, SleepWarningActivity::class.java).flattenToString()
                // Started through adb: Android keeps apps in the background from opening windows over other apps.
                adb.runQuietly("am start -n $warning")
            }
            ACTION_SLEEP -> {
                cancel()
                // The power key, sent only while the TV is on, takes the TV's own way into standby. The sleep key
                // doesn't: with "screensaver on sleep" set, as TCL ships it, the TV starts the screensaver and wakes.
                if (awake && !adb.runQuietly("input keyevent ${KeyEvent.KEYCODE_POWER}")) {
                    Log.w(TAG, "Couldn't put the TV to sleep")
                }
            }
        }
    }

    companion object {
        /** The steps the menu offers, in order; choosing past the last one turns the timer off. */
        val CHOICES = listOf(15, 30, 45, 60, 90, 120)
        const val EXTEND_MINUTES = 30
        const val WARNING_MS = 60_000L
        private const val TAG = "SleepTimer"
        private const val INEXACT_WINDOW_MS = 60_000L
        private const val KEY_ENDS_AT = "ends_at"
        private const val KEY_MINUTES = "minutes"
        private const val ACTION_WARN = "com.tcltv.sahne.SLEEP_TIMER_WARN"
        private const val ACTION_SLEEP = "com.tcltv.sahne.SLEEP_TIMER_SLEEP"
        internal const val EXTRA_ENDS_AT = "ends_at"

        @Volatile
        private var instance: SleepTimer? = null

        fun get(context: Context): SleepTimer =
            instance ?: synchronized(this) { instance ?: SleepTimer(context).also { instance = it } }
    }
}

/** Receives the timer's alarms in Matinee's process; adb may take a few seconds, so the work leaves the main thread. */
class SleepTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val endsAt = intent.getLongExtra(SleepTimer.EXTRA_ENDS_AT, 0L)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SleepTimer.get(context).onAlarm(action, endsAt)
            } finally {
                pending.finish()
            }
        }
    }
}
