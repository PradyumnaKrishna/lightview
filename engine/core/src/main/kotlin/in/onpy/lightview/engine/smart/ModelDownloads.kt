// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.models.CommitGate
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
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

/** Kept in [file], so a download outlives the process that started it. */
internal class ModelWants(private val file: File) {
    private var held: Set<Component>? = null

    @Synchronized
    fun all(): Set<Component> = held ?: read().also { held = it }

    @Synchronized
    fun add(component: Component) {
        if (component !in all()) write(all() + component)
    }

    @Synchronized
    fun remove(component: Component) {
        if (component in all()) write(all() - component)
    }

    private fun read(): Set<Component> =
        if (!file.isFile) {
            emptySet()
        } else {
            file.readLines().mapNotNullTo(mutableSetOf()) { line ->
                val (kind, value) = line.split(' ', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNullTo null
                if (kind == TURN) Component.entries.firstOrNull { it.id == value } else null
            }
        }

    private fun write(wants: Set<Component>) {
        val lines = wants.map { "$TURN ${it.id}" }
        val next = File(file.path + ".new")
        next.writeText(lines.joinToString("\n"))
        check(next.renameTo(file)) { "Cannot replace $file" }
        held = wants
    }

    private companion object {
        const val TURN = "turn"
    }
}

/** Starts a platform job that calls [ModelDownloads.run] and outlives the app's screens. */
fun interface ModelJobs {
    /**
     * [bytes] is the wanted downloads' size, for the platform's planning. May replace a job already started, even one about to run: that costs only a restart from the
     * kept bytes. Never called while a run is under way.
     */
    fun start(bytes: Long)
}

/**
 * Owns the invariant **a download the user asked for runs until it ends or they cancel it**, across
 * process deaths: each is kept in [wants] until it ends, and its bytes in the pack's staging folder.
 * It runs in a platform job ([jobs]); one a stopped job or a dead process left resumes when the
 * platform runs the job again or the app next comes to the front ([resume]). A stop by the user
 * ([stoppedByUser]) cancels instead.
 *
 * A cancel and a commit are decided under one lock: a pack installs only while its download is wanted,
 * and a cancel that comes too late leaves the caller the true outcome.
 *
 * @param online whether the phone is online, the current state first
 */
class ModelDownloads internal constructor(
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

    private val ends = ConcurrentHashMap<Component, CompletableDeferred<Outcome<SmartFeatures.Download>>>()
    private val locks = ConcurrentHashMap<Component, Mutex>()

    // A run registers, a cancel withdraws and a commit is let through only under it.
    private val decisions = Mutex()
    private val running = ConcurrentHashMap<Component, Job>()

    // Guards [runners] with [wants], so a want added as the last runner leaves is never left unrun.
    private val guard = Any()
    private var runners = 0

    /** Busy while another download of [component] is wanted. */
    suspend fun download(component: Component): Outcome<SmartFeatures.Download> =
        features.downloadRefusal(component)?.let { Outcome.Ended(it) }
            ?: request(component)

    /** What [component]'s download fetched goes. */
    suspend fun cancel(component: Component) = withdraw(listOf(component).filter { it in wants.all() })

    /** Withdraws every wanted download: the user stopped the app or its job (Task Manager). */
    suspend fun stoppedByUser() = withdraw(wants.all())

    /** Call from the visible app, which may start a job; idempotent. */
    internal fun resume() {
        val idle = synchronized(guard) { runners == 0 }
        if (idle && wants.all().isNotEmpty()) jobs.start(wantedBytes)
    }

    private val wantedBytes: Long
        get() {
            val wanted = wants.all()
            return features.features.value
                .filter { it.component in wanted }
                .sumOf { it.downloadBytes }
        }

    /** Call from the job [jobs] started: runs every wanted download, and returns once none is left. */
    suspend fun run() {
        synchronized(guard) { runners++ }
        drain()
    }

    /** The first download still wanted, which the job's notification names; null when none is. It may be waiting. */
    fun firstWanted(): Component? = wants.all().firstOrNull()

    /** Every component's download together. */
    val progress: Flow<ModelFetcher.Progress?> =
        features.features
            .map { all ->
                val each = all.mapNotNull { (it.state as? SmartFeatures.State.Downloading)?.progress }
                if (each.isEmpty()) null else ModelFetcher.Progress(each.sumOf { it.done }, each.sumOf { it.total })
            }.distinctUntilChanged()

    private suspend fun request(component: Component): Outcome<SmartFeatures.Download> {
        var end: CompletableDeferred<Outcome<SmartFeatures.Download>>? = null
        val pickedUp =
            synchronized(guard) {
                end = ends.computeIfAbsent(component) { CompletableDeferred() }
                wants.add(component)
                runners > 0
            }
        val waiting = checkNotNull(end)
        if (!pickedUp) jobs.start(wantedBytes)
        return waiting.await()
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

    private suspend fun runOne(component: Component) =
        lockOf(component).withLock {
            val run = currentCoroutineContext().job
            val registered = decisions.withLock { (component in wants.all()).also { if (it) running[component] = run } }
            // Another runner ended it, or it was cancelled before it started.
            if (!registered) return@withLock
            try {
                val gate = gateFor(component)
                var ended = features.download(component, gate)
                while (brokeOff(ended) && waitedForNetwork()) ended = features.download(component, gate)
                wants.remove(component)
                ends.remove(component)?.complete(Outcome.Ended(ended))
                features.tidy()
            } catch (e: CancellationException) {
                // Withdrawn, the caller learns it here; stopped with its job or the process, the next run resumes it.
                if (component !in wants.all()) ends.remove(component)?.complete(Outcome.Cancelled)
                throw e
            } catch (e: Exception) {
                log.error("model download failed", e)
                // Dropped, or every start would fail the same way again.
                wants.remove(component)
                ends.remove(component)?.complete(Outcome.Failed(e))
            } finally {
                running.remove(component, run)
            }
        }

    private fun gateFor(component: Component) =
        CommitGate { commit ->
            decisions.withLock {
                if (component !in wants.all()) throw CancellationException("Cancelled by the user")
                currentCoroutineContext().ensureActive()
                commit()
            }
        }

    /** False when the phone was online all along: the host is at fault, and the caller is told. */
    private suspend fun waitedForNetwork(): Boolean {
        if (online().first()) return false
        online().first { it }
        return true
    }

    private fun brokeOff(ended: SmartFeatures.Download): Boolean =
        ((ended as? SmartFeatures.Download.Failed)?.failure as? ModelFetcher.Outcome.Unreachable)?.resumable == true

    private suspend fun withdraw(withdrawn: Collection<Component>) {
        if (withdrawn.isEmpty()) return
        for (component in withdrawn) {
            decisions.withLock {
                wants.remove(component)
                running[component]?.cancel()
            }
            // Waits for any run to release staging before discarding it.
            lockOf(component).withLock {
                if (component !in wants.all()) {
                    features.discardPartial(component)
                    ends.remove(component)?.complete(Outcome.Cancelled)
                }
            }
        }
    }

    private fun lockOf(component: Component) = locks.computeIfAbsent(component) { Mutex() }
}
