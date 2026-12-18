// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.smart.analysis.Device
import java.time.Instant

/** Why a process ended. [stored] is the run log's text for it, which older entries hold too, so it never changes. */
sealed interface ExitReason {
    val stored: String

    val memory: Boolean get() = this == Known.LowMemory || this == Known.MemoryLimit

    enum class Known(override val stored: String) : ExitReason {
        LowMemory("low memory"),
        MemoryLimit("memory limit"),
        Crash("crash"),
        NativeCrash("native crash"),
        NotResponding("not responding"),
        Signaled("killed by the system"),
        Other("killed by the system (other)"),
        ExcessiveResourceUse("too much battery or CPU"),
        Frozen("frozen"),
        StoppedByUser("stopped by the user"),
        ForceStopped("force-stopped"),
        Updated("app updated"),
        PermissionChanged("permission changed"),
        ExitedSelf("exited"),
    }

    /** A reason the platform gave that [Known] doesn't name, by the platform's own [code]. */
    data class Unknown(val code: Int) : ExitReason {
        override val stored: String get() = "reason $code"
    }

    companion object {
        fun of(stored: String): Known? = Known.entries.firstOrNull { it.stored == stored }
    }
}

/**
 * How an earlier process ended, as the platform recorded it.
 *
 * @property trace the main thread's dump, for one that stopped responding.
 */
data class ProcessExit(val reason: ExitReason, val at: Instant, val description: String?, val trace: String? = null)

/** The platform's record of how earlier processes ended. */
fun interface ProcessExits {
    /** The latest few that ended after [at], in any order. */
    fun after(at: Instant): List<ProcessExit>
}

/**
 * How the last process ended: [stoppedByUser] when the user stopped the app (Task Manager), which
 * calls no code of ours and must not be undone by resuming what it stopped.
 */
data class LastExit(val device: Device.Exit, val stoppedByUser: Boolean)

/** Exits share the run log with runs, under their own work name. */
class ExitLog(private val db: CatalogDatabase, private val exits: ProcessExits, private val log: Logger) {
    /** Logs the exits since the last one logged and tells how the last process ended. */
    fun record(): LastExit {
        val since =
            db.runLogQueries
                .lastExitAt()
                .executeAsOne()
                .at ?: 0
        val found = exits.after(Instant.ofEpochMilli(since))
        db.transaction {
            for (exit in found.sortedBy { it.at }) {
                val at = exit.at.toEpochMilli()
                db.runLogQueries.exited(exit.reason.stored, at, at, exit.description)
            }
            db.runLogQueries.prune(WORK, RUNS_KEPT_PER_WORK)
        }
        for (exit in found) {
            if (exit.reason != ExitReason.Known.NotResponding) continue
            log.warn("not responding at ${exit.at}: ${exit.description}\n" + (exit.trace ?: "  no thread dump\n"))
        }
        val last = found.maxByOrNull { it.at }?.reason
        val device =
            when {
                last == ExitReason.Known.NativeCrash -> Device.Exit.NativeCrash
                last?.memory == true -> Device.Exit.Memory
                else -> Device.Exit.Other
            }
        return LastExit(device, last == ExitReason.Known.StoppedByUser)
    }

    companion object {
        const val WORK = "exit"
    }
}

/** How many entries the run log keeps for each kind of work, background runs and exits alike. */
const val RUNS_KEPT_PER_WORK = 300L
