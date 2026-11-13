// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Duration
import java.time.Instant

/** What the scheduler queues after a background run, as [nextRequest] decides it. */
sealed interface Next {
    data object Nothing : Next

    /** Try the same run again after a backoff: a failure that may pass. */
    data object Retry : Next

    /** A follow-up run once [network] and the charger ([charging]) allow, not before [delay]. */
    data class FollowUp(val network: FollowNetwork, val charging: Boolean, val delay: Duration) : Next
}

/** The network a follow-up run waits for, loosest first. */
enum class FollowNetwork { None, Connected, Unmetered }

/**
 * What to queue after a run that ended in [outcome], under [rules], at [now]:
 * - [RunOutcome.More]: a follow-up when the stage left with work may run;
 * - [RunOutcome.WaitFor]: a follow-up constrained to exactly what the waiting stages need,
 *   the loosest of them, so it starts as soon as any of them can run: on the charger only
 *   when every waiting stage waits for it, and at the next day for the daily limit;
 * - [RunOutcome.Retry]: a retry with backoff;
 * - [RunOutcome.Paused], [RunOutcome.Idle], [RunOutcome.Busy]: nothing (resuming, a timed
 *   pause's end and the user's taps ask for runs; a busy pipeline queues its own).
 */
fun nextRequest(outcome: RunOutcome, rules: Rules, now: Instant): Next =
    when (outcome) {
        is RunOutcome.More -> {
            followUp(outcome.next, rules, Duration.ZERO)
        }

        is RunOutcome.WaitFor -> {
            outcome.waits
                .mapNotNull { (stage, wait) ->
                    when (wait) {
                        // Follow-ups also wait for the battery not to be low (Scheduler).
                        Wait.Wifi, Wait.Charger, Wait.Offline, Wait.BatteryLow -> followUp(stage, rules, Duration.ZERO)

                        is Wait.DailyLimit -> followUp(stage, rules, Duration.between(now, wait.resetsAt))

                        // Only the user releases these: a resume, a sign-in, space, a key.
                        is Wait.Paused, Wait.SignedOut, Wait.StorageLow, Wait.NeedsPassphrase -> null
                    }
                }.reduceOrNull { a, b ->
                    Next.FollowUp(
                        minOf(a.network, b.network),
                        a.charging && b.charging,
                        minOf(a.delay, b.delay),
                    )
                } ?: Next.Nothing
        }

        RunOutcome.Retry -> {
            Next.Retry
        }

        is RunOutcome.Paused, RunOutcome.Idle, RunOutcome.Busy -> {
            Next.Nothing
        }
    }

/** A follow-up for [stage]'s needs under [rules], not before [delay]. */
private fun followUp(stage: StageId, rules: Rules, delay: Duration): Next.FollowUp {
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
    return Next.FollowUp(network, charging, delay.coerceAtLeast(Duration.ZERO))
}
