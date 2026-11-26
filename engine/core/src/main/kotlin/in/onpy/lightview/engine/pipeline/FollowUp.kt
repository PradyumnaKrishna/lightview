// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Duration
import java.time.Instant

/** What the scheduler queues after a background run, as [nextRequest] decides it. */
sealed interface Next {
    data object Nothing : Next

    /** Follow-up [runs], each starting once its own constraints hold; none is looser than another. */
    data class FollowUps(val runs: List<FollowUp>) : Next
}

/** A follow-up run once [network] and the charger ([charging]) allow, not before [delay]. */
data class FollowUp(val network: FollowNetwork, val charging: Boolean, val delay: Duration) {
    /** Whether this run may start whenever [other] may: it is no stricter in any way. */
    fun noStricterThan(other: FollowUp): Boolean =
        network <= other.network && (other.charging || !charging) && delay <= other.delay
}

/** The network a follow-up run waits for, loosest first. */
enum class FollowNetwork { None, Connected, Unmetered }

/**
 * What to queue after a run that ended in [outcome], under [rules], at [now]:
 * - [RunOutcome.More]: a follow-up when the stage left with work may run;
 * - [RunOutcome.WaitFor]: a follow-up for each waiting stage, constrained to exactly what it
 *   needs (a network, the charger, the next day for the daily limit), keeping only those no
 *   other is looser than. Constraints are never merged into one run: with one stage waiting
 *   for the charger and another for the next day, a run needing neither would start at once
 *   and find both still waiting, again and again. A stage held back until a time gets a
 *   follow-up then, under its own needs;
 * - [RunOutcome.Retry]: a run after [RETRY_AFTER] on any network, as sync's stages need. A worker
 *   or job also retries itself with backoff; this one is for the app's run, which doesn't;
 * - [RunOutcome.Busy]: a run after [BUSY_AGAIN], for a background run that waited for the
 *   pipeline in vain ([Pipeline.Turn.Await], at most [Pipeline.AWAIT_LIMIT]): the run holding
 *   it queues its own follow-up as it ends, but this one comes back if it never does (its
 *   process frozen or killed while holding it). It never replaces a run already waiting;
 * - [RunOutcome.Paused], [RunOutcome.Idle]: nothing (resuming, a timed pause's end and the
 *   user's taps ask for runs).
 */
fun nextRequest(outcome: RunOutcome, rules: Rules, now: Instant): Next =
    when (outcome) {
        // Analysis is never a follow-up's: it runs only in a job of its own, which the
        // platform queues from the same outcome.
        is RunOutcome.More -> {
            if (outcome.next.needs.systemJob) {
                Next.Nothing
            } else {
                Next.FollowUps(listOf(followUp(outcome.next, rules, Duration.ZERO)))
            }
        }

        is RunOutcome.WaitFor -> {
            val waiting =
                outcome.waits
                    .filterKeys { !it.needs.systemJob }
                    .mapNotNull { (stage, wait) ->
                        when (wait) {
                            // Follow-ups also wait for the battery not to be low (Scheduler).
                            Wait.Wifi, Wait.Charger, Wait.Offline, Wait.BatteryLow -> {
                                followUp(stage, rules, Duration.ZERO)
                            }

                            is Wait.DailyLimit -> {
                                followUp(stage, rules, Duration.between(now, wait.resetsAt))
                            }

                            // Only the user releases these: a resume, a sign-in, space, a key.
                            // SystemJob: only stages with jobs of their own wait for it, filtered out above.
                            is Wait.Paused, Wait.SignedOut, Wait.StorageLow, Wait.NeedsPassphrase, Wait.SystemJob,
                            Wait.Memory, Wait.Hot,
                            -> {
                                null
                            }
                        }
                    }
            val held =
                outcome.later
                    .filterKeys { !it.needs.systemJob }
                    .map { (stage, at) -> followUp(stage, rules, Duration.between(now, at)) }
            val each = (waiting + held).distinct()
            // A run that another is looser than adds nothing: the looser one starts first.
            val runs = each.filter { run -> each.none { it != run && it.noStricterThan(run) } }
            if (runs.isEmpty()) Next.Nothing else Next.FollowUps(runs)
        }

        // Under the network a run asked for now waits for (sync's stages', any).
        RunOutcome.Retry -> {
            Next.FollowUps(listOf(followUp(StageId.Keys, rules, RETRY_AFTER)))
        }

        RunOutcome.Busy -> {
            Next.FollowUps(listOf(followUp(StageId.Keys, rules, BUSY_AGAIN)))
        }

        is RunOutcome.Paused, RunOutcome.Idle -> {
            Next.Nothing
        }
    }

/** How long a run that may pass waits before trying again, doubling on a worker's own retries. */
val RETRY_AFTER: Duration = Duration.ofMinutes(5)

/** How long a run that waited for the busy pipeline in vain waits before coming back ([nextRequest]). */
val BUSY_AGAIN: Duration = Duration.ofMinutes(5)

/** A follow-up for [stage]'s needs under [rules], not before [delay]. */
private fun followUp(stage: StageId, rules: Rules, delay: Duration): FollowUp {
    val needs = stage.needs
    val network =
        when {
            !needs.network -> FollowNetwork.None
            needs.mayUseMobile(rules) -> FollowNetwork.Connected
            else -> FollowNetwork.Unmetered
        }
    val charging =
        when (needs.charger) {
            Charger.None -> false
            Charger.Previews -> rules.previewsWhileCharging
            Charger.Backups -> rules.backupsWhileCharging
            Charger.Analysis -> rules.analysisWhileCharging
        }
    return FollowUp(network, charging, delay.coerceAtLeast(Duration.ZERO))
}

/**
 * When the job of a stage that runs only in a job of its own ([Needs.systemJob]: analysis)
 * should start after a run that ended in [outcome], at [now]: at once when it has work it
 * could do, or waits for what its job's constraints cover (the charger, the battery, the
 * system job itself); when its photos' backoff ends; after [BUSY_AGAIN] when that run found
 * the pipeline busy; null when it has no work or only the user can release it (a pause,
 * low storage).
 */
fun jobDelay(stage: StageId, outcome: RunOutcome, now: Instant): Duration? =
    when (outcome) {
        is RunOutcome.More -> {
            Duration.ZERO.takeIf { outcome.next == stage }
        }

        is RunOutcome.WaitFor -> {
            when (outcome.waits[stage]) {
                Wait.SystemJob, Wait.Charger, Wait.BatteryLow -> {
                    Duration.ZERO
                }

                null, Wait.Memory, Wait.Hot -> {
                    outcome.later[stage]?.let {
                        Duration
                            .between(
                                now,
                                it,
                            ).coerceAtLeast(Duration.ZERO)
                    }
                }

                else -> {
                    null
                }
            }
        }

        RunOutcome.Busy -> {
            BUSY_AGAIN
        }

        RunOutcome.Retry, RunOutcome.Idle, is RunOutcome.Paused -> {
            null
        }
    }
