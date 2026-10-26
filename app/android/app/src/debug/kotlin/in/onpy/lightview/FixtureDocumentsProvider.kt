// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/**
 * Debug builds only: a read-only document tree over test fixtures in the app's own
 * `files/fixtures`, so integration tests can index a library without the system
 * folder picker. Document IDs are paths relative to `files`.
 *
 * The files must belong to the app (files adb pushes elsewhere cannot be listed by
 * it); `app/integration_test/previews_test.dart` shows how to install them.
 */
class FixtureDocumentsProvider : DocumentsProvider() {
    private val base: File get() = context!!.filesDir

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: ROOT_PROJECTION).apply {
            newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT)
                .add(Root.COLUMN_DOCUMENT_ID, ROOT)
                .add(Root.COLUMN_TITLE, "Light View test fixtures")
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD)
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_PROJECTION).apply { add(documentId, fileOf(documentId)) }

    override fun queryChildDocuments(parentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_PROJECTION).apply {
            fileOf(parentId)
                .listFiles()
                .orEmpty()
                .sortedBy { it.name }
                .forEach { add("$parentId/${it.name}", it) }
        }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Fixtures are read-only")
        return ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun isChildDocument(parentId: String, documentId: String) = documentId.startsWith("$parentId/")

    private fun fileOf(documentId: String): File {
        val file = File(base, documentId).canonicalFile
        if (!file.path.startsWith(File(base, ROOT).canonicalPath) || !file.exists()) {
            throw FileNotFoundException(documentId)
        }
        return file
    }

    private fun MatrixCursor.add(documentId: String, file: File) {
        val mime =
            if (file.isDirectory) {
                Document.MIME_TYPE_DIR
            } else {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                    ?: "application/octet-stream"
            }
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, documentId)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, mime)
            .add(Document.COLUMN_SIZE, file.length())
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(Document.COLUMN_FLAGS, 0)
    }

    companion object {
        const val AUTHORITY = "in.onpy.lightview.fixtures"
        const val ROOT = "fixtures"

        private val ROOT_PROJECTION =
            arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
        private val DOCUMENT_PROJECTION =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS,
            )

        val treeUri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT)
    }
}
