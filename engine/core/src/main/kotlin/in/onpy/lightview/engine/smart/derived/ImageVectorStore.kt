// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.DerivedQueries
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.ModelKey
import `in`.onpy.lightview.engine.smart.analysis.ImageSet
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.derived.DerivedStore.Record
import `in`.onpy.lightview.engine.smart.derived.DerivedStore.Result
import java.util.concurrent.atomic.AtomicLong

/** Image vectors as Photo search reads them. Writes hold [lock], the derived store's monitor; [switch] takes it. */
internal class ImageVectorStore(
    private val q: DerivedQueries,
    private val catalog: CatalogDatabase,
    private val lock: Any,
) {
    /**
     * One set's vectors, as search reads them, kept in step with every write to them: a search
     * scores the whole set, and reading it costs more than scoring it.
     */
    class Vectors internal constructor(internal val set: ImageSet) {
        private val keys = ArrayList<String>()
        private val vectors = ArrayList<ByteArray>()
        private var scales = FloatArray(0)
        private val at = HashMap<String, Int>()

        @Synchronized
        internal fun put(key: String, vector: ByteArray, scale: Float) {
            val i = at[key]
            if (i != null) {
                vectors[i] = vector
                scales[i] = scale
                return
            }
            at[key] = keys.size
            if (keys.size == scales.size) scales = scales.copyOf(maxOf(64, scales.size * 2))
            scales[keys.size] = scale
            keys += key
            vectors += vector
        }

        @Synchronized
        internal fun remove(key: String) {
            val i = at.remove(key) ?: return
            val last = keys.lastIndex
            if (i != last) {
                keys[i] = keys[last]
                vectors[i] = vectors[last]
                scales[i] = scales[last]
                at[keys[i]] = i
            }
            keys.removeAt(last)
            vectors.removeAt(last)
        }

        /** Cosines with [query], at [floor] or above, by content key. */
        @Synchronized
        fun scores(query: UnitVector, floor: Float): Map<String, Float> {
            val q = query.values
            val scores = HashMap<String, Float>()
            for (n in keys.indices) {
                val score = Int8Vector.dot(vectors[n], q) * scales[n]
                if (score >= floor) scores[keys[n]] = score
            }
            return scores
        }
    }

    /** Held strongly (about 43 MB for 50,000 photos) while search may use them ([drop]). */
    private val vectorsLock = Any()
    private var imageVectors: Vectors? = null
    private val imageWrites = AtomicLong()

    fun drop() = synchronized(vectorsLock) { imageVectors = null }

    /** Counts every change to image vectors: scores worked out before a change may be out of date. */
    fun writes(): Long = imageWrites.get()

    /** [set]'s vectors, read from the database only when they aren't kept. */
    fun vectors(set: ImageSet): Vectors =
        synchronized(vectorsLock) {
            // Read under the lock that writes take to apply themselves, so none is missed or applied twice.
            imageVectors?.takeIf { it.set == set } ?: Vectors(set).also { kept ->
                q.imageVectorsOfSet(set.encoder.value, set.version).executeAsList().forEach {
                    kept.put(it.content_key, it.vector, it.scale.toFloat())
                }
                imageVectors = kept
            }
        }

    /** The set search reads; null until any photo was encoded. */
    fun activeSet(): ImageSet? =
        q.activeImageSet().executeAsOneOrNull()?.let { ImageSet(ModelKey(it.encoder), it.version) }

    /** Whether every photo was looked at once; a set that replaces another starts complete, so it stays so. */
    val covered: Boolean get() = q.imageCovered().executeAsOne()

    /** @return false while no photo was encoded yet. */
    fun cover(): Boolean =
        synchronized(lock) {
            q.coverImages()
            covered
        }

    /**
     * Makes [pass]'s set active once it is complete, as [DerivedStore.switchComparer] does for faces, and
     * drops sets neither active nor [pass]'s. Complete: [pass] is the image target, no photo is open for
     * it, and every photo with another set's vector has [pass]'s or is finished for it, so an empty catalog
     * being rebuilt isn't taken for a finished one.
     */
    fun switch(pass: Pass.Encode) {
        synchronized(lock) {
            val target = pass.set
            val active = activeSet() ?: return
            if (active != target && complete(pass)) {
                q.switchImageSet(target.encoder.value, target.version)
                drop()
            }
            val kept = setOf(activeSet(), target)
            q
                .imageSets()
                .executeAsList()
                .map { ImageSet(ModelKey(it.encoder), it.version) }
                .filter { it !in kept }
                .forEach { q.dropImageSet(it.encoder.value, it.version) }
        }
    }

    private fun complete(pass: Pass.Encode): Boolean {
        val analysis = catalog.analysisQueries
        val (encoder, version) = pass.set
        val current =
            analysis.analysisTargets().executeAsList().any {
                it.pass == pass.id.value && it.derivation == pass.derivation
            }
        if (!current || analysis.openOfKindWith(encoder.value).executeAsList().isNotEmpty()) return false
        return finishedFor(catalog, encoder, q.imageContentLacking(encoder.value, version).executeAsList())
    }

    fun applied(records: List<Record>, encoded: Map<String, Pair<ByteArray, Float>>) {
        check(Thread.holdsLock(lock))
        if (records.any { it.result.kind == AnalysisKind.Image }) {
            synchronized(vectorsLock) {
                imageVectors?.let { kept ->
                    for ((key, _, _, result) in records) {
                        when {
                            result is Result.Image && result.set == kept.set -> {
                                val (bytes, scale) = encoded.getValue(key)
                                kept.put(key, bytes, scale)
                            }

                            result is Result.Failed && result.set == kept.set -> {
                                kept.remove(key)
                            }
                        }
                    }
                }
            }
            imageWrites.incrementAndGet()
        }
    }

    fun removed(contentKeys: Collection<String>) {
        check(Thread.holdsLock(lock))
        synchronized(vectorsLock) { imageVectors?.let { kept -> contentKeys.forEach(kept::remove) } }
        imageWrites.incrementAndGet()
    }

    fun forgotten() {
        check(Thread.holdsLock(lock))
        drop()
        imageWrites.incrementAndGet()
    }
}
