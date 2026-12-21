// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis
import `in`.onpy.lightview.engine.smart.Capable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the invariant that Photo search's two towers are never open together when the text tower needs
 * the memory alone: the image encoder opens only under a lease, and the text tower, which someone is
 * waiting for, holds new leases back and waits for the open ones to end before it opens.
 *
 * @param roomForBoth whether this phone may hold both towers at once, before headroom is checked
 */
internal class Towers(
    private val roomForBoth: Capable = Capable { true },
    private val phone: PhoneLoad = PhoneLoad.Idle,
) {
    private val leases = MutableStateFlow(0)

    @Volatile
    var textHolds = false
        private set

    /** Null while the text tower holds the memory; closing it ends the lease. */
    @Synchronized
    fun lease(): AutoCloseable? {
        if (textHolds) return null
        leases.value++
        return once { synchronized(this) { leases.value-- } }
    }

    /**
     * Null when the text tower, needing [bytes], fits beside an image encoder. Otherwise holds new leases
     * back and suspends until no image encoder is open, [release] asking those kept idle to close;
     * closing the hold lets the image pass open again.
     */
    suspend fun holdIfShort(bytes: Long, release: () -> Unit): AutoCloseable? {
        if (roomForBoth.capable() && phone.memory().headroomBytes >= bytes + Analysis.MEMORY_MARGIN) return null
        synchronized(this) { textHolds = true }
        val hold = once { synchronized(this) { textHolds = false } }
        try {
            release()
            leases.first { it == 0 }
        } catch (e: Throwable) {
            // Cancelled while waiting: the image pass must not wait for good.
            hold.close()
            throw e
        }
        return hold
    }

    private fun once(action: () -> Unit): AutoCloseable {
        val done = AtomicBoolean()
        return AutoCloseable { if (done.compareAndSet(false, true)) action() }
    }
}
