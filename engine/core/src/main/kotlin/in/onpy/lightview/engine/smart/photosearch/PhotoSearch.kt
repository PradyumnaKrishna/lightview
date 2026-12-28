// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.photosearch

import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.TextEncoder
import `in`.onpy.lightview.engine.models.orElse
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.analysis.Query
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.derived.ImageVectorStore
import `in`.onpy.lightview.engine.smart.derived.UnitVector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration

/** How well photos match words, for a search; [PhotoSearch] in the app, a table in tests. */
interface PhotoScores {
    /** Each content key whose score reaches [floor]; a [PhotoSearch.Scores.Ready] with none for blank words. */
    suspend fun scores(words: String, floor: Float = PhotoSearch.FLOOR): PhotoSearch.Scores

    /** Photos the image pass has still to encode: a query over the library, so asked once a search. */
    fun indexingLeft(): Int

    /** Opens what scoring needs ahead of a search, when it can. */
    suspend fun prepare()
}

/**
 * Photo search's part of a search: how well each photo matches words, through the text tower
 * compared with the active image set's vectors. [`in`.onpy.lightview.engine.browse.search.Search] decides
 * which words it sees and orders the results.
 *
 * The text tower is opened for a search ([prepare] opens it ahead) and closed after [idle] without
 * one, or at once on [release]. On a phone without memory for both towers it opens only once the
 * image encoder is closed, and the image pass waits until it closes ([Towers]).
 *
 * @param indexing until it is over, no picture is compared
 * @param releaseImage asks the Analysis stage to close an image encoder it keeps idle
 * @param scope where the idle close waits
 */
