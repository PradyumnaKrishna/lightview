// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Handler
import android.os.Looper
import `in`.onpy.lightview.engine.android.platform.EngineLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * A job's work as a coroutine. Android keeps one service instance for every start of its jobs, and
 * scheduling a job again while it runs stops the old start, so each start is its own coroutine and an
 * old one ending never touches the new one's. Every exit the system did not stop calls `jobFinished`: a
 * job left unfinished holds its notification and its ID until the system times it out.
 */
abstract class EngineJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Only starts the system has not stopped: onStopJob takes its own out.
    private val running = ConcurrentHashMap<Int, Job>()

    /** On the main thread, before [run]. */
    protected open fun starting(params: JobParameters) = Unit

    /** True asks the system to run the job again after its backoff, as a failure does. */
    protected abstract suspend fun run(params: JobParameters): Boolean

    /** Once for each start, whether it finished or was stopped, while the system still holds the job. */
    protected open fun ending(params: JobParameters) = Unit

    /** On the main thread once the system let the start go, so its ID may be scheduled again. */
    protected open fun released(params: JobParameters, stopped: Boolean) = Unit

    private val main = Handler(Looper.getMainLooper())

    /** On the main thread, before the start is cancelled; returns whether the system runs the job again. */
    protected open fun stopped(params: JobParameters): Boolean = true

    final override fun onStartJob(params: JobParameters): Boolean {
        starting(params)
        lateinit var job: Job
        // Started once recorded, so its own finally always finds itself in [running].
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                var again = true
                try {
                    again = run(params)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    EngineLog.error("${this@EngineJobService.javaClass.simpleName} failed", e)
                } finally {
                    if (running.remove(params.jobId, job)) {
                        ending(params)
                        jobFinished(params, again)
                        // jobFinished only posts to the main thread: this runs right after what it posted.
                        main.post { released(params, stopped = false) }
                    }
                }
            }
        running[params.jobId] = job
        job.start()
        return true
    }

    final override fun onStopJob(params: JobParameters): Boolean {
        // None when the start already finished.
        val job = running.remove(params.jobId) ?: return true
        val again = stopped(params)
        job.cancel()
        ending(params)
        // The system hears of the stop as this returns.
        main.post { released(params, stopped = true) }
        return again
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
