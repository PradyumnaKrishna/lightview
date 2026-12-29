// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.content.ContentUris
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.models.PhoneOriginals.Original
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class PhoneOriginalsTest {
    @Test
    fun aDamagedVideoIsUndecodableNotUnavailable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "damaged.mp4") }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, name)!!
        try {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(ByteArray(4_096) { i -> i.toByte() }) }

            val original = PhoneMediaStore(context).originals.decode(ContentUris.parseId(uri), 512)

            assertEquals(Original.Undecodable, original)
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }
}
