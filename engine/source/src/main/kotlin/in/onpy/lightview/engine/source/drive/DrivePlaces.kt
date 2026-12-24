// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.source.SourceException
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** What a Drive account reaches beyond its own My Drive. Blocks on the network. */
class DrivePlaces(tokens: TokenProvider, private val api: String = DRIVE_API, pacer: DrivePacer = DrivePacer.DRIVE) {
    private val drive = DriveHttp(tokens, pacer)

    /**
     * Folders others shared with the account, not those inside them.
     *
     * @throws SourceException as every call here does when Drive can't answer.
     */
    fun sharedWithMe(): List<PickableFolder> =
        listed(
            "files?q=${encode(SHARED_FOLDERS)}&fields=nextPageToken,files(id,name)&pageSize=1000&$ALL_DRIVES",
            "files",
        )

    /** The shared drives the account is a member of; each one's ID is its top folder's too. */
    fun sharedDrives(): List<PickableFolder> =
        listed("drives?fields=nextPageToken,drives(id,name)&pageSize=100", "drives")

    fun anySharedWithMe(): Boolean =
        page("files?q=${encode(SHARED_FOLDERS)}&fields=files(id)&pageSize=1&$ALL_DRIVES", "files").any

    fun anySharedDrive(): Boolean = page("drives?fields=drives(id)&pageSize=1", "drives").any

    fun nameOf(id: String): String? = json("files/$id?fields=name&supportsAllDrives=true").optText("name")

    private class Page(val folders: List<PickableFolder>, val any: Boolean, val next: String?)

    private fun listed(query: String, list: String): List<PickableFolder> {
        val folders = mutableListOf<PickableFolder>()
        var next: String? = null
        do {
            val page = page(query + next?.let { "&pageToken=${encode(it)}" }.orEmpty(), list)
            folders += page.folders
            next = page.next
        } while (next != null)
        return folders
    }

    private fun page(query: String, list: String): Page {
        val json = json(query)
        val items = json.optJSONArray(list)
        val folders =
            (0 until (items?.length() ?: 0)).mapNotNull { i ->
                val item = items?.optJSONObject(i)
                item?.optText("id")?.let { id -> item.optText("name")?.let { PickableFolder(id, it) } }
            }
        return Page(folders, any = (items?.length() ?: 0) > 0, json.optText("nextPageToken"))
    }

    private fun json(query: String): JSONObject {
        val response = drive.send(Request.Builder().url("$api/$query").get())
        if (!response.isSuccessful) throw drive.failure(response)
        return drive.json(response.use { offlineOnDrop { it.body.bytes() } })
    }

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    private companion object {
        const val SHARED_FOLDERS = "sharedWithMe = true and trashed = false and mimeType = '${DriveSource.FOLDER}'"

        const val ALL_DRIVES = "supportsAllDrives=true&includeItemsFromAllDrives=true"
    }
}
