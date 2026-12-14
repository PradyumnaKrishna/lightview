// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import `in`.onpy.lightview.engine.source.PhoneFile
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.Volume
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant

enum class PhoneAccess { Full, Partial, None }

/** Android's media store, read-only: only queries and files opened in mode `"r"`. */
class PhoneMediaStore(private val context: Context) : PhoneMedia {
    private val resolver = context.contentResolver

    override val partial: Boolean get() = access() == PhoneAccess.Partial

    fun access(): PhoneAccess {
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> {
                if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) PhoneAccess.Full else PhoneAccess.None
            }

            granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) -> {
                PhoneAccess.Full
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> {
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

    override fun count(): Long = query(ALL, arrayOf(FileColumns._ID), MEDIA) { it.count.toLong() }

    override fun find(id: Long): PhoneFile? =
        files(ALL, "$MEDIA AND ${FileColumns._ID} = ?", arrayOf(id.toString())).firstOrNull()

    override fun open(id: Long): SourceFile {
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL, id)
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
                            addedAt = cursor.getLong(7),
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
        read: (Cursor) -> T,
    ): T =
        refusal {
            resolver.query(uri, projection, selection, args, null)?.use(read)
                ?: throw SourceException(SourceError.Unavailable, "The media store did not answer")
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
                FileColumns.GENERATION_ADDED,
            )
    }
}
