// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.Manifest
import android.content.ContentUris
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** With a photo of another app's, the shell's: Android opens a trashed file by its path only for the app that made it. */
@RunWith(AndroidJUnit4::class)
class PhoneTrashTest {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PhoneMediaStore(context)
    private var id = 0L

    private val uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }

    @Before
    fun trashAPhotoOfTheShells() {
        automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        shell("screencap -p $PATH")
        shell("content call --uri content://media --method scan_file --arg $PATH")
        id =
            context.contentResolver
                .query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf(PATH.substringAfterLast('/')),
                    null,
                )!!
                .use {
                    it.moveToFirst()
                    it.getLong(0)
                }
        shell("content update --uri $uri --bind is_trashed:i:1")
    }

    @After
    fun delete() {
        shell("content delete --uri $uri")
    }

    @Test
    fun aTrashedPhotoTellsWhenItGoesAndIsReadWhole() {
        val until = assertNotNull(store.trashed()?.get(id))
        val shown = assertNotNull(store.shown(id))
        val bytes =
            store.open(id).use { file ->
                val all = ByteBuffer.allocate(file.size.toInt())
                while (all.hasRemaining() && file.read(all.position().toLong(), all) > 0) Unit
                all.array()
            }
        val whole = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, whole)

        assertEquals(30, Duration.between(Instant.now(), until).plusHours(1).toDays())
        assertNull(shown.path)
        assertEquals(shown.width to shown.height, whole.outWidth to whole.outHeight)
    }

    private companion object {
        const val PATH = "/sdcard/Pictures/light-view-trash-test.png"
    }
}
