// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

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
