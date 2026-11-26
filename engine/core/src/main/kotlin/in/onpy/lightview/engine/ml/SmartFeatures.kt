// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * The user's smart features on this phone, one [Component] at a time: what each is now,
 * downloading it, and removing it. A component is its base pack and the add-ons its plan
 * needs ([ModelCatalog.packsFor]): one consent and one download cover them all. The one place a component changes, so what the user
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
    /**
     * One component as the user sees it, with the [packs] this release offers, base pack
     * first. [missing] are its add-ons that aren't usable now (not installed, or broken): the
     * component works without them, and [download] fetches them alone. [kind] is what its
     * passes find.
     */
    data class Feature(
        val component: Component,
        val kind: AnalysisKind,
        val packs: List<ModelPack>,
        val state: State,
        val lastFailure: Download.Failed?,
        val missing: List<ModelPack>,
    ) {
        val pack: ModelPack get() = packs.first()

        /** Bytes to download for every pack, and what they take once installed. */
        val downloadBytes: Long get() = packs.sumOf { it.downloadBytes }
        val installedBytes: Long get() = packs.sumOf { it.installedBytes }
    }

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

    /** Packs whose intact files the runtime refused in this process. */
    private val unloadable = ConcurrentHashMap<String, String>()
    private val state = MutableStateFlow(read())

    val features: StateFlow<List<Feature>> = state.asStateFlow()

    /**
     * An add-on's trouble costs its pass, not the component, so only the base pack's shows as the
     * component's state.
     */
    fun unloadable(pack: ModelPack, reason: String) {
        if (!models.markBrokenIfDamaged(pack, reason)) unloadable[pack.id] = reason
        refresh()
    }

    private fun forgetUnloadable(component: Component) =
        catalog.packs.filter { it.component == component }.forEach { unloadable -= it.id }

    private fun usable(pack: ModelPack) = models.state(pack) is Models.State.On && !unloadable.containsKey(pack.id)

    private fun refresh() = state.update { read() }

    /**
     * Downloads and installs what [component] still lacks, in one progress: every pack when it
     * is off, else only its broken or missing packs (the add-ons alone when its base pack is
     * fine), or its base pack again when nothing lacks. A pack installed stays installed when
     * a later one fails. Cancelling the caller cancels the download and leaves what was
     * installed before it.
     */
    suspend fun download(component: Component): Download {
        val packs = catalog.packsFor(component)
        if (packs.any { it.licence.needsConsent } && !consented(component)) return Download.NeedsConsent
        if (!busy.add(component)) return Download.Busy
        try {
            failures -= component
            val wanted = packs.filterNot(::usable).ifEmpty { packs.take(1) }
            val total = wanted.sumOf { it.downloadBytes }
            progress[component] = ModelFetcher.Progress(0, total)
            refresh()
            var before = 0L
            for (pack in wanted) {
                val outcome =
                    fetcher.fetch(pack) {
                        // Each whole percent, not each buffer: the user sees no finer, and a
                        // refresh reads every component's files.
                        val seen = progress[component]
                        val now = ModelFetcher.Progress(before + it.done, total)
                        progress[component] = now
                        if (seen == null || seen.percent != now.percent) refresh()
                    }
                if (outcome is ModelFetcher.Outcome.Failure) {
                    return Download.Failed(outcome).also { failures[component] = it }
                }
                unloadable -= pack.id
                before += pack.downloadBytes
                changed()
            }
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
                store.forget(catalog.kindOf(component))
            }
            failures -= component
            forgetUnloadable(component)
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
            store.locked { store.forget(catalog.kindOf(component)) }
        } finally {
            busy -= component
        }
        changed()
        return true
    }

    private fun read(): List<Feature> =
        Component.entries.map { component ->
            val packs = catalog.packsFor(component)
            val state =
                progress[component]?.let { State.Downloading(it) }
                    ?: when (val installed = models.state(packs.first())) {
                        Models.State.Off -> State.Off
                        is Models.State.On -> unloadable[packs.first().id]?.let { State.Broken(it) } ?: State.On
                        is Models.State.Broken -> State.Broken(installed.reason)
                    }
            Feature(
                component,
                catalog.kindOf(component),
                packs,
                state,
                failures[component],
                packs.drop(1).filterNot(::usable),
            )
        }
}
