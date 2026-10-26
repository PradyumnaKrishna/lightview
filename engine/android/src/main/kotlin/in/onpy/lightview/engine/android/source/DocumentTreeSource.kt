// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.source

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.WalkResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * - a lost grant ([SecurityException]) → [SourceError.PermissionRevoked], ending the walk;
 * - rclone and network errors, which RSAF rethrows as [IllegalStateException] → [SourceError.Offline];
 * - a null, error or still-loading cursor → the folder is unreadable ([SourceError.Unknown]);
 * - an entry without a document ID, name, size or modified time is not reported and
 *   its folder counts as unreadable, so it can never be marked missing.
 * Any other exception is a bug and propagates.
 */
class DocumentTreeSource(private val resolver: ContentResolver, private val treeUri: Uri) : MediaSource {
    private val rootDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)

    override suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult {
        val failedDirs = mutableListOf<String>()
        var cause: SourceError? = null
        // Pairs of (document ID, root-relative folder path built from display names).
        val pending = ArrayDeque(listOf(rootDocumentId to ""))

        while (pending.isNotEmpty()) {
            val (dirId, dirPath) = pending.removeFirst()
            val listing = withContext(Dispatchers.IO) { listChildren(dirId) }
            if (listing is Listing.Failed && listing.error == SourceError.PermissionRevoked) {
                return WalkResult.Incomplete(
                    failedDirs + dirPath + pending.map { it.second },
                    SourceError.PermissionRevoked,
                )
            }
            val folder =
                when (listing) {
                    is Listing.Failed -> {
                        failedDirs += dirPath
                        cause = cause ?: listing.error
                        continue
                    }

                    is Listing.Folder -> {
                        listing
                    }
                }
            if (folder.skippedEntries) {
                failedDirs += dirPath
                cause = cause ?: SourceError.Unknown
            }
            for (child in folder.children) {
                val path = if (dirPath.isEmpty()) child.name else "$dirPath/${child.name}"
                when (child) {
                    is Child.Directory -> {
                        pending += child.documentId to path
                    }

                    is Child.File -> {
                        visit(
                            SourceEntry(
                                locator = child.documentId,
                                remoteId = null,
                                name = child.name,
                                parentPath = dirPath,
                                size = child.size,
                                modifiedAt = Instant.ofEpochMilli(child.lastModified),
                                mimeType = child.mimeType,
                            ),
                        )
                    }
                }
            }
        }
        return if (failedDirs.isEmpty()) {
            WalkResult.Complete
        } else {
            WalkResult.Incomplete(
                failedDirs,
                cause ?: SourceError.Unknown,
            )
        }
    }

    override fun open(locator: String): SourceFile {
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

    private sealed interface Listing {
        /** [skippedEntries]: some entries lacked required columns and were left out. */
        class Folder(val children: List<Child>, val skippedEntries: Boolean) : Listing

        class Failed(val error: SourceError) : Listing
    }

    private fun listChildren(documentId: String): Listing {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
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
            val children = ArrayList<Child>(it.count)
            var skipped = false
            while (it.moveToNext()) {
                val child = it.toChild()
                if (child == null) skipped = true else children += child
            }
            Listing.Folder(children, skipped)
        }
    }

    /** Null when the provider left out a column the catalog needs. */
    private fun Cursor.toChild(): Child? {
        val documentId = getString(0) ?: return null
        val name = getString(1)?.takeIf { it.isNotEmpty() } ?: return null
        val mimeType = getString(2)
        if (mimeType == Document.MIME_TYPE_DIR) return Child.Directory(documentId, name)
        if (isNull(3) || isNull(4)) return null
        return Child.File(documentId, name, mimeType, size = getLong(3), lastModified = getLong(4))
    }

    private sealed interface Child {
        val documentId: String
        val name: String

        class Directory(override val documentId: String, override val name: String) : Child

        class File(
            override val documentId: String,
            override val name: String,
            val mimeType: String?,
            val size: Long,
            val lastModified: Long,
        ) : Child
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
