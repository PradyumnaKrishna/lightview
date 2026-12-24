// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Duration
import java.time.Instant

sealed interface Next {
    data object Nothing : Next

    data class FollowUps(val runs: List<FollowUp>) : Next
}

/**
 * @property soon only sync's few KB are ready, so the run takes the Sync lane alone and starts at once.
 * @property failures runs in a row that met a failure that passes, this one's cause included.
 */
data class FollowUp(
    val network: FollowNetwork,
    val charging: Boolean,
    val delay: Duration,
    val batteryNotLow: Boolean = false,
    val soon: Boolean = false,
    val failures: Int = 0,
) {
    fun noStricterThan(other: FollowUp): Boolean =
        soon == other.soon &&
            network <= other.network &&
            (other.charging || !charging) &&
            (other.batteryNotLow || !batteryNotLow) &&
            delay <= other.delay
}

/** Loosest first: [FollowUp.noStricterThan] compares by order. */
enum class FollowNetwork { None, Connected, Unmetered }

/**
 * The follow-ups every lane's [outcomes] need, as one set: runs named by their constraints replace
 * each other, so lanes asking alike must be one run, the soonest. Constraints are never merged into
 * one follow-up: with one stage waiting for the charger and another for the next day, a merged run
 * would start at once and find both still waiting. [RunOutcome.Busy] queues one in case the holding
 * run's process is frozen or killed. A failure that passes comes back after a delay doubling with
 * [failures], the runs before this one that failed so, and holds back no other lane's run.
 */
fun nextRequest(outcomes: Collection<RunOutcome>, rules: Rules, now: Instant, failures: Int = 0): Next {
    val failed = if (outcomes.any { it is RunOutcome.Retry }) failures + 1 else 0
    val each = outcomes.flatMap { runsFor(it, rules, now, failed) }.map { it.copy(failures = failed) }.distinct()
    // A run that another is looser than adds nothing: the looser one starts first.
    val runs = each.filter { run -> each.none { it != run && it.noStricterThan(run) } }
    return if (runs.isEmpty()) Next.Nothing else Next.FollowUps(runs)
}

private fun runsFor(outcome: RunOutcome, rules: Rules, now: Instant, failures: Int): List<FollowUp> =
    when (outcome) {
        // The platform queues a systemJob stage's job itself ([jobDelay]).
        is RunOutcome.More -> {
            outcome.ready.filterNot { it.systemJob }.map {
                followUp(it, rules, Duration.ZERO).copy(soon = it in SOON)
            }
        }

        is RunOutcome.WaitFor -> {
            waitingRuns(outcome.waits, outcome.later, rules, now)
        }

        // Keys needs any network, as sync's stages do.
        is RunOutcome.Retry -> {
            // The other stages' waits stand: Wi-Fi coming back needn't wait for the retry.
            waitingRuns(outcome.waits, outcome.later, rules, now) +
                followUp(StageId.Keys, rules, retryDelay(failures))
        }

        RunOutcome.Busy -> {
            listOf(followUp(StageId.Keys, rules, BUSY_AGAIN))
        }

        is RunOutcome.Paused, RunOutcome.Idle -> {
            emptyList()
        }
    }

private fun waitingRuns(
    waits: Map<StageId, Wait>,
    later: Map<StageId, Instant>,
    rules: Rules,
    now: Instant,
): List<FollowUp> {
    val waiting =
        waits
            .filterKeys { !it.systemJob }
            .mapNotNull { (stage, wait) ->
                when (wait) {
                    Wait.Wifi, Wait.Charger, Wait.Offline, Wait.BatteryLow -> {
                        followUp(stage, rules, Duration.ZERO)
                    }

                    // No job constraint waits for Battery Saver to turn off.
                    Wait.BatterySaver -> {
                        followUp(stage, rules, SAVER_RECHECK)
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
        later
            .filterKeys { !it.systemJob }
            .map { (stage, at) -> followUp(stage, rules, Duration.between(now, at)) }
    return waiting + held
}

/** The user's own changes go out with the app closed too, whatever else waits. */
private val SOON = setOf(StageId.Keys, StageId.Choices)

private fun retryDelay(failures: Int): Duration =
    minOf(RETRY_AFTER.multipliedBy(1L shl (failures - 1).coerceIn(0, 10)), RETRY_MOST)

val RETRY_AFTER: Duration = Duration.ofMinutes(5)

val RETRY_MOST: Duration = Duration.ofHours(3)

val BUSY_AGAIN: Duration = Duration.ofMinutes(5)

val SAVER_RECHECK: Duration = Duration.ofMinutes(15)

private fun followUp(stage: StageId, rules: Rules, delay: Duration): FollowUp {
    val power = rules.power(stage)
    return FollowUp(
        network =
            when {
                !stage.network -> FollowNetwork.None
                rules.allowsMobile(stage) -> FollowNetwork.Connected
                else -> FollowNetwork.Unmetered
            },
        charging = power == Power.Charging,
        delay = delay.coerceAtLeast(Duration.ZERO),
        batteryNotLow = power != Power.Low,
    )
}

/** Null when the stage has no work or only the user can release it. */
fun jobDelay(stage: StageId, outcome: RunOutcome, now: Instant): Duration? =
    when (outcome) {
        is RunOutcome.More -> {
            Duration.ZERO.takeIf { stage in outcome.ready }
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
