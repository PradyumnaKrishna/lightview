// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.preview

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import `in`.onpy.lightview.engine.android.engine
import java.io.FileNotFoundException

/**
 * Serves originals to the app's own player as `content://<app>.lightview.media/asset/<id>`
 * and `.../motion/<id>` (the clip inside a motion photo). Not exported, and read-only:
 * any mode other than `"r"` is refused, and there is nothing to insert, update or delete.
 *
 * Reads are user reads: metered, never blocked by the daily budget.
 */
class MediaContentProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw SecurityException("Originals are read-only")
        val (part, id) =
            uri.pathSegments.takeIf { it.size == 2 }?.let { it[0] to it[1] }
                ?: throw FileNotFoundException("Unknown URI $uri")
        val motion =
            when (part) {
                ASSET -> false
                MOTION -> true
                else -> throw FileNotFoundException("Unknown URI $uri")
            }
        return context!!.engine.playback.open(id, motion)
    }

    override fun getType(uri: Uri): String? = if (uri.pathSegments.firstOrNull() == MOTION) "video/mp4" else null

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")

    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int =
        throw UnsupportedOperationException("Read-only")

    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = throw UnsupportedOperationException("Read-only")

    companion object {
        private const val ASSET = "asset"
        private const val MOTION = "motion"

        private fun authority(context: Context) = "${context.packageName}.lightview.media"

        fun assetUri(context: Context, assetId: String): Uri =
            Uri
                .Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath(ASSET)
                .appendPath(assetId)
                .build()

        fun motionUri(context: Context, assetId: String): Uri =
            Uri
                .Builder()
                .scheme("content")
                .authority(authority(context))
                .appendPath(MOTION)
                .appendPath(assetId)
                .build()
    }
}
