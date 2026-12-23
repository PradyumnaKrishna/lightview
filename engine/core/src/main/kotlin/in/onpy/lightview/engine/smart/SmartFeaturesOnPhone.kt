// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisCounts
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** The smart features as the app reaches them: their states and downloads, People, and analysis's counts. */
class SmartFeaturesOnPhone internal constructor(
    val features: SmartFeatures,
    val downloads: ModelDownloads,
    val people: People,
    analysisCounts: AnalysisCounts,
    private val store: DerivedStore,
    private val models: Models,
    private val removed: () -> Unit,
) {
    private val modelsRecovered = AtomicBoolean()
    val counts: Flow<Map<PassId, PassCount>> = analysisCounts.changes()

    // A download asked for but not yet running would otherwise bring the component back.
    suspend fun remove(component: Component): Boolean =
        features.remove(component).also {
            if (it) {
                downloads.cancel(component)
                removed()
            }
        }

    internal val peopleOn: Boolean
        get() = features.features.value.any { it.component == Component.People && it.state == SmartFeatures.State.On }

    internal suspend fun recover(stoppedByUser: Boolean, saved: Flow<Analysis.Saved>, scope: CoroutineScope) {
        // What models no longer offered found stays; a new pack version re-derives once downloaded.
        // Once: a start tried again must not clean up under a download the first one resumed.
        if (modelsRecovered.compareAndSet(false, true)) {
            models.cleanUp()
            features.tidy()
            if (stoppedByUser) downloads.stoppedByUser()
        }
        // A catalog rebuild leaves its copy of what analysis did empty.
        store.mirror()
        scope.launch { saved.collect { features.refresh() } }
    }
}
