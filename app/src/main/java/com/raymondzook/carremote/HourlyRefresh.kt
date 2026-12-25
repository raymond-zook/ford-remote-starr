package com.raymondzook.carremote

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Hourly background refresh (v3.9, Raymond: "Have the app refresh
 * only every hour"). Platform JobScheduler periodic job — same
 * guarantees the brief asked of WorkManager (unique periodic work,
 * network constraint, exponential backoff, persisted across reboot)
 * with no new dependency, so the offline vendored build stays
 * offline (androidx.work is not in local-maven).
 *
 * Once an hour: fetch fresh state for both cars (FordApi.fetchState
 * single-flight coalesces with any refresh-on-open/manual/command
 * confirmation already in flight), then redraw widgets, QS tiles,
 * Now Bar and publish to Wear. No more frequent background polling
 * — Ford account-lock risk. Refresh-on-open, manual refresh and
 * command confirmation are unchanged. Skips quietly when signed
 * out or the Settings switch is off.
 */
object HourlyRefresh {
    private const val JOB_ID = 3901
    private const val PERIOD_MS = 60 * 60 * 1000L
    private const val FLEX_MS = 15 * 60 * 1000L

    /** (Re)schedule or cancel to match the Settings switch. */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (!Store.hourlyRefresh(app)) {
            scheduler.cancel(JOB_ID)
            return
        }
        // Already pending: leave its hourly cadence untouched instead
        // of resetting the clock on every app open.
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(
            JOB_ID, ComponentName(app, HourlyRefreshService::class.java)
        )
            .setPeriodic(PERIOD_MS, FLEX_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(15 * 60 * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        try { scheduler.schedule(job) } catch (e: Exception) { /* never crash */ }
    }
}

class HourlyRefreshService : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext
        if (!Store.hourlyRefresh(app) || !Store.signedIn(app)) {
            return false // nothing to do; next period still fires
        }
        stopped = false
        Thread {
            var ok = true
            for (vehicle in Store.vehicles(app)) {
                if (stopped) break
                try {
                    FordApi.fetchState(app, vehicle)
                } catch (e: Exception) {
                    ok = false // keep cached state; backoff + next hour
                }
            }
            if (!stopped) {
                Surfaces.refresh(app, publishWear = true)
                try { Shortcuts.publish(app) } catch (e: Exception) { }
            }
            jobFinished(params, !ok)
        }.start()
        return true // work continues on the thread
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        stopped = true
        return true // reschedule with backoff
    }
}
