// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Items are sent on the main thread, as Pigeon's event sinks need; one listener at a time. Flutter keeps listening
 * while the app is away, so collection stops then, leaving the cores to background analysis. Every stream gives
 * its current state when collected, so the app is up to date on return.
 */
internal class Streaming(private val scope: CoroutineScope) {
    private var job: Job? = null

    fun <T> start(flow: () -> Flow<T>, emit: (T) -> Unit, fail: (Throwable) -> Unit) {
        job?.cancel()
        job =
            scope.launch {
                ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    // The builder defers flow() (it may open the engine) onto IO too.
                    flow { emitAll(flow()) }
                        .flowOn(Dispatchers.IO)
                        .onEach(emit)
                        .catch { fail(it) }
                        .collect()
                }
            }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

/** The latest value at most once per [gapMs]: progress moves file by file, faster than a screen needs. */
internal fun <T> Flow<T>.paced(gapMs: Long = 250): Flow<T> =
    conflate().transform {
        emit(it)
        delay(gapMs)
    }

/**
 * Runs [work] off the main thread: the first engine call opens the databases, and many
 * engine calls touch files or the Keystore.
 */
internal suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }
