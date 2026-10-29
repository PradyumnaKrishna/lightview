// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.source

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.check
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant

/**
 * A [MediaSource] over a Storage Access Framework document tree, such as a folder
 * inside an RSAF (rclone) remote chosen with `ACTION_OPEN_DOCUMENT_TREE`.
 *
 * Locators are document IDs. Files are opened only in mode `"r"`; together with a
 * read-only persisted grant this keeps originals untouchable even though RSAF
 * itself supports writes.
 *
 * Provider failures are classified here, once, so the scanner never mistakes them
 * for an empty folder. Expected failures and their classes:
 * - a lost grant ([SecurityException]) → [SourceError.PermissionRevoked];
 * - rclone and network errors, which RSAF rethrows as [IllegalStateException] → [SourceError.Offline];
 * - a null, error or still-loading cursor → the folder is unreadable ([SourceError.Unknown]);
 * - an entry without a document ID, name, size or modified time is not reported and
 *   its folder's listing is not complete, so nothing in it can be marked missing.
 * Any other exception is a bug and propagates.
 */
class DocumentTreeSource(private val resolver: ContentResolver, private val treeUri: Uri) : MediaSource {
    override val root = SourceDir(id = DocumentsContract.getTreeDocumentId(treeUri), path = "")

    /**
     * RSAF caches listings for about 5 s, so in the first seconds of an outage a
     * listing can still succeed.
     */
    override fun list(dir: SourceDir): Listing {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dir.id)
        val cursor =
            try {
                resolver.query(uri, PROJECTION, null, null, null)
            } catch (_: SecurityException) {
                return Listing.Failed(SourceError.PermissionRevoked)
            } catch (_: IllegalStateException) {
                return Listing.Failed(SourceError.Offline)
            } ?: return Listing.Failed(SourceError.Unknown)
        return cursor.use {
            val extras = it.extras
            if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                extras.getString(DocumentsContract.EXTRA_ERROR) != null
            ) {
                return Listing.Failed(SourceError.Unknown)
            }
            val files = ArrayList<SourceEntry>(it.count)
            val dirs = mutableListOf<SourceDir>()
            var complete = true
            while (it.moveToNext()) {
                // Null when the provider left out a column the catalog needs.
                val documentId = it.getString(0)
                val name = it.getString(1)?.takeIf { n -> n.isNotEmpty() }
                if (documentId == null || name == null) {
                    complete = false
                    continue
                }
                val path = if (dir.path.isEmpty()) name else "${dir.path}/$name"
                val mimeType = it.getString(2)
                if (mimeType == Document.MIME_TYPE_DIR) {
                    dirs += SourceDir(id = documentId, path = path)
                } else if (it.isNull(3) || it.isNull(4)) {
                    complete = false
                } else {
                    files +=
                        SourceEntry(
                            locator = documentId,
                            remoteId = null,
                            name = name,
                            parentPath = dir.path,
                            size = it.getLong(3),
                            modifiedAt = Instant.ofEpochMilli(it.getLong(4)),
                            mimeType = mimeType,
                        )
                }
            }
            Listing.Listed(files, dirs, complete)
        }
    }

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, locator)
        val descriptor =
            try {
                resolver.openFileDescriptor(uri, "r")
            } catch (e: FileNotFoundException) {
                throw SourceException(SourceError.NotFound, "No such document: $locator", e)
            } catch (e: SecurityException) {
                throw SourceException(SourceError.PermissionRevoked, "No access to $locator", e)
            } catch (e: IllegalStateException) {
                throw SourceException(SourceError.Offline, "Cannot open $locator: ${e.message}", e)
            } ?: throw SourceException(SourceError.NotFound, "Provider returned no file for $locator")
        return DescriptorFile(descriptor, locator)
    }

    /**
     * Queries the document itself, which RSAF answers with one stat through rclone. A
     * provider reports a missing document with no cursor, as it does when it cannot
     * answer at all, so no cursor means gone only while the root still lists.
     */
    override fun probe(locator: String): Presence {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, locator)
        val cursor =
            try {
                resolver.query(uri, arrayOf(Document.COLUMN_MIME_TYPE), null, null, null)
            } catch (_: SecurityException) {
                return Presence.Unknown(SourceError.PermissionRevoked)
            } catch (_: IllegalStateException) {
                return Presence.Unknown(SourceError.Offline)
            } ?: return check()?.let(Presence::Unknown) ?: Presence.Gone
        return cursor.use {
            when {
                it.extras.getString(DocumentsContract.EXTRA_ERROR) != null -> Presence.Unknown(SourceError.Unknown)
                !it.moveToFirst() || it.getString(0) == Document.MIME_TYPE_DIR -> Presence.Gone
                else -> Presence.Present
            }
        }
    }

    /**
     * Positional reads through `pread`, which RSAF's proxy file descriptors support,
     * so reading the end of a file does not stream everything before it.
     */
    private class DescriptorFile(private val descriptor: ParcelFileDescriptor, private val locator: String) :
        SourceFile {
        private val channel = FileInputStream(descriptor.fileDescriptor).channel

        override val size: Long = descriptor.statSize.takeIf { it >= 0 } ?: channel.size()

        override fun read(position: Long, dst: ByteBuffer): Int =
            try {
                channel.read(dst, position)
            } catch (e: IOException) {
                // RSAF reports rclone read failures (network, undecryptable block) as EIO.
                throw SourceException(SourceError.ReadFailed, "Reading $locator failed: ${e.message}", e)
            }

        override fun close() {
            channel.close()
            descriptor.close()
        }
    }

    private companion object {
        val PROJECTION =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
            )
    }
}