class PhotoSearch internal constructor(
    private val plans: AnalysisPlans,
    private val models: Models,
    private val runtime: ModelRuntime,
    private val features: SmartFeatures,
    private val images: ImageVectorStore,
    private val indexing: FirstIndexing,
    private val towers: Towers,
    private val releaseImage: () -> Unit,
    private val scope: CoroutineScope,
    private val idle: Duration = IDLE,
    private val log: Logger = Logger.None,
) : PhotoScores {
    sealed interface Scores {
        data class NotAvailable(val why: Why) : Scores

        /** Each content key's cosine, for those at or above the floor asked for; empty for no words. */
        data class Ready(val byContent: Map<String, Float>, val cost: Cost = Cost()) : Scores
    }

    /** Where scoring's time went: the text tower, reading the vectors when they weren't kept, and the dot products. */
    data class Cost(val encodeNanos: Long = 0, val readNanos: Long = 0, val scoreNanos: Long = 0) {
        operator fun plus(o: Cost) =
            Cost(
                encodeNanos + o.encodeNanos,
                readNanos + o.readNanos,
                scoreNanos + o.scoreNanos,
            )
    }

    /**
     * [NeedsDownload]: on, with its image pack, but its text pack not on this phone. [Indexing]: its first look at
     * the library isn't over.
     */
    enum class Why { Off, NeedsDownload, Downloading, CantLoad, Indexing }

    private class Open(
        val query: Query,
        val installedAt: Long,
        val tokenizer: SentencePiece,
        val encoder: TextEncoder,
        val hold: AutoCloseable?,
    )

    private val lock = Mutex()
    private var open: Open? = null

    private var closing: Job? = null

    private data class AskedKey(val set: ImageSet, val text: String, val floor: Float)

    private class Asked(val vector: UnitVector, val writes: Long, val scores: Map<String, Float>)

    /**
     * The last texts scored, so a search run again with the same words and other chips neither
     * encodes nor scores them again; a vector write scores them again, from the kept query vector.
     */
    private val asked =
        object : LinkedHashMap<AskedKey, Asked>(ASKED, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AskedKey, Asked>) = size > ASKED
        }

    override suspend fun scores(words: String, floor: Float): Scores =
        withContext(Dispatchers.IO) {
            unavailable()?.let { return@withContext Scores.NotAvailable(it) }
            // Lowercased, as the model was trained: the published tokenizer keeps case.
            val text = capped(words.lowercase().trim())
            val set = images.activeSet()
            if (text.isEmpty() || set == null) return@withContext Scores.Ready(emptyMap())
            val key = AskedKey(set, text, floor)
            // Counted before reading: a write meanwhile scores them again next time.
            val writes = images.writes()
            val kept = synchronized(asked) { asked[key] }
            if (kept != null && kept.writes == writes) {
                return@withContext Scores.Ready(kept.scores)
            }
            val started = System.nanoTime()
            val vector = kept?.vector ?: encode(set, text) ?: return@withContext Scores.NotAvailable(Why.CantLoad)
            val encoded = System.nanoTime()
            val vectors = images.vectors(set)
            val read = System.nanoTime()
            val scores = vectors.scores(vector, floor)
            synchronized(asked) { asked[key] = Asked(vector, writes, scores) }
            Scores.Ready(scores, Cost(encoded - started, read - encoded, System.nanoTime() - read))
        }

    override fun indexingLeft(): Int = indexing.left()

    /** Reads the vectors and opens the text tower ahead of a search, when Photo search is ready; nothing otherwise. */
    override suspend fun prepare() {
        withContext(Dispatchers.IO) {
            if (unavailable() != null) return@withContext
            val set = images.activeSet() ?: return@withContext
            launch { images.vectors(set) }
            val query = plans.queryFor(set) ?: return@withContext
            lock.withLock {
                closeLater()
                session(query)
            }
        }
    }

    /** Closes the text tower and lets the vectors go, once nobody can search. */
    suspend fun release() {
        synchronized(asked) { asked.clear() }
        images.drop()
        lock.withLock { close() }
    }

    private fun unavailable(): Why? {
        val feature = features.features.value.first { it.component == Component.PhotoSearch }
        return when (feature.state) {
            SmartFeatures.State.Off -> Why.Off
            is SmartFeatures.State.Downloading -> Why.Downloading
            is SmartFeatures.State.Broken -> Why.CantLoad
            SmartFeatures.State.On -> textUnavailable() ?: Why.Indexing.takeUnless { indexing.over() }
        }
    }

    private fun textUnavailable(): Why? {
        val query =
            images.activeSet()?.let { plans.queryFor(it) ?: return Why.CantLoad }
                ?: checkNotNull(plans.plan(Component.PhotoSearch).query)
        val pack = plans.catalog.packOf(query.encoder)
        return when (models.state(pack)) {
            Models.State.Off -> Why.NeedsDownload
            is Models.State.Broken -> Why.CantLoad
            is Models.State.On -> Why.CantLoad.takeUnless { features.usable(pack) }
        }
    }

    /** Null when the text tower won't open or run. */
    private suspend fun encode(set: ImageSet, words: String): UnitVector? {
        val query = plans.queryFor(set) ?: return null
        val raw =
            lock.withLock {
                closeLater()
                val session = session(query) ?: return null
                val ids = session.tokenizer.ids(words, query.encoder.text.length)
                session.encoder.encode(ids).orElse { failure ->
                    unloadable(query, failure.detail)
                    close()
                    return null
                }
            }
        return UnitVector.of(raw)?.first
    }

    /** Call under [lock]. */
    private suspend fun session(query: Query): Open? {
        val pack = plans.catalog.packOf(query.encoder)
        val installed = models.state(pack) as? Models.State.On ?: return null
        open?.let { if (it.query == query && it.installedAt == installed.installedAt) return it }
        close()
        if (!features.usable(pack)) return null
        val hold = towers.holdIfShort(query.models.sumOf { it.sessionBytes }, releaseImage)
        var opened: Open? = null
        try {
            opened = openTower(query, installed, hold)
        } finally {
            // Failed or thrown: the image pass must not wait for good.
            if (opened == null) hold?.close()
        }
        return opened
    }

    private fun openTower(query: Query, installed: Models.State.On, hold: AutoCloseable?): Open? {
        val tokenizer = SentencePiece.read(installed.files.getValue(Role.Tokenizer))
        val encoder = runtime.textEncoder(query.encoder, installed.files.getValue(Role.TextEncoder))
        if (tokenizer is Inferred.Done && encoder is Inferred.Done) {
            log.info("search: ${query.encoder.name} open${if (hold != null) ", the image pass waits" else ""}")
            return Open(query, installed.installedAt, tokenizer.value, encoder.value, hold).also { open = it }
        }
        (encoder as? Inferred.Done)?.value?.close()
        val detail = listOf(tokenizer, encoder).filterIsInstance<Inferred.Failure>().joinToString { it.detail }
        unloadable(query, detail)
        return null
    }

    private fun unloadable(query: Query, detail: String) {
        log.warn("search: ${query.encoder.name} won't run: $detail")
        features.unloadable(plans.catalog.packOf(query.encoder), detail)
    }

    /** Call under [lock]. */
    private fun close() {
        val session = open ?: return
        open = null
        session.encoder.close()
        session.hold?.close()
    }

    /** Call under [lock], before the tower is used: a close already waiting must not take it from under a search. */
    private fun closeLater() {
        closing?.cancel()
        closing =
            scope.launch {
                delay(idle.toMillis())
                lock.withLock { close() }
            }
    }

    companion object {
        /**
         * Cosine below which a photo isn't a match: on COCO it keeps 98.5% of exact caption matches
         * and about 80% of the photos a one-word query names, and lets 0.3% of unrelated photos through.
         */
        const val FLOOR = 0.08f

        /**
         * The floor among one person's or place's photos, already the right ones: on COCO
         * subsets it keeps 88% of the photos a short query names (73% at [FLOOR]) and lets 5.5% of
         * the others in, at the end of the ranking.
         */
        const val FILTER_FLOOR = 0.05f

        /**
         * A follow-up search tends to come within a minute or two, after a look through the results,
         * and opening again costs 1–6 s; meanwhile a phone without room for both towers holds its image
         * pass back, so the tower doesn't stay longer.
         */
        val IDLE: Duration = Duration.ofMinutes(2)

        /** Texts kept scored: two searches' worth, as a search asks at most three (two texts and the excluded words). */
        private const val ASKED = 6

        /**
         * Code points of words kept for the tokenizer, whose time grows with the square of the text and
         * runs under the tower's lock. The words have single spaces, so no piece is longer than the
         * model's 16 code points, and the 63 tokens kept end by code point 1,008: the rest can't count.
         */
        private const val MAX_CODE_POINTS = 1024

        private fun capped(words: String): String {
            val cut = MAX_CODE_POINTS.coerceAtMost(words.codePointCount(0, words.length))
            return words.substring(0, words.offsetByCodePoints(0, cut))
        }
    }
}
