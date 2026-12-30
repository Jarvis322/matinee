package com.tcltv.sahne.system

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Turns the Home button service back on when it stopped, so the remote's Home button keeps working while Matinee itself
 * isn't opened. Only scheduled once Automatic ADB is set up; without it Matinee can do nothing about a stopped service
 * but tell the user next time it is opened.
 *
 * A switched-off service shows in the accessibility setting, so one job waits for that setting to change and runs at
 * once. A service that stopped while still switched on changes no setting; a periodic job checks for that, rarely: on
 * TCL TVs every periodic job's wake-up stalls the system for about two seconds, freezing the remote (issue #11).
 */
class HomeKeyWatchdog : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            HomeKeyGuard(this@HomeKeyWatchdog).repairIfNeeded()
            jobFinished(params, false)
            // A content-triggered job runs once, so it is scheduled again for the next change. While it runs it still
            // counts as pending, hence the forced schedule after it has finished.
            scheduleSettingWatch(this@HomeKeyWatchdog, replace = params.jobId == SETTING_JOB_ID)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PERIODIC_JOB_ID = 4_101
        private const val SETTING_JOB_ID = 4_102
        private const val PERIOD_MS = 3 * 60 * 60_000L

        /** Idempotent; the periodic job is persisted, so it survives restarts until Matinee is uninstalled. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            // Versions up to 1.6.30 persisted the same job every 15 minutes; scheduling the id again replaces it.
            if (scheduler.getPendingJob(PERIODIC_JOB_ID)?.intervalMillis != PERIOD_MS) {
                scheduler.schedule(
                    JobInfo.Builder(PERIODIC_JOB_ID, ComponentName(context, HomeKeyWatchdog::class.java))
                        .setPeriodic(PERIOD_MS)
                        .setPersisted(true)
                        .build(),
                )
            }
            scheduleSettingWatch(context)
        }

        /** Not persisted, since Android doesn't allow that for content triggers; the periodic job and Matinee renew it. */
        private fun scheduleSettingWatch(context: Context, replace: Boolean = false) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!replace && scheduler.getPendingJob(SETTING_JOB_ID) != null) return
            val setting = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            scheduler.schedule(
                JobInfo.Builder(SETTING_JOB_ID, ComponentName(context, HomeKeyWatchdog::class.java))
                    .addTriggerContentUri(JobInfo.TriggerContentUri(setting, 0))
                    .build(),
            )
        }
    }
}
