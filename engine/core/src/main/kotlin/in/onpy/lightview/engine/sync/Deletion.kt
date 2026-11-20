// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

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

        /**
         * The version of marks a build reads, as its device entry says ([DeviceEntry.marks]):
         * an entry without it is of a build that doesn't read them, which would put a deleted
         * library back, so Drive's data isn't deleted while one is in use ([holdingBack]).
         */
        const val READS = 1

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
         * A device of the library seen in the last 30 days, other than [own] (this device's
         * stream), whose entry doesn't say its build reads marks ([READS]); null when none.
         * Only devices whose entries this device read count: with none read (sync off, its
         * recovery key lost), none holds back.
         */
        fun holdingBack(store: SyncStore, own: String, now: Instant): SyncStore.Peer? =
            store.holdingBack(now, own) { (it.entry?.marks ?: 0) < READS }

        /**
         * Deletes every file in [data] but marks, [PARALLEL] at a time, the keys (keyring,
         * epochs and cards) last, so a device that hasn't met the mark can still tell its
         * library from one half gone. Lists again once all listed are gone, for files written
         * meanwhile, until a listing shows only marks. Stops before the next few once
         * [keepGoing] gives false; called again, it goes on from a new listing.
         *
         * @return the files left as last counted: 0 once only marks are left.
         * @throws SourceException when Drive can't be reached; what was deleted stays deleted.
         */
        fun deleteAll(data: AppData, keepGoing: () -> Boolean): Int {
            while (true) {
                val files = data.list().filter { libraryOf(it.name) == null }
                if (files.isEmpty()) return 0
                val (keys, rest) = files.partition { it.name == Keyring.FILE || it.name.startsWith(Epoch.PREFIX) }
                var left = files.size
                for (some in rest.chunked(PARALLEL) + keys.chunked(PARALLEL)) {
                    if (!keepGoing()) return left
                    deleteTogether(data, some.map { it.id })
                    left -= some.size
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

        private fun deleteTogether(data: AppData, ids: List<String>) =
            runBlocking(Dispatchers.IO) {
                ids
                    .map { id ->
                        async {
                            try {
                                data.delete(id)
                            } catch (e: SourceException) {
                                if (e.error != SourceError.NotFound) throw e
                            }
                        }
                    }.awaitAll()
            }

        fun read(data: AppData, file: AppDataFile): Deletion {
            val libraryId = requireNotNull(libraryOf(file.name)) { "Not a deletion mark" }
            val body =
                try {
                    data.read(file.id, MOST)?.let { JSONObject(String(it)) }
                } catch (_: JSONException) {
                    null
                }
            return Deletion(libraryId, body?.optString("device")?.ifEmpty { null })
        }
    }
}
