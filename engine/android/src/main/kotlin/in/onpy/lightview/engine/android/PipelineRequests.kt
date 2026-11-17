// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * What was asked of the pipeline that its stores can't tell. In no-backup storage, so a request
 * survives the process but never moves to another phone.
 *
 * @property walkSince walk every folder not listed completely since then: Index now, a
 *   folder added, signing in.
 * @property choicesAt sync choices once this time comes: soon after a change (a burst of
 *   changes goes in one batch), at once on Sync now.
 * @property previewsNow the user tapped Download previews now: previews run whatever the
 *   charging setting, until none is left.
 * @property backupNow the user tapped Back up now: a dated copy is due whatever the schedule.
 * @property restoreCopies the copies the user asked to restore from (their logical names):
 *   their choices are merged, then their items fetched for listed files; each stays until
 *   nothing of it is left to fetch, so a second restore adds to the first.
 * @property oldWorkCancelled the scheduled work of builds before the pipeline was cancelled.
 */
internal data class Asks(
    val walkSince: Instant? = null,
    val choicesAt: Instant? = null,
    val previewsNow: Boolean = false,
    val oldWorkCancelled: Boolean = false,
    val backupNow: Boolean = false,
    val restoreCopies: Set<String> = emptySet(),
)

/**
 * The pipeline's [Asks], in [file]; read on first use, so call it on an IO thread. Each change
 * is written whole and synced before it replaces the file ([AtomicFile]), so a crash leaves
 * the asks before or after it, never a torn file.
 */
internal class PipelineRequests(file: File) {
    private val file = AtomicFile(file)

    @Volatile private var asks: Asks? = null

    fun get(): Asks = asks ?: synchronized(this) { asks ?: load().also { asks = it } }

    /**
     * @throws IOException when they can't be written; the asks stay as they were.
     */
    fun update(change: (Asks) -> Asks): Asks =
        synchronized(this) {
            val changed = change(get())
            if (changed != asks) {
                save(changed)
                asks = changed
            }
            changed
        }

    private fun load(): Asks =
        try {
            val json = JSONObject(file.readFully().decodeToString())
            Asks(
                walkSince = json.optLong("walkSince", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                choicesAt = json.optLong("choicesAt", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                previewsNow = json.optBoolean("previewsNow"),
                oldWorkCancelled = json.optBoolean("oldWorkCancelled"),
                backupNow = json.optBoolean("backupNow"),
                restoreCopies =
                    json.optJSONArray("restoreCopies")?.let { list -> List(list.length(), list::getString).toSet() }
                        // Kept by builds that restored one copy at a time.
                        ?: setOfNotNull(json.optString("restoreCopy").ifEmpty { null }),
            )
        } catch (_: IOException) {
            Asks() // none kept yet
        } catch (_: JSONException) {
            Asks() // damaged: asking again is harmless
        }

    private fun save(asks: Asks) {
        val json =
            JSONObject()
                .putOpt("walkSince", asks.walkSince?.toEpochMilli())
                .putOpt("choicesAt", asks.choicesAt?.toEpochMilli())
                .put("previewsNow", asks.previewsNow)
                .put("oldWorkCancelled", asks.oldWorkCancelled)
                .put("backupNow", asks.backupNow)
                .put("restoreCopies", JSONArray(asks.restoreCopies))
        val out = file.startWrite()
        try {
            out.write(json.toString().toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }
}
