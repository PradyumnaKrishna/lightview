// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import `in`.onpy.lightview.engine.common.AtomicFile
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
 */
internal data class Asks(
    val walkSince: Instant? = null,
    val choicesAt: Instant? = null,
    val previewsNow: Boolean = false,
    val mobileOnce: MobileGrant? = null,
    val pauseOnce: PauseGrant? = null,
) {
    /**
     * [stages] through the pause from [now]. Apply it in the same update as the work it is given for, so the step
     * that ends the grant sees that work. Unpaused, the gate ignores it; a look with nothing left, or a pause, ends it.
     */
    fun lettingThrough(stages: Set<StageId>, now: Instant) = copy(pauseOnce = PauseGrant.given(pauseOnce, stages, now))
}

/** Read on first use, so call it on an IO thread. */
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
            val json = JSONObject(file.read().decodeToString())
            Asks(
                walkSince = json.optLong("walkSince", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                choicesAt = json.optLong("choicesAt", -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
                previewsNow = json.optBoolean("previewsNow"),
                mobileOnce = json.grant("mobileOnce", MobileData::stored, ::MobileGrant),
                pauseOnce = json.grant("pauseOnce", { name -> StageId.entries.find { it.name == name } }, ::PauseGrant),
            )
        } catch (_: IOException) {
            Asks() // none kept yet
        } catch (_: JSONException) {
            Asks() // damaged: asking again is harmless
        }

    /** None when any part is missing, as in a grant kept before grants had an end; unknown items are dropped. */
    private fun <T, G> JSONObject.grant(key: String, item: (String) -> T?, make: (Set<T>, Instant, Instant) -> G): G? {
        val names = optJSONArray(key)?.let { list -> List(list.length(), list::getString) }.orEmpty()
        val items = names.mapNotNullTo(mutableSetOf(), item).ifEmpty { return null }
        val at = optLong("${key}At", -1).takeIf { it >= 0 } ?: return null
        val until = optLong("${key}Until", -1).takeIf { it >= 0 } ?: return null
        return make(items, Instant.ofEpochMilli(at), Instant.ofEpochMilli(until))
    }

    private fun save(asks: Asks) {
        val json =
            JSONObject()
                .putOpt("walkSince", asks.walkSince?.toEpochMilli())
                .putOpt("choicesAt", asks.choicesAt?.toEpochMilli())
                .put("previewsNow", asks.previewsNow)
                .putOpt("mobileOnce", asks.mobileOnce?.let { g -> JSONArray(g.kinds.map { it.key }) })
                .putOpt("mobileOnceAt", asks.mobileOnce?.at?.toEpochMilli())
                .putOpt("mobileOnceUntil", asks.mobileOnce?.until?.toEpochMilli())
                .putOpt("pauseOnce", asks.pauseOnce?.let { g -> JSONArray(g.stages.map { it.name }) })
                .putOpt("pauseOnceAt", asks.pauseOnce?.at?.toEpochMilli())
                .putOpt("pauseOnceUntil", asks.pauseOnce?.until?.toEpochMilli())
        file.write(json.toString().toByteArray())
    }
}
