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
 * Provider failures are classified so the scanner never mistakes them for an empty
 * folder: a null cursor (RSAF's answer for a missing folder), an error or
 * still-loading cursor, or any other exception marks that folder unreadable, while
 * a [SecurityException] means the grant is gone and ends the walk.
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
            val children =
                try {
                    withContext(Dispatchers.IO) { listChildren(dirId) }
                } catch (e: SecurityException) {
                    return WalkResult.Incomplete(
                        failedDirs + dirPath + pending.map { it.second },
                        SourceError.PermissionRevoked,
                    )
                } catch (e: UnreadableFolderException) {
                    failedDirs += dirPath
                    cause = cause ?: SourceError.Unknown
                    continue
                } catch (e: RuntimeException) {
                    // RSAF rethrows rclone and network failures as IllegalStateException.
                    failedDirs += dirPath
                    cause = cause ?: SourceError.Offline
                    continue
                }

            for (child in children) {
                val path = if (dirPath.isEmpty()) child.name else "$dirPath/${child.name}"
                if (child.isDirectory) {
                    pending += child.documentId to path
                } else {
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
            } catch (e: RuntimeException) {
                throw SourceException(SourceError.Offline, "Cannot open $locator", e)
            } ?: throw SourceException(SourceError.NotFound, "Provider returned no file for $locator")
        return DescriptorFile(descriptor)
    }

    private fun listChildren(documentId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val cursor = resolver.query(uri, PROJECTION, null, null, null) ?: throw UnreadableFolderException()
        return cursor.use {
            val extras = it.extras
            if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                extras.getString(DocumentsContract.EXTRA_ERROR) != null
            ) {
                throw UnreadableFolderException()
            }
            buildList(it.count) {
                while (it.moveToNext()) add(it.toChild())
            }
        }
    }

    private fun Cursor.toChild() =
        Child(
            documentId = getString(0),
            name = getString(1),
            mimeType = getString(2),
            size = if (isNull(3)) 0 else getLong(3),
            lastModified = if (isNull(4)) 0 else getLong(4),
        )

    private class Child(
        val documentId: String,
        val name: String,
        val mimeType: String?,
        val size: Long,
        val lastModified: Long,
    ) {
        val isDirectory get() = mimeType == Document.MIME_TYPE_DIR
    }

    private class UnreadableFolderException : Exception()

    /**
     * Positional reads through `pread`, which RSAF's proxy file descriptors support,
     * so reading the end of a file does not stream everything before it.
     */
    private class DescriptorFile(private val descriptor: ParcelFileDescriptor) : SourceFile {
        private val channel = FileInputStream(descriptor.fileDescriptor).channel

        override val size: Long = descriptor.statSize.takeIf { it >= 0 } ?: channel.size()

        override fun read(position: Long, dst: ByteBuffer): Int = channel.read(dst, position)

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
