// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Where people went this session: a group the user changed became a person, and people were
 * merged into another. [People] keeps it with the mirror, and its undo takes a move back with
 * the rest; `Library` resolves a person's ID through it, so a page opened under an old ID keeps
 * its person. A refresh leaves it: group IDs are never given again.
 *
 * A [read] never sees a change half made: a change [write]s the moves and the mirror's rows as
 * one, and a read it overlapped runs again.
 */
class PersonMoves {
    private val to = HashMap<String, String>()

    /** Odd while a change writes. */
    @PublishedApi internal val version = AtomicLong()

    @PublishedApi internal val written = MutableStateFlow(0L)

    val changes: StateFlow<Long> = written.asStateFlow()

    @PublishedApi
    internal inline fun <T> write(change: () -> T): T {
        version.incrementAndGet()
        try {
            return change()
        } finally {
            written.value = version.incrementAndGet()
        }
    }

    internal fun add(from: String, into: String) = synchronized(to) { to[from] = into }

    internal fun remove(from: Collection<String>) = synchronized(to) { to.keys.removeAll(from.toSet()) }

    fun resolve(id: String): String = synchronized(to) { follow(id) }

    /**
     * Runs [block] with every moved ID and where it is now, and the [changes] count they hold,
     * again until no change overlapped it, so what [block] reads of the mirror and the moves agree.
     */
    fun <T> read(block: (moves: Map<String, String>, changes: Long) -> T): T {
        while (true) {
            val at = version.get()
            if (at % 2 == 0L) {
                val moves = synchronized(to) { to.keys.associateWith(::follow) }
                val result = block(moves, at)
                if (version.get() == at) return result
            } else {
                Thread.sleep(1)
            }
        }
    }

    private fun follow(id: String): String {
        var at = id
        // Bounded, so a loop (a bug) can't hang a page's read.
        repeat(to.size) { at = to[at] ?: return at }
        return at
    }
}
