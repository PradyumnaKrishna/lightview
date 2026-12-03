// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.PeopleMode
import `in`.onpy.lightview.engine.ml.SmartFeatures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Held in the foreground ([OwnerTasks]) on the engine's scope, so downloads go on when the app leaves;
 * cancelled only by the user.
 */
class ModelDownloads internal constructor(
    private val features: SmartFeatures,
    private val tasks: OwnerTasks,
    private val scope: CoroutineScope,
) {
    private val downloads = ConcurrentHashMap<Component, Deferred<SmartFeatures.Download>>()
    private val changes = ConcurrentHashMap<Component, Deferred<SmartFeatures.ModeChange>>()

    suspend fun download(component: Component): Outcome<SmartFeatures.Download> =
        run(downloads, component) {
            tasks.during(
                "Downloading ${title(component)}",
                progressOf(component) {
                    (it.state as? SmartFeatures.State.Downloading)?.progress
                },
                ::percent,
            ) {
                features.download(component)
            }
        }

    suspend fun setMode(mode: PeopleMode): Outcome<SmartFeatures.ModeChange> {
        if (mode == PeopleMode.Standard) return Outcome.Ended(features.setMode(mode))
        val people = Component.People
        return run(changes, people) {
            features.setMode(mode) { fetch ->
                tasks.during(
                    "Downloading Most accurate",
                    progressOf(people) {
                        (it.modeChange as? SmartFeatures.Changing.Downloading)?.progress
                    },
                    ::percent,
                    fetch,
                )
            }
        }
    }

    /** Nothing a cancelled mode change fetched is kept. */
    fun cancel(component: Component) {
        downloads[component]?.cancel()
        changes[component]?.cancel()
    }

    sealed interface Outcome<out T> {
        data class Ended<T>(val value: T) : Outcome<T>

        data object Cancelled : Outcome<Nothing>
    }

    private suspend fun <T> run(
        running: ConcurrentHashMap<Component, Deferred<T>>,
        component: Component,
        block: suspend () -> T,
    ): Outcome<T> {
        val job =
            running.computeIfAbsent(component) {
                // Lazy, so it is in the map before it can end; it leaves however it ends, cancelled before starting too.
                scope
                    .async(start = CoroutineStart.LAZY) { block() }
                    .also { job -> job.invokeOnCompletion { running.remove(component, job) } }
            }
        job.start()
        return try {
            Outcome.Ended(job.await())
        } catch (e: CancellationException) {
            if (job.isCancelled) Outcome.Cancelled else throw e
        }
    }

    private fun progressOf(
        component: Component,
        of: (SmartFeatures.Feature) -> ModelFetcher.Progress?,
    ): Flow<ModelFetcher.Progress?> = features.features.map { all -> of(all.single { it.component == component }) }

    private fun percent(progress: ModelFetcher.Progress): String = "${progress.percent}%"

    /** Must match the wording the app's screens use. */
    private fun title(component: Component) =
        when (component) {
            Component.People -> "People"
            Component.PhotoSearch -> "Photo search"
        }
}
