// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.CommitGate
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkRequests
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place a component changes, so what the user sees ([features]) and what analysis uses never disagree.
 *
 * @param wants downloads the user asked for that have not ended: what they fetched is kept for them.
 */
class SmartFeatures internal constructor(
    private val plans: AnalysisPlans,
    private val fetcher: ModelFetcher,
    private val store: DerivedStore,
    private val work: WorkRequests,
    private val wants: ModelWants,
) {
    private val models get() = fetcher.models

    /** [missing] are kept add-ons not usable now: the component works without them. */
    data class Feature(
        val component: Component,
        val kind: AnalysisKind,
        val packs: List<ModelPack>,
        val installedBytes: Long,
        val state: State,
        val lastFailure: Download.Failed?,
        val missing: List<ModelPack>,
    ) {
        val downloadBytes: Long get() = packs.sumOf { it.downloadBytes }
    }

    sealed interface State {
        data object Off : State

        data class Downloading(val progress: ModelFetcher.Progress) : State

        data object On : State

        data class Broken(val reason: String) : State
    }

    sealed interface Download {
        data object Installed : Download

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
    internal fun unloadable(pack: ModelPack, reason: String) {
        if (!models.markBrokenIfDamaged(pack, reason)) unloadable[pack.id] = reason
        refresh()
    }

    private fun forgetUnloadable(component: Component) =
        plans.catalog.packs
            .filter { it.component == component }
            .forEach { unloadable -= it.id }

    /** On, and not refused by the runtime in this process. */
    internal fun usable(pack: ModelPack) = models.state(pack) is Models.State.On && !unloadable.containsKey(pack.id)

    internal fun refresh() = state.update { read() }

    /** Why [download] would not start now, if it wouldn't. */
    internal fun downloadRefusal(component: Component): Download? = if (component in busy) Download.Busy else null

    /** Each pack installs only through [gate]. */
    internal suspend fun download(component: Component, gate: CommitGate = CommitGate.Open): Download {
        val packs = plans.packsFor(component)
        if (!busy.add(component)) return Download.Busy
        try {
            failures -= component
            val failure =
                fetch(packs.filterNot(::usable).ifEmpty { packs.take(1) }, gate) { progress[component] = it }
            return failure?.let { Download.Failed(it).also { failed -> failures[component] = failed } }
                ?: Download.Installed
        } finally {
            progress -= component
            busy -= component
            refresh()
        }
    }

    private suspend fun fetch(
        packs: List<ModelPack>,
        gate: CommitGate,
        shown: (ModelFetcher.Progress) -> Unit,
    ): ModelFetcher.Outcome.Failure? {
        val total = packs.sumOf { it.downloadBytes }
        var seen = ModelFetcher.Progress(0, total).also(shown)
        refresh()
        var before = 0L
        for (pack in packs) {
            val outcome =
                fetcher.fetch(pack, gate) {
                    // Each whole percent, not each buffer: the user sees no finer, and a
                    // refresh reads every component's files.
                    val now = ModelFetcher.Progress(before + it.done, total)
                    shown(now)
                    if (seen.percent != now.percent) refresh()
                    seen = now
                }
            if (outcome is ModelFetcher.Outcome.Failure) return outcome
            unloadable -= pack.id
            before += pack.downloadBytes
            work.ask(StageId.Analysis)
        }
        return null
    }

    /** Call when the engine opens, after [Models.cleanUp]. */
    internal fun tidy() {
        val used = (plans.components.flatMap(plans::packsFor) + wants.all().flatMap(plans::packsFor)).toSet()
        plans.catalog.packs.filterNot { it in used }.forEach { pack ->
            models.remove(pack)
            unloadable -= pack.id
        }
    }

    /** Call only while nothing fetches [component]. */
    internal fun discardPartial(component: Component) = plans.packsFor(component).forEach(models::discard)

    /** @return false while a download of it is under way. */
    internal suspend fun remove(component: Component): Boolean {
        if (!busy.add(component)) return false
        try {
            // Under the store's lock, so the Analysis stage can't write the kind's target back
            // between the files going and its results going.
            store.locked {
                models.remove(component)
                store.forget(plans.kindOf(component))
            }
            plans.catalog.packs
                .filter { it.component == component }
                .forEach(models::discard)
            failures -= component
            forgetUnloadable(component)
        } finally {
            busy -= component
            refresh()
        }
        work.ask(StageId.Analysis)
        return true
    }

    private fun read(): List<Feature> =
        plans.components.map { component ->
            val packs = plans.packsFor(component)
            val state =
                progress[component]?.let { State.Downloading(it) }
                    ?: when (val installed = models.state(packs.first())) {
                        Models.State.Off -> State.Off
                        is Models.State.On -> unloadable[packs.first().id]?.let { State.Broken(it) } ?: State.On
                        is Models.State.Broken -> State.Broken(installed.reason)
                    }
            Feature(
                component,
                plans.kindOf(component),
                packs,
                packs.sumOf(models::bytesOnDisk),
                state,
                failures[component],
                packs.drop(1).filterNot(::usable),
            )
        }
}
