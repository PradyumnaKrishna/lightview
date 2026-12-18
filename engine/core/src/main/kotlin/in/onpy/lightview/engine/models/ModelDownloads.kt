// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.people.People
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** A download the user asked for; [R] is how it ends. */
sealed interface ModelWant<R> {
    val component: Component

    data class Turn(override val component: Component) : ModelWant<SmartFeatures.Download>

    data class Mode(val to: PeopleMode) : ModelWant<SmartFeatures.ModeChange> {
        override val component: Component get() = Component.People
    }
}

/** Kept in [file], so a download outlives the process that started it. */
class ModelWants(private val file: File) {
    private var held: Set<ModelWant<*>>? = null

    @Synchronized
    fun all(): Set<ModelWant<*>> = held ?: read().also { held = it }

    @Synchronized
    fun add(want: ModelWant<*>) {
        if (want !in all()) write(all() + want)
    }

    @Synchronized
    fun remove(want: ModelWant<*>) {
        if (want in all()) write(all() - want)
    }

    private fun read(): Set<ModelWant<*>> =
        if (!file.isFile) {
            emptySet()
        } else {
            file.readLines().mapNotNullTo(mutableSetOf()) { line ->
                val (kind, value) = line.split(' ', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNullTo null
                when (kind) {
                    TURN -> Component.entries.firstOrNull { it.id == value }?.let { ModelWant.Turn(it) }
                    MODE -> PeopleMode.entries.firstOrNull { it.name == value }?.let { ModelWant.Mode(it) }
                    else -> null
                }
            }
        }

    private fun write(wants: Set<ModelWant<*>>) {
        val lines =
            wants.map {
                when (it) {
                    is ModelWant.Turn -> "$TURN ${it.component.id}"
                    is ModelWant.Mode -> "$MODE ${it.to.name}"
                }
            }
        val next = File(file.path + ".new")
        next.writeText(lines.joinToString("\n"))
        check(next.renameTo(file)) { "Cannot replace $file" }
        held = wants
    }

    private companion object {
        const val TURN = "turn"
        const val MODE = "mode"
    }
}

/** Lets a fetched change take effect only while its download is still wanted. */
fun interface CommitGate {
    /**
     * Runs [commit], or throws [CancellationException] when the download was cancelled first. Past a
     * [final] commit, a cancel no longer stops the download: what it changed stays.
     */
    suspend fun enter(final: Boolean, commit: suspend () -> Unit)

    companion object {
        val Open = CommitGate { _, commit -> commit() }
    }
}

/** Starts a platform job that calls [ModelDownloads.run] and outlives the app's screens. */
fun interface ModelJobs {
    /**
     * May replace a job already started, even one about to run: that costs only a restart from the
     * kept bytes. Never called while a run is under way.
     */
    fun start()
}

/**
 * Owns the invariant **a download the user asked for runs until it ends or they cancel it**, across
 * process deaths: each is kept in [wants] until it ends, and its bytes in the pack's staging folder.
 * It runs in a platform job ([jobs]); one a stopped job or a dead process left resumes when the
 * platform runs the job again or the app next comes to the front ([resume]). A stop by the user
 * ([stoppedByUser]) cancels instead.
 *
 * A cancel and a commit are decided under one lock: a pack installs, or a mode is committed, only while
 * its download is wanted, and a cancel that comes too late leaves the caller the true outcome.
 *
 * @param online whether the phone is online, the current state first
 */
class ModelDownloads(
    private val features: SmartFeatures,
    private val wants: ModelWants,
    private val jobs: ModelJobs,
    private val online: () -> Flow<Boolean>,
    private val log: Logger = Logger.None,
) {
    sealed interface Outcome<out T> {
        data class Ended<T>(val value: T) : Outcome<T>

        data object Cancelled : Outcome<Nothing>

        /** A bug: the download is dropped, and what it fetched kept. */
        data class Failed(val error: Exception) : Outcome<Nothing>
    }

    private val ends = ConcurrentHashMap<ModelWant<*>, CompletableDeferred<Outcome<*>>>()
    private val locks = ConcurrentHashMap<ModelWant<*>, Mutex>()

    // A run registers, a cancel withdraws and a commit is let through only under it.
    private val decisions = Mutex()
    private val running = ConcurrentHashMap<ModelWant<*>, Job>()

    // Downloads past their final commit, which a cancel may no longer stop: the commit suspends.
    private val committed = ConcurrentHashMap.newKeySet<ModelWant<*>>()

    // Guards [runners] with [wants], so a want added as the last runner leaves is never left unrun.
    private val guard = Any()
    private var runners = 0

    /** Busy while another download of [component] is wanted. */
    suspend fun download(component: Component): Outcome<SmartFeatures.Download> =
        features.downloadRefusal(component)?.let { Outcome.Ended(it) }
            ?: request(ModelWant.Turn(component), SmartFeatures.Download.Busy)

    /** Busy while another download of People is wanted. */
    suspend fun setMode(mode: PeopleMode): Outcome<SmartFeatures.ModeChange> {
        if (mode == PeopleMode.Standard) {
            val change = features.setMode(mode)
            if (change == SmartFeatures.ModeChange.Done) {
                withdraw(wants.all().filterIsInstance<ModelWant.Mode>())
                // What a failed change to Most accurate kept to resume from.
                val accurate = ModelWant.Mode(PeopleMode.MostAccurate)
                lockOf(accurate).withLock { features.discardPartial(accurate) }
            }
            return Outcome.Ended(change)
        }
        return features.modeRefusal(mode)?.let { Outcome.Ended(it) }
            ?: request(ModelWant.Mode(mode), SmartFeatures.ModeChange.Busy)
    }

    /** What [component]'s downloads fetched goes; a mode it was changing to stays as it was. */
    suspend fun cancel(component: Component) = withdraw(wants.all().filter { it.component == component })

    /** Withdraws every wanted download: the user stopped the app or its job (Task Manager). */
    suspend fun stoppedByUser() = withdraw(wants.all())

    /** Call from the visible app, which may start a job; idempotent. */
    fun resume() {
        val idle = synchronized(guard) { runners == 0 }
        if (idle && wants.all().isNotEmpty()) jobs.start()
    }

    /** Call from the job [jobs] started: runs every wanted download, and returns once none is left. */
    suspend fun run() {
        synchronized(guard) { runners++ }
        drain()
    }

    /** The job's notification title. */
    fun title(): String =
        when (val want = wants.all().firstOrNull()) {
            is ModelWant.Mode -> "Downloading Most accurate"
            is ModelWant.Turn -> "Downloading ${title(want.component)}"
            null -> "Downloading"
        }

    /** Every component's download together. */
    val progress: Flow<ModelFetcher.Progress?> =
        features.features
            .map { all ->
                val each =
                    all.mapNotNull {
                        (it.state as? SmartFeatures.State.Downloading)?.progress
                            ?: (it.modeChange as? SmartFeatures.Changing.Downloading)?.progress
                    }
                if (each.isEmpty()) null else ModelFetcher.Progress(each.sumOf { it.done }, each.sumOf { it.total })
            }.distinctUntilChanged()

    private suspend fun <R> request(want: ModelWant<R>, busy: R): Outcome<R> {
        var end: CompletableDeferred<Outcome<*>>? = null
        val pickedUp =
            synchronized(guard) {
                if (wants.all().none { it.component == want.component && it != want }) {
                    end = ends.computeIfAbsent(want) { CompletableDeferred() }
                    wants.add(want)
                }
                runners > 0
            }
        val waiting = end ?: return Outcome.Ended(busy)
        if (!pickedUp) jobs.start()
        @Suppress("UNCHECKED_CAST")
        return waiting.await() as Outcome<R>
    }

    /** Call counted in [runners]; leaves it. */
    private suspend fun drain() {
        var counted = true
        try {
            while (true) {
                val now =
                    synchronized(guard) {
                        wants.all().also {
                            if (it.isEmpty()) {
                                runners--
                                counted = false
                            }
                        }
                    }
                if (now.isEmpty()) return
                // One download's bug must not end the others.
                supervisorScope { now.forEach { launch { runOne(it) } } }
            }
        } finally {
            if (counted) synchronized(guard) { runners-- }
        }
    }

    private suspend fun runOne(want: ModelWant<*>) =
        lockOf(want).withLock {
            val run = currentCoroutineContext().job
            val registered = decisions.withLock { (want in wants.all()).also { if (it) running[want] = run } }
            // Another runner ended it, or it was cancelled before it started.
            if (!registered) return@withLock
            try {
                val gate = gateFor(want)

                suspend fun fetch() =
                    when (want) {
                        is ModelWant.Turn -> features.download(want.component, gate)
                        is ModelWant.Mode -> features.setMode(want.to, gate)
                    }
                var ended: Any? = fetch()
                while (brokeOff(ended) && waitedForNetwork()) ended = fetch()
                wants.remove(want)
                ends.remove(want)?.complete(Outcome.Ended(ended))
                // After the want goes, so what a failed mode change installed goes with it.
                features.tidy()
            } catch (e: CancellationException) {
                // Withdrawn, the caller learns it here; stopped with its job or the process, the next run resumes it.
                if (want !in wants.all()) ends.remove(want)?.complete(Outcome.Cancelled)
                throw e
            } catch (e: Exception) {
                log.error("model download failed", e)
                // Dropped, or every start would fail the same way again.
                wants.remove(want)
                ends.remove(want)?.complete(Outcome.Failed(e))
            } finally {
                running.remove(want, run)
                committed -= want
            }
        }

    private fun gateFor(want: ModelWant<*>) =
        CommitGate { final, commit ->
            decisions.withLock {
                if (want !in wants.all()) throw CancellationException("Cancelled by the user")
                currentCoroutineContext().ensureActive()
                commit()
                if (final) committed += want
            }
        }

    /** False when the phone was online all along: the host is at fault, and the caller is told. */
    private suspend fun waitedForNetwork(): Boolean {
        if (online().first()) return false
        online().first { it }
        return true
    }

    private fun brokeOff(ended: Any?): Boolean {
        val failure =
            (ended as? SmartFeatures.Download.Failed)?.failure ?: (ended as? SmartFeatures.ModeChange.Failed)?.failure
        return (failure as? ModelFetcher.Outcome.Unreachable)?.resumable == true
    }

    private suspend fun withdraw(withdrawn: Collection<ModelWant<*>>) {
        if (withdrawn.isEmpty()) return
        for (want in withdrawn) {
            val late =
                decisions.withLock {
                    (want in committed).also {
                        if (!it) {
                            wants.remove(want)
                            running[want]?.cancel()
                        }
                    }
                }
            if (late) continue
            // Once its run has ended, so nothing writes what is discarded. A run that committed first
            // told the caller Done; one a job stop ended just before this told them nothing.
            lockOf(want).withLock { features.discardPartial(want) }
            ends.remove(want)?.complete(Outcome.Cancelled)
        }
        features.tidy()
    }

    private fun lockOf(want: ModelWant<*>) = locks.computeIfAbsent(want) { Mutex() }

    /** Must match the wording the app's screens use. */
    private fun title(component: Component) =
        when (component) {
            Component.People -> "People"
            Component.PhotoSearch -> "Photo search"
        }
}
