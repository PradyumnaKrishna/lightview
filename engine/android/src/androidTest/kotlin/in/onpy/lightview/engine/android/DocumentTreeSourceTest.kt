// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.FakeDocumentsProvider.Companion.ROOT
import `in`.onpy.lightview.engine.android.source.DocumentTreeSource
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.WalkResult
import kotlinx.coroutines.test.runTest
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

    private suspend fun walk(): Pair<WalkResult, List<SourceEntry>> {
        val entries = mutableListOf<SourceEntry>()
        return source.walk { entries += it } to entries
    }

    @Test
    fun walksNestedFoldersWithDocumentIdLocatorsAndNamePaths() =
        runTest {
            FakeDocumentsProvider.put("2024/trip/a.jpg")
            FakeDocumentsProvider.put("b.jpg")

            val (result, entries) = walk()

            assertEquals(WalkResult.Complete, result)
            val a = entries.single { it.name == "a.jpg" }
            assertEquals("$ROOT/2024/trip/a.jpg", a.locator)
            assertEquals("2024/trip", a.parentPath)
            assertEquals(2, entries.size)
        }

    @Test
    fun failingFoldersAreReportedAndTheRestIsStillWalked() =
        runTest {
            FakeDocumentsProvider.put("ok/a.jpg")
            FakeDocumentsProvider.put("gone/b.jpg")
            FakeDocumentsProvider.put("offline/c.jpg")
            FakeDocumentsProvider.nullDirs += "$ROOT/gone"
            FakeDocumentsProvider.throwingDirs += "$ROOT/offline"

            val (result, entries) = walk()

            assertEquals(listOf("a.jpg"), entries.map { it.name })
            val incomplete = result as WalkResult.Incomplete
            assertEquals(setOf("gone", "offline"), incomplete.failedDirs.toSet())
        }

    @Test
    fun aFileListedWithoutSizeIsLeftOutAndItsFolderCountsAsIncomplete() =
        runTest {
            FakeDocumentsProvider.put("trip/a.jpg")
            FakeDocumentsProvider.put("trip/b.jpg")
            FakeDocumentsProvider.sizeless += "$ROOT/trip/b.jpg"

            val (result, entries) = walk()

            assertEquals(listOf("a.jpg"), entries.map { it.name })
            assertEquals(listOf("trip"), (result as WalkResult.Incomplete).failedDirs)
        }

    @Test
    fun revokedGrantEndsTheWalk() =
        runTest {
            FakeDocumentsProvider.put("a.jpg")
            FakeDocumentsProvider.revoked = true

            val (result, _) = walk()

            assertEquals(SourceError.PermissionRevoked, (result as WalkResult.Incomplete).cause)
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
