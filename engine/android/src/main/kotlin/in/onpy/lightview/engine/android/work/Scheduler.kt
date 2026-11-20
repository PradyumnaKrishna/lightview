// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineLog
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.pipeline.FollowNetwork
import `in`.onpy.lightview.engine.pipeline.Next
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RETRY_AFTER
import `in`.onpy.lightview.engine.pipeline.Rules
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs the pipeline as background work, stopping before JobScheduler's ten-minute limit
 * ([JOB_PASS]), in the foreground too when allowed ([promoteIfAllowed]). The run logs itself
 * ([Reliability]) and queues its own follow-up ([Scheduler.after]); a failure that may pass
 * is retried with backoff. Removes its notification however it ends.
 *
 * While another run holds the pipeline:
 * - with the app in front, whose loop does the work, it ends at once, neither in the
 *   foreground nor with a notification;
 * - otherwise it waits for that run to end ([Pipeline.Turn.Await]), promoted like any run:
 *   the app's run cancelled as it left, finishing its file. It waits at most
 *   [Pipeline.AWAIT_LIMIT]; still waiting then (behind another background run or the
 *   user's job), it ends as [RunOutcome.Busy] and comes back after a while, in case that
 *   run never queues its own follow-up.
 */
class PipelineWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notification = WorkNotification(applicationContext)
        var run: Reliability.Run? = null
        return try {
            val engine = startedEngine(engine)
            if (engine.inFront && engine.pipeline.busy) {
                withContext(Dispatchers.IO) {
                    engine.reliability
                        .begin(Reliability.Work.Pipeline, triggerOf(tags), foreground = false)
                        .finish(Reliability.Outcome.Done, "joined the run under way")
                }
                return Result.success()
            }
            val foreground = promoteIfAllowed(notification, engine.settings().workInForeground)
            run =
                withContext(
                    Dispatchers.IO,
                ) { engine.reliability.begin(Reliability.Work.Pipeline, triggerOf(tags), foreground) }
            val outcome = engine.runInBackground(Instant.now().plus(JOB_PASS), run, notification, Pipeline.Turn.Await)
            if (outcome == RunOutcome.Retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            run?.let { stopped(it, Reliability.stopReason(stopReason)) }
            throw e
        } catch (e: Exception) {
            failed(run, e)
            Result.retry()
        } finally {
            notification.dismiss()
        }
    }

    /** Stopped by the system: logged as a pause when the user paused, never as a failure. */
    private suspend fun stopped(run: Reliability.Run, reason: String) {
        // Read outside the worker's cancelled coroutine, whose IO switch would throw at once.
        val paused =
            withContext(NonCancellable) {
                runCatching { startedEngine(engine).settings().downloadsPaused }.getOrDefault(false)
            }
        run.finish(if (paused) Reliability.Outcome.Paused else Reliability.Outcome.Stopped, reason)
    }
}

/** Logs a run that failed unexpectedly: a full disk waits for space, anything else is a failure. */
internal fun failed(run: Reliability.Run?, e: Exception) {
    val full = LocalStorage.fullIn(e)
    if (full == null) EngineLog.error("pipeline run failed", e)
    runCatching {
        run?.finish(
            if (full != null) Reliability.Outcome.Waiting else Reliability.Outcome.Failed,
            // The class only: a message may quote a name, and this reaches the log file.
            full?.let { "Storage full: ${it.detail}" } ?: e.javaClass.name,
        )
    }
}

/**
 * The background schedule, all of it [PipelineWorker] runs: the only place that knows
 * WorkManager's unique names. One-time runs share a unique name per set of constraints
 * ([ONCE]), so a run never waits in a chain behind one with stricter constraints (a
 * follow-up for the charger); two periodic runs keep work going with the app closed: every
 * [EVERY], and every [EVERY] on the charger, when Android's job quotas are lifted (usually
 * overnight).
 */
