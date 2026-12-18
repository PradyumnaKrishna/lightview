// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Clock
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

// On a device: SELinux denies hard links to apps, which a JVM test would not see.
@RunWith(AndroidJUnit4::class)
class OriginalsShareTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "share-test-${System.nanoTime()}")
    private val source = FakeMediaSource()
    private val originals =
        Originals(
            File(root, "originals"),
            File(root, "shared"),
            context.contentResolver,
            Activity(Clock.systemUTC()),
        ).apply {
            limit(0)
        }

    @Test
    fun sharedOriginalsAreWholeFilesUnderTheirOwnNames() =
        runTest {
            val older = ByteArray(3_000) { (it % 7).toByte() }
            val newer = ByteArray(5_000) { (it % 11).toByte() }
            source.put("2024/IMG_0001.jpg", older)
            source.put("2025/IMG_0001.jpg", newer)

            val shared =
                originals
                    .share(
                        listOf("2024/IMG_0001.jpg", "2025/IMG_0001.jpg").map {
                            OriginalFile(it, "IMG_0001.jpg", contentKey = it, locator = it, source = source) to
                                "IMG_0001.jpg"
                        },
                    ).map { File((it as ItemExport.Done).path) }

            assertNotEquals(shared[0], shared[1])
            assertContentEquals(older, shared[0].readBytes())
            assertContentEquals(newer, shared[1].readBytes())
            root.deleteRecursively()
        }

    @Test
    fun anOriginalSharedAgainIsNotDownloadedAgain() =
        runTest {
            val bytes = ByteArray(8_000) { (it % 5).toByte() }
            source.put("IMG_2.jpg", bytes)
            val file = OriginalFile("a", "IMG_2.jpg", contentKey = "a", locator = "IMG_2.jpg", source = source)

            originals.share(listOf(file to "IMG_2.jpg"))
            val again = File((originals.share(listOf(file to "IMG_2.jpg")).single() as ItemExport.Done).path)

            assertContentEquals(bytes, again.readBytes())
            assertEquals(bytes.size.toLong(), source.bytesRead, "downloaded once, into the cache")
            root.deleteRecursively()
        }

    @Test
    fun aMotionPhotoViewedAsAnOriginalSharesWithoutReadingItsStillAgain() =
        runTest {
            val still =
                ByteArrayOutputStream()
                    .also { out ->
                        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    }.toByteArray()
            val clip = ByteArray(20_000) { (it % 13).toByte() }
            source.put("PXL_1.MP.jpg", still + clip)
            val motion =
                OriginalFile(
                    "m",
                    "PXL_1.MP.jpg",
                    contentKey = "m",
                    locator = "PXL_1.MP.jpg",
                    source = source,
                    stillBytes = still.size.toLong(),
                )
            originals.view(motion)
            val before = source.bytesRead

            val shared = File((originals.share(listOf(motion to "PXL_1.MP.jpg")).single() as ItemExport.Done).path)

            assertContentEquals(still + clip, shared.readBytes())
            assertEquals(clip.size.toLong(), source.bytesRead - before, "only the clip was downloaded")
            root.deleteRecursively()
        }
}
