// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place a component changes, so what the user sees ([features]) and what analysis uses never
 * disagree. Packs neither Standard nor the committed mode runs are removed ([tidy]); Standard's stay
 * while People is on, so going back to it downloads nothing.
 *
 * @param commit keeps People's mode; [mode] gives it from when it returns.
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
    private val capable: () -> Boolean,
) {
    /**
     * One component as the user sees it, with the [packs] its committed mode uses, base pack
     * first. [missing] are the add-ons it keeps (Standard's and the mode's) that aren't usable
     * now (not installed, or broken): the component works without them, and [download] fetches
     * them alone. [installedBytes] is what every pack it keeps takes on disk now. [kind] is
     * what its passes find.
     *
     * For People only: [mode] is the committed one; [offered] whether Most accurate is offered
     * here; [accurateBytes] what Most accurate's own packs download, and [accurateInstalledBytes]
     * what those installed take on disk (switching back removes them); [modeChange] a change
     * under way or the last one that failed, else null.
     */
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
        val accurateInstalledBytes: Long,
        val modeChange: Changing?,
    ) {
        val pack: ModelPack get() = packs.first()

        /** Bytes to download for every pack. */
        val downloadBytes: Long get() = packs.sumOf { it.downloadBytes }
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

    sealed interface ModeChange {
        /** The mode is committed. */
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
         * Most accurate's first full run over [photos], as busy seconds on a phone it is offered on:
         * det_10g on the photos the gate lets through, then r50 on every face. What People's first
         * pass found on the [photosDone] it has done is scaled to [photos]: [facesFound], and
         * [gatedPhotos] it let through (null when the refining pass isn't counted, as its finder
         * isn't installed). Before it has done any, and for the gate without a count, the bench's
         * rates are used. The costs are the benches' (a mid-range phone and tablet, in the background, r50
         * under XNNPACK) until real rates are measured.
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

    private fun usable(pack: ModelPack) = models.state(pack) is Models.State.On && !unloadable.containsKey(pack.id)

    fun refresh() = state.update { read() }

    /** Standard's packs too, so going back to it fetches nothing. */
    private fun kept(component: Component): List<ModelPack> =
        (catalog.packsFor(component) + catalog.packsFor(component, mode())).distinct()

    /**
     * Downloads and installs what [component] still lacks of the packs it keeps, in one
     * progress: every pack when it is off, else only its broken or missing packs (the add-ons
     * alone when its base pack is fine), or its base pack again when nothing lacks. A pack installed stays installed when
     * a later one fails. Cancelling the caller cancels the download and leaves what was
     * installed before it.
     */
    suspend fun download(component: Component): Download {
        val packs = kept(component)
        if (packs.any { it.licence.needsConsent } && !consented(component)) return Download.NeedsConsent
        if (!busy.add(component)) return Download.Busy
        try {
            failures -= component
            val failure =
                fetch(packs.filterNot(::usable).ifEmpty { packs.take(1) }) { progress[component] = it }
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
        shown: (ModelFetcher.Progress) -> Unit,
    ): ModelFetcher.Outcome.Failure? {
        val total = packs.sumOf { it.downloadBytes }
        var seen = ModelFetcher.Progress(0, total).also(shown)
        refresh()
        var before = 0L
        for (pack in packs) {
            val outcome =
                fetcher.fetch(pack) {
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

    /**
     * Most accurate is committed only once every pack is on, so a failed or cancelled download leaves the
     * mode as it was. Once downloaded, cancelling no longer stops the change.
     */
    suspend fun setMode(
        to: PeopleMode,
        fetching: suspend (suspend () -> ModelFetcher.Outcome.Failure?) -> ModelFetcher.Outcome.Failure? = { it() },
    ): ModeChange {
        val people = Component.People
        if (to == PeopleMode.MostAccurate && !capable()) return ModeChange.NotOffered
        val packs = catalog.packsFor(people, to)
        if (packs.any { it.licence.needsConsent } && !consented(people)) return ModeChange.NeedsConsent
        if (!busy.add(people)) return ModeChange.Busy
        try {
            if (to == PeopleMode.MostAccurate && !usable(packs.first())) return ModeChange.NotOn
            modeFailure = null
            // Going back to Standard fetches nothing: its packs stay while People is on.
            val wanted = if (to == PeopleMode.Standard || to == mode()) emptyList() else packs.filterNot(::usable)
            val shown = { progress: ModelFetcher.Progress -> modeDownload = Changing.Downloading(to, progress) }
            val failure = if (wanted.isEmpty()) null else fetching { fetch(wanted, shown) }
            modeDownload = null
            if (failure != null) {
                modeFailure = Changing.Failed(to, failure)
                return ModeChange.Failed(failure)
            }
            if (to != mode()) {
                // Not cancellable: a cancel after the commit would leave the mode without its packs once
                // tidy ran. Committed before the store changes, so a process ending in between leaves
                // the Analysis stage to switch and drop under the committed mode.
                withContext(NonCancellable) {
                    commit(to)
                    val plan = catalog.plan(people, to)
                    store.locked {
                        plan.comparer?.let { store.switchComparer(it.key) }
                        store.dropComparersBut(comparersOf(plan))
                    }
                    changed()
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

    private fun comparersOf(plan: Plan): Set<ModelKey> =
        plan.passes
            .flatMap { it.models }
            .filter { it.role == Role.FaceEmbedder }
            .mapTo(HashSet()) { it.key }

    /** Call when the engine opens: a phone whose memory reads lower now must not be left in a mode it can't leave. */
    suspend fun leaveUnofferedMode() {
        if (mode() == PeopleMode.MostAccurate && !capable()) setMode(PeopleMode.Standard)
    }

    /** Call when the engine opens, after [Models.cleanUp]. */
    fun tidy() {
        val used = Component.entries.flatMap(::kept).toSet()
        catalog.packs.filterNot { it in used }.forEach { pack ->
            models.remove(pack)
            unloadable -= pack.id
        }
    }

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
        Component.entries.map { component ->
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
                component == Component.People && capable(),
                if (component == Component.People) accurateOnly().sumOf { it.downloadBytes } else 0,
                if (component == Component.People) accurateOnly().sumOf(models::bytesOnDisk) else 0,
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
