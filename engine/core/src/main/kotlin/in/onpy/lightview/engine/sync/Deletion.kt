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
import java.time.DateTimeException
import java.time.Instant

/**
 * The mark that library [libraryId]'s data in Drive was deleted: a plain app-data file named
 * `deleted-<libraryId>`, written before anything is deleted, which stays. No device puts
 * the library back, joins it or writes to it again once it is listed.
 *
 * It is plain and unsigned: a user who lost the recovery key must
 * be able to write it. It is fail-safe: the name alone marks the library, so one forged by
 * whoever holds the app-data token only stops sync, as deleting the files would. Its body
 * says who deleted it and when ([device], [at]), for the user; null when it doesn't.
 */
class Deletion(val libraryId: String, val device: String?, val at: Instant?) {
    companion object {
        const val PREFIX = "deleted-"

        /** A mark holds a few hundred bytes; its body past this is not read. */
        const val MOST = 4L shl 10

        /**
         * The last version whose builds don't read marks: a device of it would put a deleted
         * library back, so Drive's data isn't deleted while one is in use ([holdingBack]).
         */
        const val LAST_UNAWARE = "0.5.0-beta10"

        /** Deletes run this many at a time; Drive has no batch delete in its REST API v3. */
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
         * Whether a build of [appVersion] (its version name) reads marks:
         * one after [LAST_UNAWARE]. A version that can't be read is taken as one that doesn't.
         */
        fun readBy(appVersion: String): Boolean {
            val order = orderOf(appVersion) ?: return false
            return order > orderOf(LAST_UNAWARE)!!
        }

        /** [version] as a string that sorts as versions do: a release after its pre-releases. */
        private fun orderOf(version: String): String? {
            val (major, minor, patch, label, n) = VERSION.matchEntire(version)?.destructured ?: return null
            // '~' sorts after every label, as a release comes after its betas.
            return "%06d.%06d.%06d.%s.%06d".format(
                major.toInt(),
                minor.toInt(),
                patch.toInt(),
                label.ifEmpty { "~" },
                n.ifEmpty { "0" }.toInt(),
            )
        }

        private val VERSION = Regex("""(\d{1,6})\.(\d{1,6})\.(\d{1,6})(?:-([a-z]+)(\d{1,6}))?(?:\+.*)?""")

        /**
         * A device of the library seen in the last 30 days, other than [own] (this device's
         * stream), whose build doesn't read marks ([readBy]); null when none. Only devices
         * whose entries this device read count: with none read (sync off, its recovery key
         * lost), none holds back.
         */
        fun holdingBack(store: SyncStore, own: String, now: Instant): SyncStore.Peer? =
            store.holdingBack(now, own) { !it.sealed || !readBy(it.appVersion) }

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
                    deleteTogether(data, some)
                    left -= some.size
                }
            }
        }

        /** Deletes [files] at once; one gone already counts as deleted. */
        private fun deleteTogether(data: AppData, files: List<AppDataFile>) =
            runBlocking(Dispatchers.IO) {
                files
                    .map { file ->
                        async {
                            try {
                                data.delete(file.id)
                            } catch (e: SourceException) {
                                if (e.error != SourceError.NotFound) throw e
                            }
                        }
                    }.awaitAll()
            }

        /**
         * The mark in [file], which [libraryOf] names one: its library from the name, and who
         * and when from its body, null where the body doesn't say.
         *
         * @throws in.onpy.lightview.engine.source.SourceException when Drive can't be reached.
         */
        fun read(data: AppData, file: AppDataFile): Deletion {
            val libraryId = requireNotNull(libraryOf(file.name)) { "Not a deletion mark" }
            val body =
                try {
                    data.read(file.id, MOST)?.let { JSONObject(String(it)) }
                } catch (_: JSONException) {
                    null
                }
            val at =
                try {
                    body?.optString("at")?.ifEmpty { null }?.let(Instant::parse)
                } catch (_: DateTimeException) {
                    null
                }
            return Deletion(libraryId, body?.optString("device")?.ifEmpty { null }, at)
        }
    }
}
