// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import `in`.onpy.lightview.engine.android.diagnostics.Reliability
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.processScope
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.work.LaneOutcomes
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Android keeps one service instance for every start of the job, and scheduling the job again
 * while it runs stops the old start. Each start keeps its own [Execution], so the old one ending
 * never touches the new one's.
 */
abstract class PipelineJobService(
    private val trigger: RunTrigger,
    private val foreground: Boolean,
    private val pass: Duration,
    private val turn: Pipeline.Turn,
    private val systemJob: Boolean,
) : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Only starts the system has not stopped call jobFinished. After a process death, two IDs'
    // starts (one rescheduled, one pending) may both run.
    private val current = ConcurrentHashMap<Int, Execution>()

    private class Execution(val id: Int, val notification: WorkNotification) {
        lateinit var job: Job
        val run = AtomicReference<Reliability.Run?>()
    }

    protected open fun executing(job: Int, running: Boolean) {}

    // The system still holds the start here, and the service may be unbound right after.
    protected open suspend fun ranTo(outcomes: LaneOutcomes, job: Int) {}

    override fun onStartJob(params: JobParameters): Boolean {
        val execution = Execution(params.jobId, WorkNotification(this))
        val shown = execution.notification
        if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            shown.required = true
            setNotification(params, shown.id, shown.build(), JOB_END_NOTIFICATION_POLICY_DETACH)
        }
        // Started once recorded, so its own finally always finds itself in [current].
        execution.job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Every exit the system did not stop calls jobFinished: a job left unfinished
                // holds its notification and blocks the next request until the system times it out.
                var outcomes: LaneOutcomes? = null
                var reschedule = false
                try {
                    val engine = applicationContext.startedEngine()
                    val log = engine.reliability.begin(Reliability.Work.Pipeline, trigger, foreground)
                    execution.run.set(log)
                    outcomes = engine.work.runInBackground(Instant.now().plus(pass), log, shown, turn, systemJob)
                    execution.run.set(null)
                    // A system job's next start follows its own stage (jobDelay): another stage's
                    // retry, a walk while offline, would otherwise back it off for hours.
                    reschedule = !systemJob && outcomes.values.any { it is RunOutcome.Retry }
                } catch (e: CancellationException) {
                    // A stop while the run was being begun found none to finish; the system reschedules.
                    val unfinished = execution.run.getAndSet(null)
                    unfinished?.finish(Reliability.Outcome.Stopped, Reliability.stopReason(params.stopReason))
                    throw e
                } catch (e: Exception) {
                    failed(execution.run.getAndSet(null), e)
                    reschedule = true
                } finally {
                    shown.dismiss()
                    execution.run.set(null)
                    if (current.remove(execution.id, execution)) {
                        executing(execution.id, running = false)
                        if (!reschedule && outcomes != null) {
                            withContext(NonCancellable) {
                                // Nothing may escape this scope: it has no handler, and the process would end.
                                try {
                                    ranTo(outcomes, execution.id)
                                } catch (e: Exception) {
                                    EngineLog.error("job's next start not queued", e)
                                }
                            }
                        }
                        jobFinished(params, reschedule)
                    }
                }
            }
        current[execution.id] = execution
        executing(execution.id, running = true)
        execution.job.start()
        return true
    }

    // The run log is written off the main thread, where a catalog transaction holding the database
    // could otherwise stall it.
    override fun onStopJob(params: JobParameters): Boolean {
        // A stop of a start that already finished finds none: it leaves the other ID's start be.
        val execution = current.remove(params.jobId) ?: return true
        executing(execution.id, running = false)
        execution.job.cancel()
        execution.notification.dismiss()
        execution.run.getAndSet(null)?.let { log ->
            val reason = Reliability.stopReason(params.stopReason)
            // Not in [scope]: onDestroy may cancel it before the write runs.
            processScope.launch { log.finish(Reliability.Outcome.Stopped, reason) }
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