internal object Scheduler {
    private const val ONCE = "lightview.pipeline.once"
    const val PERIODIC = "lightview.pipeline.periodic"
    const val CHARGING = "lightview.pipeline.charging"

    /** Waits before retrying a run a failure cut short, doubling each time. */
    private val RETRY_BACKOFF_MINUTES = RETRY_AFTER.toMinutes()
    private val EVERY: Duration = Duration.ofHours(6)
    private val FLEX: Duration = Duration.ofHours(2)

    /**
     * Schedules the periodic runs with [rules]' network. [policy] UPDATE at start and when
     * the rules change, so the requests follow the settings.
     */
    fun schedulePeriodic(workManager: WorkManager, rules: Rules, policy: ExistingPeriodicWorkPolicy) {
        val periodic =
            PeriodicWorkRequestBuilder<PipelineWorker>(EVERY.toHours(), TimeUnit.HOURS, FLEX.toHours(), TimeUnit.HOURS)
                .addTag(trigger(RunTrigger.Periodic))
                .setConstraints(constraints(light(rules), charging = false, batteryNotLow = true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC, policy, periodic)
        val charging =
            PeriodicWorkRequestBuilder<PipelineWorker>(EVERY.toHours(), TimeUnit.HOURS, FLEX.toHours(), TimeUnit.HOURS)
                .addTag(trigger(RunTrigger.Charger))
                .setConstraints(
                    constraints(
                        if (rules.bulkOnMobile) FollowNetwork.Connected else FollowNetwork.Unmetered,
                        charging = true,
                        batteryNotLow = false,
                    ),
                ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(CHARGING, policy, charging)
    }

    /**
     * A run as soon as a network the lightest stage may use allows, after [delay]; the run
     * finds what is left and queues its own follow-ups. [expedited] when the user asked.
     * Blocks; call on an IO thread.
     */
    fun runNow(workManager: WorkManager, rules: Rules, delay: Duration = Duration.ZERO, expedited: Boolean = false) {
        once(
            workManager,
            if (expedited) RunTrigger.Now else RunTrigger.Asked,
            light(rules),
            charging = false,
            batteryNotLow = false,
        ) {
            if (expedited) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            if (!delay.isZero) setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Queues what [next] says after a run, each follow-up on its own, and logs it. Without
     * [replaceWaiting], a follow-up leaves a run already waiting under its name in place (a
     * busy run's safety net must not push back the run queued as the app left). Blocks; call
     * on an IO thread.
     */
    fun after(workManager: WorkManager, next: Next, replaceWaiting: Boolean = true) {
        if (next !is Next.FollowUps) {
            EngineLog.info("no follow-up")
            return
        }
        for (run in next.runs) {
            EngineLog.info("follow-up in ${run.delay.seconds} s, network ${run.network}, charger ${run.charging}")
            once(workManager, RunTrigger.FollowUp, run.network, run.charging, batteryNotLow = true, replaceWaiting) {
                if (!run.delay.isZero) setInitialDelay(run.delay.toMillis(), TimeUnit.MILLISECONDS)
            }
        }
    }

    /**
     * Queues a one-time run tagged [tag] under the unique name of its constraints, set up
     * further by [setUp]: in place of one waiting there ([replaceWaiting]; otherwise that one
     * stays and nothing is added), else after the run going there now (replacing it would
     * cancel it, maybe the caller). When a run already waits behind that one, nothing is
     * added: having the same constraints, it finds whatever this one would.
     */
    private fun once(
        workManager: WorkManager,
        tag: RunTrigger,
        network: FollowNetwork,
        charging: Boolean,
        batteryNotLow: Boolean,
        replaceWaiting: Boolean = true,
        setUp: OneTimeWorkRequest.Builder.() -> Unit,
    ) {
        val name =
            listOfNotNull(
                ONCE,
                network.name.lowercase(),
                "charging".takeIf { charging },
                "battery".takeIf { batteryNotLow },
            ).joinToString(".")
        val states = workManager.getWorkInfosForUniqueWork(name).get().map { it.state }
        val running = WorkInfo.State.RUNNING in states
        val waiting = WorkInfo.State.ENQUEUED in states || WorkInfo.State.BLOCKED in states
        if (waiting && (running || !replaceWaiting)) return
        val request =
            OneTimeWorkRequestBuilder<PipelineWorker>()
                .addTag(trigger(tag))
                .setConstraints(constraints(network, charging, batteryNotLow))
                .apply(setUp)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        val policy = if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
        workManager.enqueueUniqueWork(name, policy, request)
    }

    /**
     * Cancels the work builds before the pipeline scheduled (separate index, preview, sync
     * and copy work, and their user-initiated jobs); once, on the first start after upgrading.
     */
    fun cancelOldWork(context: Context, workManager: WorkManager) {
        listOf(
            "lightview.index.daily",
            "lightview.index.charging",
            "lightview.index.now",
            "lightview.index.continue",
            "lightview.previews",
            "lightview.sync",
            "lightview.sync.soon",
            "lightview.sync.copies",
        ).forEach(workManager::cancelUniqueWork)
        val jobs = context.getSystemService(JobScheduler::class.java)
        TransferJobs.OLD_JOB_IDS.forEach(jobs::cancel)
    }

    private fun light(rules: Rules) = if (rules.lightOnMobile) FollowNetwork.Connected else FollowNetwork.Unmetered

    private fun constraints(network: FollowNetwork, charging: Boolean, batteryNotLow: Boolean): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(
                when (network) {
                    FollowNetwork.None -> NetworkType.NOT_REQUIRED
                    FollowNetwork.Connected -> NetworkType.CONNECTED
                    FollowNetwork.Unmetered -> NetworkType.UNMETERED
                },
            ).setRequiresCharging(charging)
            .setRequiresBatteryNotLow(batteryNotLow)
            .build()
}

/** Tags a request with what started it, for the run log. */
internal fun trigger(trigger: RunTrigger) = "$TRIGGER${trigger.dbValue}"

private fun triggerOf(tags: Set<String>) = RunTrigger.entries.firstOrNull { trigger(it) in tags } ?: RunTrigger.Other

private const val TRIGGER = "trigger:"

/**
 * A WorkManager run stops itself before JobScheduler's ten-minute limit, in the
 * foreground too: promoting a worker starts a foreground service, but its job keeps
 * running under JobScheduler, which still times it out at ten minutes. Each timeout
 * counts against the app (Android 16+ allows a few a day), and past that it treats
 * the app as buggy and stops honouring its battery exemption, delaying every later
 * run. Work left over goes to a follow-up instead.
 */
internal val JOB_PASS: Duration = Duration.ofMinutes(8)

/** A run in a user-initiated data transfer job ([TransferJobs]), which no ten-minute limit applies to. */
internal val TRANSFER_JOB_PASS: Duration = Duration.ofMinutes(30)

/**
 * Runs this worker as a `dataSync` foreground service with [notification], when the
 * user allows it ([allowed]) and the app is exempt from battery optimisation: only
 * then may background work start a foreground service (Android 12+), as Immich and
 * Nextcloud do. A refusal (for example, Android 15's six hours a day of `dataSync`)
 * leaves it a normal job.
 *
 * @return true when the run now goes on in the foreground.
 */
internal suspend fun CoroutineWorker.promoteIfAllowed(notification: WorkNotification, allowed: Boolean): Boolean {
    val power = applicationContext.getSystemService(PowerManager::class.java)
    if (!allowed || !power.isIgnoringBatteryOptimizations(applicationContext.packageName)) return false
    return try {
        setForeground(
            ForegroundInfo(notification.id, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC),
        )
        true
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException, or the type's daily time used up.
        false
    }
}
