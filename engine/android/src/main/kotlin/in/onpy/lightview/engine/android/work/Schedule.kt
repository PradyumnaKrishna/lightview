// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.work.FollowNetwork
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.Next
import `in`.onpy.lightview.engine.work.RETRY_AFTER
import `in`.onpy.lightview.engine.work.RunOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * One-time runs share a unique name per set of constraints, so a run never waits in a chain behind
 * one with stricter constraints. The charger's periodic run catches Android lifting job quotas,
 * usually overnight. Every call but [nextPeriodicRun] blocks; call on an IO thread.
 */
class Schedule(
    private val context: Context,
    private val workManager: WorkManager = WorkManager.getInstance(context),
    private val userJobs: UserJobs = UserJobs { unmetered, bytes -> TransferJobs.schedule(context, unmetered, bytes) },
) {
    // The charger's run uses mobile data only when the switches allow it, never for a one-off grant,
    // which ends long before a periodic run.
    fun followSettings(onMobile: Set<MobileData>) {
        val periodic =
            PeriodicWorkRequestBuilder<PipelineWorker>(EVERY.toHours(), TimeUnit.HOURS, FLEX.toHours(), TimeUnit.HOURS)
                .addTag(trigger(RunTrigger.Periodic))
                .setConstraints(constraints(FollowNetwork.Connected, charging = false, batteryNotLow = false))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
        val charging =
            PeriodicWorkRequestBuilder<PipelineWorker>(EVERY.toHours(), TimeUnit.HOURS, FLEX.toHours(), TimeUnit.HOURS)
                .addTag(trigger(RunTrigger.Charger))
                .setConstraints(
                    constraints(
                        if (onMobile.any { it == MobileData.Previews || it == MobileData.Backups }) {
                            FollowNetwork.Connected
                        } else {
                            FollowNetwork.Unmetered
                        },
                        charging = true,
                        batteryNotLow = false,
                    ),
                ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
        workManager.enqueueUniquePeriodicWork(CHARGING, ExistingPeriodicWorkPolicy.UPDATE, charging)
    }

    fun nextPeriodicRun(): Flow<Instant?> =
        workManager
            .getWorkInfosFlow(WorkQuery.fromUniqueWorkNames(PERIODIC, CHARGING))
            .map { work ->
                work
                    .filter { it.periodicityInfo != null }
                    .minOfOrNull { it.nextScheduleTimeMillis }
                    ?.takeIf { it != Long.MAX_VALUE }
                    ?.let(Instant::ofEpochMilli)
            }

    fun runNow(delay: Duration = Duration.ZERO) {
        once(RunTrigger.Asked, FollowNetwork.Connected, charging = false, batteryNotLow = false) {
            if (!delay.isZero) setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
        }
    }

    fun ownerJob(unmetered: Boolean, estimatedBytes: Long) {
        if (userJobs.schedule(unmetered, estimatedBytes)) return
        once(RunTrigger.Now, FollowNetwork.Connected, charging = false, batteryNotLow = false) {
            setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
    }

    fun modelDownloads() {
        if (TransferJobs.scheduleModels(context)) return
        val request =
            OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(constraints(FollowNetwork.Connected, charging = false, batteryNotLow = false))
                .build()
        workManager.enqueueUniqueWork(MODELS, ExistingWorkPolicy.REPLACE, request)
    }

    // A busy run's safety net must not push back the run queued as the app left.
    fun after(next: Next, replaceWaiting: Boolean = true) {
        if (next !is Next.FollowUps) {
            EngineLog.debug("no follow-up")
            return
        }
        for (run in next.runs) {
            EngineLog.debug("follow-up in ${run.delay.seconds} s, network ${run.network}, charger ${run.charging}")
            once(RunTrigger.FollowUp, run.network, run.charging, run.batteryNotLow, replaceWaiting) {
                if (!run.delay.isZero) setInitialDelay(run.delay.toMillis(), TimeUnit.MILLISECONDS)
            }
        }
    }

    fun resumeAfter(after: Duration) {
        val request =
            OneTimeWorkRequestBuilder<ResumeWorker>()
                .setInitialDelay(after.coerceAtLeast(Duration.ZERO))
                .build()
        workManager.enqueueUniqueWork(RESUME, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancelResume() {
        workManager.cancelUniqueWork(RESUME)
    }

    fun analysisAfter(outcome: RunOutcome, charging: Boolean, now: Instant, finishing: Int? = null) =
        AnalysisJobs.after(context, outcome, charging, now, finishing)

    fun analysisChargingChanged(charging: Boolean) = AnalysisJobs.chargingChanged(context, charging)

    // Appended after the run going there now, as replacing it would cancel it, maybe the caller. A
    // run already waiting behind it has the same constraints, so it finds whatever this one would.
    private fun once(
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

    private companion object {
        const val ONCE = "lightview.pipeline.once"
        const val PERIODIC = "lightview.pipeline.periodic"
        const val CHARGING = "lightview.pipeline.charging"
        const val RESUME = "lightview.resume"
        const val MODELS = "lightview.models"

        val RETRY_BACKOFF_MINUTES = RETRY_AFTER.toMinutes()
        val EVERY: Duration = Duration.ofHours(6)
        val FLEX: Duration = Duration.ofHours(2)
    }
}
