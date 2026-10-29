// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * In-memory document tree whose failures tests control. Document IDs are
 * `/`-separated paths under [ROOT], mirroring RSAF's `remote:path` IDs.
 */
class FakeDocumentsProvider : DocumentsProvider() {
    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE)).apply {
            addRow(arrayOf(ROOT, ROOT, "Fake"))
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        cursor(projection).apply { addDocument(documentId) }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (revoked) throw SecurityException("grant revoked")
        if (parentDocumentId in throwingDirs) throw IllegalStateException("rclone: network unreachable")
        // DocumentsProvider turns FileNotFoundException into a null cursor, as RSAF relies on.
        if (parentDocumentId in nullDirs) throw FileNotFoundException(parentDocumentId)
        val prefix = "$parentDocumentId/"
        val children =
            (files.keys + directories)
                .filter { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }
        return cursor(projection).apply { children.sorted().forEach { addDocument(it) } }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        openedModes += mode
        // RSAF rethrows rclone's network errors this way.
        if (offline) throw IllegalStateException("Network is unreachable")
        val bytes = files[documentId] ?: throw FileNotFoundException(documentId)
        val file = File(context!!.cacheDir, documentId.replace('/', '_')).apply { writeBytes(bytes) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        documentId.startsWith("$parentDocumentId/")

    private fun cursor(projection: Array<out String>?) = MatrixCursor(projection ?: DEFAULT_PROJECTION)

    private fun MatrixCursor.addDocument(id: String) {
        val isDir = id == ROOT || id in directories
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, id.substringAfterLast('/'))
            .add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else "image/jpeg")
            .add(Document.COLUMN_SIZE, if (id in sizeless) null else files[id]?.size?.toLong())
            .add(Document.COLUMN_LAST_MODIFIED, MODIFIED_AT)
    }

    companion object {
        const val AUTHORITY = "in.onpy.lightview.engine.android.test.documents"
        const val ROOT = "fake:Photos"
        const val MODIFIED_AT = 1_700_000_000_000L
        private val DEFAULT_PROJECTION =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
            )

        val files = mutableMapOf<String, ByteArray>()
        val directories = mutableSetOf<String>()
        val nullDirs = mutableSetOf<String>()
        val throwingDirs = mutableSetOf<String>()

        /** Files listed without a size, as a misbehaving provider might. */
        val sizeless = mutableSetOf<String>()
        val openedModes = mutableListOf<String>()

        @Volatile var revoked = false

        /** Listing still works, but every file fails to open, as when the network drops. */
        @Volatile var offline = false

        val treeUri: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT)

        /** Adds a file, creating its parent folders. */
        fun put(path: String, bytes: ByteArray = ByteArray(16) { it.toByte() }) {
            val id = "$ROOT/$path"
            files[id] = bytes
            var parent = id.substringBeforeLast('/')
            while (parent != ROOT) {
                directories += parent
                parent = parent.substringBeforeLast('/')
            }
        }

        fun reset() {
            files.clear()
            directories.clear()
            nullDirs.clear()
            throwingDirs.clear()
            sizeless.clear()
            openedModes.clear()
            revoked = false
            offline = false
        }
    }
}
