// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Size
import `in`.onpy.lightview.engine.android.backup.read
import `in`.onpy.lightview.engine.android.media.refusal
import `in`.onpy.lightview.engine.android.media.toPixels
import `in`.onpy.lightview.engine.android.smart.decodeUpright
import `in`.onpy.lightview.engine.browse.PhoneShown
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PhoneOriginals.Original
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneFile
import `in`.onpy.lightview.engine.source.PhoneItem
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.source.Volume
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant

/**
 * Android's media store, read-only but for [trashRequest]: only queries and files opened in mode `"r"`, and
 * Android's own requests to move the user's chosen items to its trash and back, and to delete them from there, each of
 * which asks the user first.
 */
class PhoneMediaStore(private val context: Context) : PhoneMedia {
    private val resolver = context.contentResolver

    override val access: PhoneAccess get() {
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> {
                if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) PhoneAccess.Full else PhoneAccess.None
            }

            granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO) -> {
                PhoneAccess.Full
            }

            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                ) -> {
                PhoneAccess.Partial
            }

            else -> {
                PhoneAccess.None
            }
        }
    }

    // The store's opaque versions may hold anything; the source's cursor keeps one per line, split by ':'.
    override fun volumes(): Map<String, Volume> =
        refusal {
            MediaStore.getExternalVolumeNames(context).associateWith {
                Volume(
                    MediaStore.getVersion(context, it).replace(Regex("[:\\n]"), "_"),
                    MediaStore.getGeneration(context, it),
                )
            }
        }

    override fun folders(): Set<String> =
        query(ALL, arrayOf(FileColumns.RELATIVE_PATH), MEDIA) { cursor ->
            buildSet { while (cursor.moveToNext()) cursor.getString(0)?.let { add(it.trimEnd('/')) } }
        }

    override fun files(folder: String): List<PhoneFile> =
        files(ALL, "$MEDIA AND ${FileColumns.RELATIVE_PATH} = ?", arrayOf("$folder/"))

    override fun changedSince(volume: String, generation: Long): List<PhoneFile> =
        files(
            MediaStore.Files.getContentUri(volume),
            "$MEDIA AND ${FileColumns.GENERATION_MODIFIED} > ?",
            arrayOf(generation.toString()),
        )

    override fun ids(): Set<Long> =
        query(ALL, arrayOf(FileColumns._ID), MEDIA) { cursor ->
            HashSet<Long>(cursor.count).apply { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }

    override fun count(): Long = query(ALL, arrayOf(FileColumns._ID), MEDIA) { it.count.toLong() }

    override fun find(id: Long): PhoneFile? =
        files(ALL, "$MEDIA AND ${FileColumns._ID} = ?", arrayOf(id.toString())).firstOrNull()

    override fun open(id: Long): SourceFile {
        val uri = uri(id)
        val descriptor =
            refusal {
                try {
                    // The original keeps its location and its bytes, so its fingerprint matches the same file elsewhere.
                    resolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r")
                } catch (_: SecurityException) {
                    resolver.openFileDescriptor(uri, "r")
                } catch (_: UnsupportedOperationException) {
                    resolver.openFileDescriptor(uri, "r")
                }
            } ?: throw SourceException(SourceError.NotFound, "No file for $id")
        return DescriptorFile(descriptor)
    }

    /** Read for analysis where no preview is kept. */
    val originals =
        object : PhoneOriginals {
            override val readable get() = access != PhoneAccess.None

            override fun decode(phoneId: Long, longSide: Int) =
                when (val upright = upright(phoneId, longSide)) {
                    is Upright.Decoded -> {
                        try {
                            Original.Decoded(upright.bitmap.toPixels())
                        } finally {
                            upright.bitmap.recycle()
                        }
                    }

                    Upright.Undecodable -> {
                        Original.Undecodable
                    }

                    Upright.Unavailable -> {
                        Original.Unavailable
                    }
                }
        }

    /** The one write the app asks for: Android shows its dialog, and only the user's yes moves or deletes anything. */
    fun trashRequest(items: Collection<PhoneItem>, move: TrashMove): IntentSender {
        val uris = items.map { mediaUri(it.id, it.kind) }
        return when (move) {
            TrashMove.ToTrash -> MediaStore.createTrashRequest(resolver, uris, true)
            TrashMove.Restore -> MediaStore.createTrashRequest(resolver, uris, false)
            TrashMove.Delete -> MediaStore.createDeleteRequest(resolver, uris)
        }.intentSender
    }

    // Android takes only its photo and video collections' addresses in a request.
    private fun mediaUri(id: Long, kind: MediaKind): Uri =
        when (kind) {
            MediaKind.Image -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL, id)
            MediaKind.Video -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL, id)
        }

    /** What is in Android's trash now; it empties itself 30 days after each item went in. */
    override fun trashed(): Map<Long, Instant>? {
        val columns = arrayOf(FileColumns._ID, FileColumns.DATE_EXPIRES)
        return try {
            query(ALL, columns, MEDIA, trash = MediaStore.MATCH_ONLY) { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(
                            cursor.getLong(0),
                            Instant.ofEpochSecond(cursor.getLong(1)),
                        )
                    }
                }
            }
        } catch (_: SourceException) {
            null
        }
    }

    /** The store's own address for it, which the viewer, the player and other apps read through. */
    fun uri(id: Long): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL, id)

    /**
     * The tile of a phone item as JPEG with [side] as its short side, and only its middle when it is very long:
     * Android's own thumbnail from its cache, or one decoded from the file for a photo stored mirrored
     * ([orientation] 2, 4, 5 or 7), taken with the [frontCamera], or too long for Android's to be sharp. Null when
     * there is none to give.
     */
    fun thumbnail(id: Long, side: Int, orientation: Int?, frontCamera: Boolean): ByteArray? {
        fun fromFile(): ByteArray? {
            val shown =
                try {
                    shown(id)
                } catch (_: SourceException) {
                    null
                }
            return shown?.takeIf { !it.video }?.let {
                uprightTile(ImageDecoder.createSource(resolver, uri(id)), it.width, it.height, side)
            }
        }
        // Pixel Camera, saving selfies as previewed, mirrors the photo but not the thumbnail it embeds.
        if (orientation in MIRRORED || frontCamera) fromFile()?.let { return it }
        val given =
            try {
                // Twice the side, as Android shrinks by whole steps until the long side fits what is asked for.
                resolver.loadThumbnail(uri(id), Size(side * 2, side * 2), null)
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
        // Its cache fits the long side too, which leaves a page-long screenshot a few dozen pixels wide.
        if (minOf(given.width, given.height) < side * SHARP) fromFile()?.let { return it.also { given.recycle() } }
        return tile(given, side)
    }

    fun shown(id: Long): PhoneShown? =
        query(
            ALL,
            arrayOf(
                FileColumns.DATA,
                FileColumns.WIDTH,
                FileColumns.HEIGHT,
                FileColumns.ORIENTATION,
                FileColumns.MEDIA_TYPE,
                FileColumns.IS_TRASHED,
            ),
            "$MEDIA AND ${FileColumns._ID} = ?",
            arrayOf(id.toString()),
            trash = MediaStore.MATCH_INCLUDE,
        ) { cursor ->
            if (!cursor.moveToFirst()) return@query null
            val path = cursor.getString(0) ?: return@query null
            val (width, height) = cursor.getInt(1) to cursor.getInt(2)
            val video = cursor.getInt(4) == FileColumns.MEDIA_TYPE_VIDEO
            val upright = cursor.getInt(3) % 180 == 0
            PhoneShown(
                path.takeIf { cursor.getInt(5) == 0 },
                if (upright) width else height,
                if (upright) height else width,
                video,
            )
        }

    /** Upright and subsampled to about [longSide]: a photo decoded from its file, a video as the frame Android gives. */
    internal fun upright(id: Long, longSide: Int): Upright {
        val shown =
            try {
                shown(id)
            } catch (_: SourceException) {
                null
            } ?: return Upright.Unavailable
        val file = File(shown.path ?: return Upright.Unavailable)
        if (!shown.video) {
            val bitmap = decodeUpright(ImageDecoder.createSource(file), longSide)
            return when {
                bitmap != null -> Upright.Decoded(bitmap)
                file.canRead() -> Upright.Undecodable
                else -> Upright.Unavailable
            }
        }
        return try {
            Upright.Decoded(resolver.loadThumbnail(uri(id), Size(longSide, longSide), null))
        } catch (_: FileNotFoundException) {
            // What the store says of a video it can't decode too, so the file decides.
            frameOf(file, longSide)
        } catch (_: SecurityException) {
            Upright.Unavailable
        } catch (_: IOException) {
            Upright.Undecodable
        }
    }

    private fun files(uri: Uri, selection: String, args: Array<String>): List<PhoneFile> =
        query(uri, COLUMNS, selection, args) { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    add(
                        PhoneFile(
                            id = cursor.getLong(0),
                            name = name,
                            folder = cursor.getString(2)?.trimEnd('/') ?: "",
                            size = cursor.getLong(3),
                            modifiedAt = Instant.ofEpochSecond(cursor.getLong(4)),
                            mimeType = cursor.getString(5),
                            volume = cursor.getString(6) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY,
                        ),
                    )
                }
            }
        }

    private fun <T> query(
        uri: Uri,
        projection: Array<String>,
        selection: String,
        args: Array<String>? = null,
        trash: Int = MediaStore.MATCH_EXCLUDE,
        read: (Cursor) -> T,
    ): T =
        refusal {
            val query =
                Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trash)
                }
            val cursor =
                resolver.query(uri, projection, query, null)
                    ?: throw SourceException(SourceError.Unavailable, "The media store did not answer")
            cursor.use(read)
        }

    private inline fun <T> refusal(block: () -> T): T =
        try {
            block()
        } catch (e: SecurityException) {
            throw SourceException(SourceError.PermissionRevoked, "No access to the phone's photos", e)
        } catch (e: FileNotFoundException) {
            throw SourceException(SourceError.NotFound, "Not in the media store", e)
        }

    private class DescriptorFile(private val descriptor: ParcelFileDescriptor) : SourceFile {
        private val channel = FileInputStream(descriptor.fileDescriptor).channel

        override val size: Long = descriptor.statSize

        override fun read(position: Long, dst: ByteBuffer): Int =
            try {
                channel.read(dst, position)
            } catch (e: IOException) {
                throw SourceException(SourceError.ReadFailed, "Read failed", e)
            }

        override fun close() {
            channel.close()
            descriptor.close()
        }
    }

    private companion object {
        // Android's thumbnail turns the photo's embedded thumbnail for 3, 6 and 8 only, leaving these mirrored.
        val MIRRORED = setOf(2, 4, 5, 7)

        /** The least of a tile's short side that looks sharp; an ordinary screenshot's thumbnail has more. */
        const val SHARP = 2f / 3

        val ALL: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        val MEDIA =
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

        val COLUMNS =
            arrayOf(
                FileColumns._ID,
                FileColumns.DISPLAY_NAME,
                FileColumns.RELATIVE_PATH,
                FileColumns.SIZE,
                FileColumns.DATE_MODIFIED,
                FileColumns.MIME_TYPE,
                FileColumns.VOLUME_NAME,
            )
    }
}

