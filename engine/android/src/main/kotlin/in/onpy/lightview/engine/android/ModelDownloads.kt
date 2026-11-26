// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.SmartFeatures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Model downloads as the user's own work: started by a tap, held in the foreground with
 * the running-work notification ([OwnerTasks]), going on when the app leaves, and
 * cancelled only by the user ([cancel]). What a download does is [SmartFeatures]'s.
 *
 * @param scope where downloads run: the engine's, so they outlive the screen that asked.
 */
class ModelDownloads internal constructor(
    private val features: SmartFeatures,
    private val tasks: OwnerTasks,
    private val scope: CoroutineScope,
) {
    private val running = ConcurrentHashMap<Component, Deferred<SmartFeatures.Download>>()

    /**
     * Starts downloading [component], or joins the download already under way, and waits
     * for its outcome. A download the user cancelled ends as [Cancelled].
     */
    suspend fun download(component: Component): Outcome {
        val job =
            running.computeIfAbsent(component) {
                // Lazy, so it is in the map before it can end; it leaves however it ends, cancelled before starting too.
                scope
                    .async(start = CoroutineStart.LAZY) {
                        tasks.during("Downloading ${title(component)}", progressOf(component), ::percent) {
                            features.download(component)
                        }
                    }.also { job -> job.invokeOnCompletion { running.remove(component, job) } }
            }
        job.start()
        return try {
            Outcome.Ended(job.await())
        } catch (e: CancellationException) {
            if (job.isCancelled) Outcome.Cancelled else throw e
        }
    }

    /** Cancels [component]'s download, if one runs; a pack already installed stays, the one being fetched is not kept. */
    fun cancel(component: Component) {
        running[component]?.cancel()
    }

    /** How a [download] ended for its caller. */
    sealed interface Outcome {
        data class Ended(val download: SmartFeatures.Download) : Outcome

        data object Cancelled : Outcome
    }

    private fun progressOf(component: Component) =
        features.features.map { all ->
            (all.single { it.component == component }.state as? SmartFeatures.State.Downloading)?.progress
        }

    private fun percent(progress: ModelFetcher.Progress): String = "${progress.percent}%"

    /** The feature's name, for the notification: the same words the app's screens use. */
    private fun title(component: Component) =
        when (component) {
            Component.People -> "People"
            Component.PhotoSearch -> "Photo search"
        }
}
