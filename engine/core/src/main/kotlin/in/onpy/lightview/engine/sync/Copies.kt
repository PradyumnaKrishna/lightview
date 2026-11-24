// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupFolder
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.user.ChoiceLogFile
import `in`.onpy.lightview.engine.user.UserData
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.IsoFields

/**
 * [at] is the device's clock, a label only. [choices] cover its batches before [opsNext], so those
 * may go once the copy is in.
 */
data class CopyFile(
    val stream: String,
    val seq: Long,
    val at: Instant,
    val appVersion: String,
    val level: BackupLevel,
    val folders: List<BackupFolder>,
    val opsNext: Long,
    val choices: List<UserData.LoggedOp>,
    val items: List<String>,
) {
    fun encode(): ByteArray =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", READ_VERSION)
            .put("stream", stream)
            .put("seq", seq)
            .put("at", at.toString())
            .put("appVersion", appVersion)
            .put("level", level.wire)
            .put(
                "folders",
                JSONArray(
                    folders.map {
                        JSONObject()
                            .put("source", it.source)
                            .put("crypt", it.crypt)
                            .put("id", it.id)
                            .put("name", it.name)
                    },
                ),
            ).put("opsNext", opsNext)
            .put("choices", ChoiceLogFile.opsToJson(choices))
            .put("items", JSONArray(items))
            .toString()
            .toByteArray()

    companion object {
        const val FORMAT = "lightview-copy"

        /** 2 carries the library's folders' fields in its choices, 3 `movedTo`, 4 people's; older readers keep them unfolded. */
        const val VERSION = 4
        const val READ_VERSION = 1

        /** The oldest version this build reads. */
        const val OLDEST = 3

        fun decode(logical: Logical, plain: ByteArray): CopyFile? =
            try {
                val root = JSONObject(String(plain))
                val folders = root.getJSONArray("folders")
                val items = root.getJSONArray("items")
                CopyFile(
                    stream = root.getString("stream"),
                    seq = root.getLong("seq"),
                    at = Instant.parse(root.getString("at")),
                    appVersion = root.optString("appVersion"),
                    level = BackupLevel.parse(root.getString("level")) ?: return null,
                    folders =
                        (0 until folders.length()).map { i ->
                            val f = folders.getJSONObject(i)
                            BackupFolder(
                                f.getString("source"),
                                f.getBoolean("crypt"),
                                f.getString("id"),
                                f.getString("name"),
                            )
                        },
                    opsNext = root.getLong("opsNext"),
                    choices = ChoiceLogFile.opsFromJson(root.getJSONArray("choices")).first,
                    items = (0 until items.length()).map { items.getString(it) },
                ).takeIf {
                    root.optString("format") == FORMAT &&
                        DocumentVersion.of(root, VERSION, oldest = OLDEST) == DocumentVersion.Readable &&
                        logical == Logical.copy(it.stream, it.seq)
                }
            } catch (_: JSONException) {
                null
            } catch (_: DateTimeParseException) {
                null
            }
    }
}

/**
 * Copies rank by seq, which only goes up; dates only sort them into days, so a wrong clock never
 * puts a newer copy before an older one. A future date counts as today.
 */
object Retention {
    const val DAYS = 7
    const val WEEKS = 4

    /** The seqs of [copies] to keep, as of [now] in [zone]. */
    fun keep(copies: List<CopySummary>, now: Instant, zone: ZoneId): Set<Long> {
        val today = now.atZone(zone).toLocalDate()
        val ranked = copies.sortedByDescending { it.seq }

        fun day(copy: CopySummary): LocalDate = minOf(copy.at.atZone(zone).toLocalDate(), today)
        val kept = mutableSetOf<Long>()
        ranked.firstOrNull()?.let { kept += it.seq }
        val days = mutableSetOf<LocalDate>()
        for (copy in ranked) {
            if (days.size == DAYS) break
            if (days.add(day(copy))) kept += copy.seq
        }
        val oldestDay = days.minOrNull() ?: return kept
        val weeks = mutableSetOf<Pair<Int, Int>>()
        for (copy in ranked) {
            if (weeks.size == WEEKS) break
            val day = day(copy)
            if (day >= oldestDay) continue
            if (weeks.add(day.get(IsoFields.WEEK_BASED_YEAR) to day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))) {
                kept += copy.seq
            }
        }
        return kept
    }
}
