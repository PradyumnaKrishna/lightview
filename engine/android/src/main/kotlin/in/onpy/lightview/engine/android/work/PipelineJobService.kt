// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import `in`.onpy.lightview.engine.android.EngineLog
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * A JobScheduler job that runs the pipeline in the background for up to [pass], taking its
 * [turn]; with [foreground], it shows its notification as the job's (Android 14+). A failure
 * that may pass asks the system to reschedule it.
 *
 * Android keeps one service instance for every start of the job, and scheduling the job
 * again while it runs stops the old start and begins a new one. Each start keeps its own
 * state ([Execution]), so the old one ending never touches the new one's.
 */
abstract class PipelineJobService(
    private val trigger: RunTrigger,
    private val foreground: Boolean,
    private val pass: Duration,
    private val turn: Pipeline.Turn,
    private val systemJob: Boolean,
) : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The start the system has not stopped: only it calls [jobFinished]. */
    private val current = AtomicReference<Execution?>()

    private class Execution(val notification: WorkNotification) {
        lateinit var job: Job
        val run = AtomicReference<Reliability.Run?>()
    }

    /** Whether a start the system has not stopped runs: set as it begins, cleared as it ends or is stopped. */
    protected open fun executing(running: Boolean) {}

    /**
     * A start whose run ended in [outcome], neither failed nor stopped, is about to finish.
     * The system still holds the start, and the service may be unbound right after.
     */
    protected open suspend fun ranTo(outcome: RunOutcome) {}

    override fun onStartJob(params: JobParameters): Boolean {
        val execution = Execution(WorkNotification(this))
        val shown = execution.notification
        if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Detached at the end: the notification goes when the run's handle is dismissed.
            setNotification(params, shown.id, shown.build(), JOB_END_NOTIFICATION_POLICY_DETACH)
        }
        // Started once recorded, so its own finally always finds itself in [current].
        execution.job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Every exit the system did not stop calls jobFinished: a job left unfinished
                // holds its notification and blocks the next request until the system times it out.
                var outcome: RunOutcome? = null
                var reschedule = false
                try {
                    val engine = applicationContext.startedEngine()
                    val log = engine.reliability.begin(Reliability.Work.Pipeline, trigger, foreground)
                    execution.run.set(log)
                    outcome = engine.runInBackground(Instant.now().plus(pass), log, shown, turn, systemJob)
                    execution.run.set(null)
                    reschedule = outcome == RunOutcome.Retry
                } catch (e: CancellationException) {
                    throw e // onStopJob logged it and the system reschedules
                } catch (e: Exception) {
                    failed(execution.run.getAndSet(null), e)
                    reschedule = true
                } finally {
                    shown.dismiss()
                    execution.run.set(null)
                    if (current.compareAndSet(execution, null)) {
                        executing(false)
                        if (!reschedule && outcome != null) {
                            withContext(NonCancellable) {
                                // Nothing may escape this scope: it has no handler, and the process would end.
                                try {
                                    ranTo(outcome)
                                } catch (e: Exception) {
                                    EngineLog.error("job's next start not queued", e)
                                }
                            }
                        }
                        jobFinished(params, reschedule)
                    }
                }
            }
        current.set(execution)
        executing(true)
        execution.job.start()
        return true
    }

    // The run log is written off the main thread, where a catalog transaction holding the database
    // could otherwise stall it.
    override fun onStopJob(params: JobParameters): Boolean {
        val execution = current.getAndSet(null) ?: return true
        executing(false)
        execution.job.cancel()
        execution.notification.dismiss()
        execution.run.getAndSet(null)?.let { log ->
            val reason = Reliability.stopReason(params.stopReason)
            // Not in [scope]: onDestroy may cancel it before the write runs.
            CoroutineScope(Dispatchers.IO).launch { log.finish(Reliability.Outcome.Stopped, reason) }
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
