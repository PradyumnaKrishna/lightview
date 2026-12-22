// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.parsedOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Written before anything is deleted, and stays: no device puts the library back, joins or writes
 * to it once it is listed. Plain and unsigned, so a user who lost the recovery key can write it;
 * one forged only stops sync, as deleting the files would.
 */
class Deletion(val libraryId: String, val device: String?) {
    companion object {
        const val PREFIX = "deleted-"

        /** A mark holds a few hundred bytes; its body past this is not read. */
        const val MOST = 4L shl 10

        /** Drive has HTTP batch requests; parallel single deletes are simpler and resume as well. */
        private const val PARALLEL = 8

        fun libraryOf(name: String): String? =
            name.removePrefix(PREFIX).takeIf {
                name.startsWith(PREFIX) &&
                    it.isNotEmpty()
            }

        fun write(data: AppData, libraryId: String, device: String, at: Instant): String =
            data.create(
                PREFIX + libraryId,
                JSONObject()
                    .put("library", libraryId)
                    .put("device", device)
                    .put("at", at.toString())
                    .toString()
                    .toByteArray(),
            )

        /**
         * The keys (epochs and cards) go last, so a device that hasn't met the mark can still tell
         * its library from one half gone. Lists again until only marks are left.
         */
        fun deleteAll(data: AppData, onLeft: (Int) -> Unit = {}, keepGoing: () -> Boolean): Int {
            while (true) {
                val files = data.list().filter { libraryOf(it.name) == null }
                if (files.isEmpty()) return 0
                val (keys, rest) = files.partition { it.name.startsWith(Epoch.PREFIX) }
                val remaining = AtomicInteger(files.size)
                onLeft(files.size)
                for (some in rest.chunked(PARALLEL) + keys.chunked(PARALLEL)) {
                    if (!keepGoing()) return remaining.get()
                    deleteTogether(data, some.map { it.id }) {
                        onLeft(remaining.decrementAndGet().coerceAtLeast(0))
                    }
                }
            }
        }

        /**
         * Asked after writing, never before: the mark goes up before anything is deleted, so a file
         * the last listing missed was written after it, and this always finds the mark.
         */
        fun undoIfDeleted(data: AppData, libraryId: String, store: SyncStore, written: List<String>): Boolean {
            val mark = data.list(PREFIX + libraryId).firstOrNull { libraryOf(it.name) == libraryId } ?: return false
            store.stop = SyncProblem.LibraryDeleted(read(data, mark).device)
            deleteTogether(data, written)
            return true
        }

        /**
         * Whoever meets the mark calls it, so a late write goes once any device runs again; another
         * library's files carry another key's tag and stay.
         */
        fun sweep(data: AppData, key: DataKey): Int {
            val left = data.list().filter { key.kindOf(it) != null }.map { it.id }
            left.chunked(PARALLEL).forEach { deleteTogether(data, it) }
            return left.size
        }

        private fun deleteTogether(data: AppData, ids: List<String>, onDeleted: () -> Unit = {}) =
            runBlocking(Dispatchers.IO) {
                ids
                    .map { id ->
                        async {
                            data.delete(id)
                            onDeleted()
                        }
                    }.awaitAll()
            }

        fun read(data: AppData, file: AppDataFile): Deletion {
            val libraryId = requireNotNull(libraryOf(file.name)) { "Not a deletion mark" }
            val body =
                parsedOrNull {
                    data.read(file.id, MOST)?.let { JSONObject(String(it)) }
                }
            return Deletion(libraryId, body?.optText("device"))
        }
    }
}
