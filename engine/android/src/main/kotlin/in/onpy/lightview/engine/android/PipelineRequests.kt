// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.util.AtomicFile
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.pipeline.MobileGrant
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
 * @property choicesAt soon after a change, so a burst of changes syncs in one batch.
 * @property restoreCopies each stays until nothing of it is left to fetch, so restores add up.
 */
internal data class Asks(
    val walkSince: Instant? = null,
    val choicesAt: Instant? = null,
    val previewsNow: Boolean = false,
    val backupNow: Boolean = false,
    val restoreCopies: Set<String> = emptySet(),
    val mobileOnce: MobileGrant? = null,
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
                backupNow = json.optBoolean("backupNow"),
                restoreCopies =
                    json
                        .optJSONArray("restoreCopies")
                        ?.let { list ->
                            List(list.length(), list::getString).toSet()
                        }.orEmpty(),
                mobileOnce = grantOf(json),
            )
        } catch (_: IOException) {
            Asks() // none kept yet
        } catch (_: JSONException) {
            Asks() // damaged: asking again is harmless
        }

    /** None when any part is missing, as in a grant kept before grants had an end. */
    private fun grantOf(json: JSONObject): MobileGrant? {
        val kinds =
            json
                .optJSONArray("mobileOnce")
                ?.let { list -> List(list.length(), list::getString) }
                .orEmpty()
                .mapNotNullTo(mutableSetOf()) { name -> DataKind.entries.firstOrNull { it.name == name } }
        val at = json.optLong("mobileOnceAt", -1).takeIf { it >= 0 } ?: return null
        val until = json.optLong("mobileOnceUntil", -1).takeIf { it >= 0 } ?: return null
        if (kinds.isEmpty()) return null
        return MobileGrant(kinds, Instant.ofEpochMilli(at), Instant.ofEpochMilli(until))
    }

    private fun save(asks: Asks) {
        val json =
            JSONObject()
                .putOpt("walkSince", asks.walkSince?.toEpochMilli())
                .putOpt("choicesAt", asks.choicesAt?.toEpochMilli())
                .put("previewsNow", asks.previewsNow)
                .put("backupNow", asks.backupNow)
                .put("restoreCopies", JSONArray(asks.restoreCopies))
                .putOpt("mobileOnce", asks.mobileOnce?.let { g -> JSONArray(g.kinds.map { it.name }) })
                .putOpt("mobileOnceAt", asks.mobileOnce?.at?.toEpochMilli())
                .putOpt("mobileOnceUntil", asks.mobileOnce?.until?.toEpochMilli())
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
