// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * The user's smart features on this phone, one [Component] at a time: what each is now,
 * downloading it, and removing it. The one place a component changes, so what the user
 * sees ([features]) and what the Analysis stage uses never disagree.
 *
 * - A component needing consent ([ModelPack.Licence.needsConsent]) is downloaded only once
 *   the user accepted its licence on this phone ([consented]).
 * - One download or removal per component at a time; another asked meanwhile is [Download.Busy].
 * - [changed] hears every install and removal: the Analysis stage has work, or less.
 *
 * @param consented whether the user accepted [Component]'s licence on this phone.
 */
class SmartFeatures(
    private val catalog: ModelCatalog,
    private val models: Models,
    private val fetcher: ModelFetcher,
    private val store: DerivedStore,
    private val consented: (Component) -> Boolean,
    private val changed: () -> Unit,
) {
    /** One component as the user sees it, with the [pack] this release offers. */
    data class Feature(
        val component: Component,
        val pack: ModelPack,
        val state: State,
        val lastFailure: Download.Failed?,
    )

    /** What a component is now. */
    sealed interface State {
        data object Off : State

        data class Downloading(val progress: ModelFetcher.Progress) : State

        data object On : State

        data class Broken(val reason: String) : State
    }

    /** How a [download] ended. */
    sealed interface Download {
        data object Installed : Download

        data object NeedsConsent : Download

        data object Busy : Download

        data class Failed(val failure: ModelFetcher.Outcome.Failure) : Download
    }

    private val busy = ConcurrentHashMap.newKeySet<Component>()
    private val progress = ConcurrentHashMap<Component, ModelFetcher.Progress>()
    private val failures = ConcurrentHashMap<Component, Download.Failed>()

    /** Components whose intact files the runtime refused in this process, with why. */
    private val unloadable = ConcurrentHashMap<Component, String>()
    private val state = MutableStateFlow(read())

    val features: StateFlow<List<Feature>> = state.asStateFlow()

    /**
     * The Analysis stage found [component]'s model won't load or run ([reason]): broken on
     * disk when its files are damaged ([Models.markBrokenIfDamaged]), else broken for this
     * process, as the runtime refused files that match their pins. Either way the user sees
     * it can't load; downloading it again tries afresh.
     */
    fun unloadable(component: Component, reason: String) {
        if (!models.markBrokenIfDamaged(component, reason)) unloadable[component] = reason
        refresh()
    }

    private fun refresh() = state.update { read() }

    /**
     * Downloads and installs [component]'s pack, showing progress in [features]. Cancelling
     * the caller cancels the download and leaves the component as it was.
     */
    suspend fun download(component: Component): Download {
        val pack = catalog.packFor(component)
        if (pack.licence.needsConsent && !consented(component)) return Download.NeedsConsent
        if (!busy.add(component)) return Download.Busy
        try {
            failures -= component
            unloadable -= component
            progress[component] = ModelFetcher.Progress(0, pack.downloadBytes)
            refresh()
            val outcome =
                fetcher.fetch(pack) {
                    // Each whole percent, not each buffer: the user sees no finer, and a
                    // refresh reads every component's files.
                    val before = progress[component]
                    progress[component] = it
                    if (before == null || before.percent != it.percent) refresh()
                }
            if (outcome is ModelFetcher.Outcome.Failure) {
                return Download.Failed(outcome).also { failures[component] = it }
            }
            changed()
            return Download.Installed
        } finally {
            progress -= component
            busy -= component
            refresh()
        }
    }

    /**
     * Removes [component]'s model files and everything the Analysis stage found with them.
     * The user's choices (names given to people) are not touched.
     *
     * @return false when a download of it is under way: cancel that first.
     */
    fun remove(component: Component): Boolean {
        if (!busy.add(component)) return false
        try {
            // Under the store's lock, so the Analysis stage can't write the kind's target back
            // between the files going and its results going.
            store.locked {
                models.remove(component)
                store.forget(component.analysis)
            }
            failures -= component
            unloadable -= component
        } finally {
            busy -= component
            refresh()
        }
        changed()
        return true
    }

    /**
     * Forgets everything [component] found and finds it again from the kept previews, with
     * the models already here and no downloads: for when the user wants a fresh start. The
     * user's choices stay and are matched to what is found again. False while it downloads
     * or isn't on.
     */
    fun analyseAgain(component: Component): Boolean {
        if (models.state(component) !is Models.State.On || !busy.add(component)) return false
        try {
            store.locked { store.forget(component.analysis) }
        } finally {
            busy -= component
        }
        changed()
        return true
    }

    private fun read(): List<Feature> =
        catalog.packs.map { pack ->
            val component = pack.component
            val state =
                progress[component]?.let { State.Downloading(it) }
                    ?: when (val installed = models.state(component)) {
                        Models.State.Off -> State.Off
                        is Models.State.On -> unloadable[component]?.let { State.Broken(it) } ?: State.On
                        is Models.State.Broken -> State.Broken(installed.reason)
                    }
            Feature(component, pack, state, failures[component])
        }
}
