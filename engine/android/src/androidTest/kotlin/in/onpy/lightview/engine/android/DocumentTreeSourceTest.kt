// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.FakeDocumentsProvider.Companion.ROOT
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class DocumentTreeSourceTest {
    private val source =
        DocumentTreeSource(
            InstrumentationRegistry.getInstrumentation().targetContext.contentResolver,
            FakeDocumentsProvider.treeUri,
        )

    @Before
    fun setUp() = FakeDocumentsProvider.reset()

    private fun dir(path: String) = SourceDir("$ROOT/$path", path)

    @Test
    fun listsOneFolderWithDocumentIdLocatorsAndNamePaths() {
        FakeDocumentsProvider.put("2024/trip/a.jpg")
        FakeDocumentsProvider.put("b.jpg")

        val top = source.list(source.root) as Listing.Listed
        val trip = source.list(dir("2024/trip")) as Listing.Listed

        assertEquals(listOf("b.jpg") to listOf(dir("2024")), top.files.map { it.name } to top.dirs)
        assertEquals("$ROOT/2024/trip/a.jpg" to "2024/trip", trip.files.single().let { it.locator to it.parentPath })
    }

    @Test
    fun providerFailuresAreClassified() {
        FakeDocumentsProvider.put("gone/b.jpg")
        FakeDocumentsProvider.put("offline/c.jpg")
        FakeDocumentsProvider.nullDirs += "$ROOT/gone"
        FakeDocumentsProvider.throwingDirs += "$ROOT/offline"

        assertEquals(Listing.Failed(SourceError.Unknown), source.list(dir("gone")))
        assertEquals(Listing.Failed(SourceError.Offline), source.list(dir("offline")))
    }

    @Test
    fun aFileListedWithoutSizeIsLeftOutAndItsFolderIsNotComplete() {
        FakeDocumentsProvider.put("trip/a.jpg")
        FakeDocumentsProvider.put("trip/b.jpg")
        FakeDocumentsProvider.sizeless += "$ROOT/trip/b.jpg"

        val trip = source.list(dir("trip")) as Listing.Listed

        assertEquals(listOf("a.jpg") to false, trip.files.map { it.name } to trip.complete)
    }

    @Test
    fun aRevokedGrantIsLostAccess() {
        FakeDocumentsProvider.put("a.jpg")
        FakeDocumentsProvider.revoked = true

        assertEquals(Listing.Failed(SourceError.PermissionRevoked), source.list(source.root))
    }

    @Test
    fun opensReadOnlyAndReadsAtAnOffset() {
        FakeDocumentsProvider.put("a.jpg", byteArrayOf(10, 20, 30, 40))

        val tail = ByteBuffer.allocate(8)
        source.open("$ROOT/a.jpg").use { assertEquals(2, it.read(2, tail)) }

        tail.flip()
        assertEquals(listOf<Byte>(30, 40), List(tail.remaining()) { tail.get() })
        assertEquals(listOf("r"), FakeDocumentsProvider.openedModes)
    }
}
