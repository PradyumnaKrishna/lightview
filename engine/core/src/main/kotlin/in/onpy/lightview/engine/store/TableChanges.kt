// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.store

import app.cash.sqldelight.Query
import java.util.concurrent.atomic.AtomicLong

/** Sees only writes made through the same database object, which every writer in the engine uses. */
class TableChanges(vararg queries: Query<*>) {
    private val changes = AtomicLong()

    init {
        // The queries are kept by the driver's listener list for as long as this lives.
        queries.forEach { it.addListener { changes.incrementAndGet() } }
    }

    val count: Long get() = changes.get()
}

/**
 * The last value [compute] gave, kept while it is asked for with an equal key: for counts
 * asked at every step of the pipeline, keyed by the [TableChanges] they read. Two threads
 * asking at once may both compute; either answer is right.
 */
class Memo<K, V>(private val compute: (K) -> V) {
    @Volatile private var last: Pair<K, V>? = null

    operator fun get(key: K): V {
        last?.let { (k, v) -> if (k == key) return v }
        return compute(key).also { last = key to it }
    }
}