/**
 * [photo], whose upright size is [width] by [height], decoded upright with every EXIF orientation
 * applied, as a JPEG [tile]; null when undecodable.
 */
internal fun uprightTile(photo: ImageDecoder.Source, width: Int, height: Int, side: Int): ByteArray? {
    val short = minOf(width, height)
    val longSide = if (short > 0) (side.toLong() * maxOf(width, height) / short).toInt() else side
    return decodeUpright(photo, longSide)?.let { tile(it, side) }
}

/**
 * With [side] as its short side, never enlarged. Of a picture longer than [TILE_MOST_LONG] short sides only the
 * middle, which is all a grid shows: whole, one page-long screenshot takes as much memory as ten tiles.
 * Recycles [given].
 */
private fun tile(given: Bitmap, side: Int): ByteArray {
    val short = minOf(given.width, given.height)
    val scale = minOf(1f, side.toFloat() / short)
    val width = minOf(given.width, short * TILE_MOST_LONG)
    val height = minOf(given.height, short * TILE_MOST_LONG)
    val bitmap =
        Bitmap.createBitmap(
            given,
            (given.width - width) / 2,
            (given.height - height) / 2,
            width,
            height,
            Matrix().apply { setScale(scale, scale) },
            true,
        )
    if (bitmap !== given) given.recycle()
    return ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out)
        bitmap.recycle()
        out.toByteArray()
    }
}

private const val THUMBNAIL_QUALITY = 85
private const val TILE_MOST_LONG = 3

private fun frameOf(video: File, longSide: Int): Upright {
    if (!video.canRead()) return Upright.Unavailable
    return try {
        Upright.Decoded(ThumbnailUtils.createVideoThumbnail(video, Size(longSide, longSide), null))
    } catch (_: IOException) {
        Upright.Undecodable
    }
}

internal sealed interface Upright {
    class Decoded(val bitmap: Bitmap) : Upright

    data object Undecodable : Upright

    data object Unavailable : Upright
}
