// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * `Timeline` and `PeopleFaces` resolve a person's ID through it, so a page opened under an old ID keeps its
 * person; group IDs are never given again, so a refresh leaves it. A [read] never sees a change half made.
 */
class PersonMoves {
    private val to = HashMap<String, String>()

    @PublishedApi internal val lock = ReentrantReadWriteLock()

    @PublishedApi internal val written = MutableStateFlow(0L)

    val changes: StateFlow<Long> = written.asStateFlow()

    @PublishedApi
    internal inline fun <T> write(change: () -> T): T =
        lock.write {
            try {
                change()
            } finally {
                written.value++
            }
        }

    internal fun add(from: String, into: String) = synchronized(to) { to[from] = into }

    internal fun remove(from: Collection<String>) = synchronized(to) { to.keys.removeAll(from.toSet()) }

    internal fun resolve(id: String): String = synchronized(to) { follow(id) }

    /** [block] must not change people: a read can't become a write. */
    internal fun <T> read(block: (moves: Map<String, String>, changes: Long) -> T): T =
        lock.read {
            val moves = synchronized(to) { to.keys.associateWith(::follow) }
            block(moves, written.value)
        }

    private fun follow(id: String): String {
        var at = id
        // Bounded, so a loop (a bug) can't hang a page's read.
        repeat(to.size) { at = to[at] ?: return at }
        return at
    }
}
