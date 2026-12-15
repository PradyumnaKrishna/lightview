// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Duration
import java.time.Instant

sealed interface Next {
    data object Nothing : Next

    data class FollowUps(val runs: List<FollowUp>) : Next
}

data class FollowUp(val network: FollowNetwork, val charging: Boolean, val delay: Duration) {
    fun noStricterThan(other: FollowUp): Boolean =
        network <= other.network && (other.charging || !charging) && delay <= other.delay
}

/** Loosest first: [FollowUp.noStricterThan] compares by order. */
enum class FollowNetwork { None, Connected, Unmetered }

/**
 * Constraints are never merged into one follow-up: with one stage waiting for the charger and
 * another for the next day, a merged run would start at once and find both still waiting.
 * [RunOutcome.Busy] queues one in case the holding run's process is frozen or killed.
 */
fun nextRequest(outcome: RunOutcome, rules: Rules, now: Instant): Next =
    when (outcome) {
        // The platform queues a systemJob stage's job itself ([jobDelay]).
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
                            Wait.Wifi, Wait.Charger, Wait.Offline, Wait.BatteryLow, Wait.BatterySaver -> {
                                followUp(stage, rules, Duration.ZERO)
                            }

                            is Wait.DailyLimit -> {
                                followUp(stage, rules, Duration.between(now, wait.resetsAt))
                            }

                            // The user releases these; only systemJob stages, filtered out above, wait for the rest.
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

        // Keys needs any network, as sync's stages do.
        is RunOutcome.Retry -> {
            Next.FollowUps(listOf(followUp(StageId.Keys, rules, RETRY_AFTER)))
        }

        RunOutcome.Busy -> {
            Next.FollowUps(listOf(followUp(StageId.Keys, rules, BUSY_AGAIN)))
        }

        is RunOutcome.Paused, RunOutcome.Idle -> {
            Next.Nothing
        }
    }

/** Also the base of the workers' exponential backoff. */
val RETRY_AFTER: Duration = Duration.ofMinutes(5)

val BUSY_AGAIN: Duration = Duration.ofMinutes(5)

val SAVER_RECHECK: Duration = Duration.ofMinutes(15)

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

/** Null when the stage has no work or only the user can release it. */
fun jobDelay(stage: StageId, outcome: RunOutcome, now: Instant): Duration? =
    when (outcome) {
        is RunOutcome.More -> {
            Duration.ZERO.takeIf { outcome.next == stage }
        }

        is RunOutcome.WaitFor -> {
            waitingDelay(outcome.waits[stage], outcome.later[stage], now)
        }

        is RunOutcome.Retry -> {
            waitingDelay(outcome.waits[stage], outcome.later[stage], now)
        }

        RunOutcome.Busy -> {
            BUSY_AGAIN
        }

        RunOutcome.Idle, is RunOutcome.Paused -> {
            null
        }
    }

private fun waitingDelay(wait: Wait?, later: Instant?, now: Instant): Duration? =
    when (wait) {
        // A run outside the job sees only the gate: the stage's own rest, in [later], still holds.
        Wait.SystemJob -> {
            later?.let { Duration.between(now, it).coerceAtLeast(Duration.ZERO) } ?: Duration.ZERO
        }

        Wait.Charger, Wait.BatteryLow -> {
            Duration.ZERO
        }

        // No job constraint waits for Battery Saver to turn off, so the job looks again later.
        Wait.BatterySaver -> {
            SAVER_RECHECK
        }

        null, Wait.Memory, Wait.Hot -> {
            later?.let { Duration.between(now, it).coerceAtLeast(Duration.ZERO) }
        }

        else -> {
            null
        }
    }
