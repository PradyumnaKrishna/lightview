// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.format
import `in`.onpy.lightview.engine.backup.file.BackupFolder
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.common.DocumentVersion
import `in`.onpy.lightview.engine.common.objects
import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.common.strings
import `in`.onpy.lightview.engine.data.choices.ChoiceLogFile
import `in`.onpy.lightview.engine.data.choices.UserData
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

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

        const val VERSION = 5
        const val READ_VERSION = 5

        fun decode(logical: Logical, plain: ByteArray): CopyFile? =
            parsedOrNull {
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
                        folders.objects().map { f ->
                            BackupFolder(
                                f.getString("source"),
                                f.getBoolean("crypt"),
                                f.getString("id"),
                                f.getString("name"),
                            )
                        },
                    opsNext = root.getLong("opsNext"),
                    choices = ChoiceLogFile.opsFromJson(root.getJSONArray("choices")).first,
                    items = items.strings(),
                ).takeIf {
                    root.optString("format") == FORMAT &&
                        DocumentVersion.of(root, VERSION, oldest = VERSION) == DocumentVersion.Readable &&
                        logical == Logical.copy(it.stream, it.seq)
                }
            }
    }
}
