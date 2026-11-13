// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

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
 * @property unlock the user turned sync on, and it hasn't joined yet (LibrarySync.turnOn).
 * @property backupNow the user tapped Back up now: a dated copy is due whatever the schedule.
 * @property restoreCopy the copy the user asked to restore from (its logical name): its
 *   choices are merged, then its items fetched for listed files.
 * @property oldWorkCancelled the scheduled work of builds before the pipeline was cancelled.
 */
internal data class Asks(
    val walkSince: Instant? = null,
    val choicesAt: Instant? = null,
    val previewsNow: Boolean = false,
    val unlock: Boolean = false,
    val oldWorkCancelled: Boolean = false,
    val backupNow: Boolean = false,
    val restoreCopy: String? = null,
)

/** The pipeline's [Asks], in [file]; read on first use, so call it on an IO thread. */
internal class PipelineRequests(private val file: File) {
    @Volatile private var asks: Asks? = null

    fun get(): Asks = asks ?: synchronized(this) { asks ?: load().also { asks = it } }

    /** Changes the asks with [change] and keeps them; the asks now. */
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
            val json = JSONObject(file.readText())
            Asks(
                walkSince = json.optLong("walkSince", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                choicesAt = json.optLong("choicesAt", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                previewsNow = json.optBoolean("previewsNow"),
                unlock = json.optBoolean("unlock"),
                oldWorkCancelled = json.optBoolean("oldWorkCancelled"),
                backupNow = json.optBoolean("backupNow"),
                restoreCopy = json.optString("restoreCopy").ifEmpty { null },
            )
        } catch (_: IOException) {
            Asks() // none kept yet
        } catch (_: JSONException) {
            Asks() // cut short by a crash mid-write: asking again is harmless
        }

    private fun save(asks: Asks) {
        val json =
            JSONObject()
                .putOpt("walkSince", asks.walkSince?.toEpochMilli())
                .putOpt("choicesAt", asks.choicesAt?.toEpochMilli())
                .put("previewsNow", asks.previewsNow)
                .put("unlock", asks.unlock)
                .put("oldWorkCancelled", asks.oldWorkCancelled)
                .put("backupNow", asks.backupNow)
                .putOpt("restoreCopy", asks.restoreCopy)
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        temp.renameTo(file)
    }
}
