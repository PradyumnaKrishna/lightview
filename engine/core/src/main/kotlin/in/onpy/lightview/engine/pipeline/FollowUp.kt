// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Duration
import java.time.Instant

/** What the scheduler queues after a background run, as [nextRequest] decides it. */
sealed interface Next {
    data object Nothing : Next

    /** Try the same run again after a backoff: a failure that may pass. */
    data object Retry : Next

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
 * - [RunOutcome.Retry]: a retry with backoff;
 * - [RunOutcome.Paused], [RunOutcome.Idle], [RunOutcome.Busy]: nothing (resuming, a timed
 *   pause's end and the user's taps ask for runs; a busy pipeline queues its own).
 */
fun nextRequest(outcome: RunOutcome, rules: Rules, now: Instant): Next =
    when (outcome) {
        is RunOutcome.More -> {
            Next.FollowUps(listOf(followUp(outcome.next, rules, Duration.ZERO)))
        }

        is RunOutcome.WaitFor -> {
            val waiting =
                outcome.waits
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
                            is Wait.Paused, Wait.SignedOut, Wait.StorageLow, Wait.NeedsPassphrase -> {
                                null
                            }
                        }
                    }
            val held = outcome.later.map { (stage, at) -> followUp(stage, rules, Duration.between(now, at)) }
            val each = (waiting + held).distinct()
            // A run that another is looser than adds nothing: the looser one starts first.
            val runs = each.filter { run -> each.none { it != run && it.noStricterThan(run) } }
            if (runs.isEmpty()) Next.Nothing else Next.FollowUps(runs)
        }

        RunOutcome.Retry -> {
            Next.Retry
        }

        is RunOutcome.Paused, RunOutcome.Idle, RunOutcome.Busy -> {
            Next.Nothing
        }
    }

/** A follow-up for [stage]'s needs under [rules], not before [delay]. */
private fun followUp(stage: StageId, rules: Rules, delay: Duration): FollowUp {
    val needs = stage.needs
    val network =
        when (needs.network) {
            Network.None -> FollowNetwork.None
            Network.Light -> if (rules.lightOnMobile) FollowNetwork.Connected else FollowNetwork.Unmetered
            Network.Bulk -> if (rules.bulkOnMobile) FollowNetwork.Connected else FollowNetwork.Unmetered
        }
    val charging =
        when (needs.charger) {
            Charger.None -> false
            Charger.Previews -> rules.previewsWhileCharging
            Charger.Backups -> rules.backupsWhileCharging
        }
    return FollowUp(network, charging, delay.coerceAtLeast(Duration.ZERO))
}
