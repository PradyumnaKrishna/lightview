// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.TransactionWithReturn
import `in`.onpy.lightview.engine.common.diskFullIn

/**
 * Says nothing about any item, so no attempt is counted against one.
 *
 * @property freeBytes null when a write failed first.
 */
data class StorageFull(val freeBytes: Long?, val detail: String)

/** Free bytes where the engine keeps its data. */
fun interface FreeSpace {
    fun availableBytes(): Long
}

/**
 * Background work pauses while fewer than [floorBytes] are free instead of filling the phone.
 * Nothing kept is ever deleted to make room: it cost bandwidth.
 */
class LocalStorage(private val freeSpace: FreeSpace, val floorBytes: Long = FLOOR_BYTES) {
    /** Null while at least [floorBytes] are free. */
    fun check(): StorageFull? {
        val free = freeSpace.availableBytes()
        return if (free >= floorBytes) null else StorageFull(free, "$free bytes free, below $floorBytes")
    }

    companion object {
        const val FLOOR_BYTES = 500_000_000L

        val Unchecked = LocalStorage({ Long.MAX_VALUE }, floorBytes = 0)

        fun fullIn(e: Throwable): StorageFull? =
            diskFullIn(e)
                // The class only: a message may hold a path, and paths name files.
                ?.let { StorageFull(freeBytes = null, detail = it.javaClass.simpleName) }
    }
}

/**
 * Keeps a disk-full failure visible to [LocalStorage.fullIn]: on `SQLITE_FULL` SQLite may roll back by
 * itself, and the driver's own ROLLBACK then fails and replaces the original exception.
 */
fun <T> Transacter.writing(body: TransactionWithReturn<T>.() -> T): T {
    var full: Throwable? = null
    try {
        return transactionWithResult {
            try {
                body()
            } catch (e: Throwable) {
                if (LocalStorage.fullIn(e) != null) full = e
                throw e
            }
        }
    } catch (e: Throwable) {
        val original = full ?: throw e
        if (original !== e) original.addSuppressed(e)
        throw original
    }
}
