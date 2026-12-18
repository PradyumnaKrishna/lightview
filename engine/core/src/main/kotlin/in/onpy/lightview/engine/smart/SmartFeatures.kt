// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.CommitGate
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.ModelWant
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place a component changes, so what the user sees ([features]) and what analysis uses never disagree.
 *
 * @param wanted downloads the user asked for that have not ended: what they fetched is kept for them.
 */
class SmartFeatures(
    private val catalog: ModelCatalog,
    private val models: Models,
    private val fetcher: ModelFetcher,
    private val store: DerivedStore,
    private val consented: (Component) -> Boolean,
    private val changed: () -> Unit,
    private val mode: () -> PeopleMode,
    private val commit: suspend (PeopleMode) -> Unit,
    private val capable: Capable,
    private val wanted: () -> Collection<ModelWant<*>> = { emptyList() },
) {
    /** [missing] are kept add-ons not usable now: the component works without them. */
    data class Feature(
        val component: Component,
        val kind: AnalysisKind,
        val packs: List<ModelPack>,
        val installedBytes: Long,
        val state: State,
        val lastFailure: Download.Failed?,
        val missing: List<ModelPack>,
        val mode: PeopleMode?,
        val offered: Boolean,
        val accurateBytes: Long,
        val modeChange: Changing?,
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

        data object NeedsConsent : Download

        data object Busy : Download

        data class Failed(val failure: ModelFetcher.Outcome.Failure) : Download
    }

    sealed interface ModeChange {
        data object Done : ModeChange

        data object NeedsConsent : ModeChange

        data object Busy : ModeChange

        data object NotOffered : ModeChange

        data object NotOn : ModeChange

        data class Failed(val failure: ModelFetcher.Outcome.Failure) : ModeChange
    }

    sealed interface Changing {
        val to: PeopleMode

        data class Downloading(override val to: PeopleMode, val progress: ModelFetcher.Progress) : Changing

        /** [updating]: the active comparer is an older file of [to]'s own model. */
        data class Switching(override val to: PeopleMode, val facesLeft: Int, val faces: Int, val updating: Boolean) :
            Changing

        data class Failed(override val to: PeopleMode, val failure: ModelFetcher.Outcome.Failure) : Changing
    }

    companion object {
        /**
         * Busy seconds from benches on a low-end tablet and a mid-range phone (background, r50 under
         * XNNPACK), scaled by what People's first pass found so far.
         */
        fun accurateSeconds(photos: Int, photosDone: Int, gatedPhotos: Int?, facesFound: Int): Long {
            val scale = if (photosDone > 0) photos.toDouble() / photosDone else 0.0
            val gated = gatedPhotos?.takeIf { photosDone > 0 }?.let { it * scale } ?: (photos * GATED_SHARE)
            val faces = if (photosDone > 0) facesFound * scale else photos * FACES_PER_PHOTO
            return (gated * SECONDS_PER_GATED_PHOTO + faces * SECONDS_PER_FACE).toLong()
        }

        private const val GATED_SHARE = 0.608
        private const val SECONDS_PER_GATED_PHOTO = 2.1
        private const val SECONDS_PER_FACE = 0.75
        private const val FACES_PER_PHOTO = 1.79
    }

    private val busy = ConcurrentHashMap.newKeySet<Component>()
    private val progress = ConcurrentHashMap<Component, ModelFetcher.Progress>()
    private val failures = ConcurrentHashMap<Component, Download.Failed>()

    @Volatile private var modeDownload: Changing.Downloading? = null

    @Volatile private var modeFailure: Changing.Failed? = null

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

    /** On, and not refused by the runtime in this process. */
    fun usable(pack: ModelPack) = models.state(pack) is Models.State.On && !unloadable.containsKey(pack.id)

    fun refresh() = state.update { read() }

    /** Standard's packs too, so going back to it fetches nothing. */
    private fun kept(component: Component): List<ModelPack> =
        (catalog.packsFor(component) + catalog.packsFor(component, mode())).distinct()

    /** Why [download] would not start now, if it wouldn't. */
    fun downloadRefusal(component: Component): Download? =
        when {
            kept(component).any { it.licence.needsConsent } && !consented(component) -> Download.NeedsConsent
            component in busy -> Download.Busy
            else -> null
        }

    /** Each pack installs only through [gate]. */
    suspend fun download(component: Component, gate: CommitGate = CommitGate.Open): Download {
        val packs = kept(component)
        downloadRefusal(component)?.let { return it }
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
            changed()
        }
        return null
    }

    /** Why [setMode] would not start now, if it wouldn't. */
    fun modeRefusal(to: PeopleMode): ModeChange? {
        val packs = catalog.packsFor(Component.People, to)
        return when {
            to == PeopleMode.MostAccurate && !capable.capable() -> ModeChange.NotOffered
            packs.any { it.licence.needsConsent } && !consented(Component.People) -> ModeChange.NeedsConsent
            Component.People in busy -> ModeChange.Busy
            to == PeopleMode.MostAccurate && !usable(packs.first()) -> ModeChange.NotOn
            else -> null
        }
    }

    /**
     * In two steps: fetching the packs [to] lacks, which a later call resumes while it is [wanted], then
     * committing it, through [gate], once every pack is on. A failed or cancelled fetch leaves the mode
     * as it was. Standard is committed at once: its comparer is one every face has.
     */
    suspend fun setMode(to: PeopleMode, gate: CommitGate = CommitGate.Open): ModeChange {
        val people = Component.People
        modeRefusal(to)?.let { return it }
        val packs = catalog.packsFor(people, to)
        if (!busy.add(people)) return ModeChange.Busy
        try {
            // Again once busy: a removal may have ended in between.
            if (to == PeopleMode.MostAccurate && !usable(packs.first())) return ModeChange.NotOn
            modeFailure = null
            val missing = if (to == PeopleMode.Standard || to == mode()) emptyList() else packs.filterNot(::usable)
            val failure =
                if (missing.isEmpty()) null else fetch(missing, gate) { modeDownload = Changing.Downloading(to, it) }
            modeDownload = null
            if (failure != null) {
                modeFailure = Changing.Failed(to, failure)
                return ModeChange.Failed(failure)
            }
            if (to != mode()) {
                // The last hashes can't be interrupted, so a cancel that came during them ends it here.
                currentCoroutineContext().ensureActive()
                // Not cancellable: a cancel after the commit would leave the mode without its packs once
                // tidy ran. Committed before the store changes, so a process ending in between leaves
                // the Analysis stage to switch and drop under the committed mode.
                gate.enter(final = true) {
                    withContext(NonCancellable) {
                        commit(to)
                        val plan = catalog.plan(people, to)
                        store.locked {
                            plan.comparer?.let { store.switchComparer(it.key) }
                            store.dropComparersBut(plan.comparers)
                        }
                        changed()
                    }
                }
            }
            return ModeChange.Done
        } finally {
            modeDownload = null
            tidy()
            busy -= people
            refresh()
        }
    }

    /** A phone whose memory reads lower now must not be left in a mode it can't leave. */
    suspend fun leaveUnofferedMode() {
        if (mode() == PeopleMode.MostAccurate && !capable.capable()) setMode(PeopleMode.Standard)
    }

    /** Call when the engine opens, after [Models.cleanUp]. */
    fun tidy() {
        val used = (catalog.components.flatMap(::kept) + wanted().flatMap(::packs)).toSet()
        catalog.packs.filterNot { it in used }.forEach { pack ->
            models.remove(pack)
            unloadable -= pack.id
        }
    }

    /** The packs [want] fetches, if they aren't on yet. */
    fun packs(want: ModelWant<*>): List<ModelPack> =
        when (want) {
            is ModelWant.Turn -> kept(want.component)
            is ModelWant.Mode -> catalog.packsFor(Component.People, want.to) - kept(Component.People).toSet()
        }

    /** Call only while nothing fetches [want]. */
    fun discardPartial(want: ModelWant<*>) = packs(want).forEach(models::discard)

    /** @return false while a download or mode change of it is under way. */
    suspend fun remove(component: Component): Boolean {
        if (!busy.add(component)) return false
        try {
            // Before the files go: a process ending in between must not leave Most accurate
            // committed for a People turned off.
            if (component == Component.People) {
                modeFailure = null
                commit(PeopleMode.Standard)
            }
            // Under the store's lock, so the Analysis stage can't write the kind's target back
            // between the files going and its results going.
            store.locked {
                models.remove(component)
                store.forget(catalog.kindOf(component))
            }
            catalog.packs.filter { it.component == component }.forEach(models::discard)
            failures -= component
            forgetUnloadable(component)
        } finally {
            busy -= component
            refresh()
        }
        changed()
        return true
    }

    private fun read(): List<Feature> =
        catalog.components.map { component ->
            val packs = catalog.packsFor(component, mode())
            val kept = kept(component)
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
                kept.sumOf(models::bytesOnDisk),
                state,
                failures[component],
                kept.drop(1).filterNot(::usable),
                mode().takeIf { component == Component.People },
                component == Component.People && capable.capable(),
                if (component == Component.People) accurateOnly().sumOf { it.downloadBytes } else 0,
                if (component == Component.People) changing(packs) else null,
            )
        }

    private fun accurateOnly() =
        catalog.packsFor(Component.People, PeopleMode.MostAccurate) - catalog.packsFor(Component.People).toSet()

    private fun changing(packs: List<ModelPack>): Changing? {
        modeDownload?.let { return it }
        val committed = mode()
        val comparer = catalog.plan(Component.People, committed).comparer?.key
        val active = store.activeComparer()
        if (comparer != null && active != null && active != comparer && packs.all(::usable)) {
            return Changing.Switching(
                committed,
                store.facesLacking(comparer),
                store.faceCount(),
                updating = active.model == comparer.model,
            )
        }
        return modeFailure
    }
}
