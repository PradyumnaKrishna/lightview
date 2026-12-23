// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class EngineDatabasesTest {
    @Test
    fun quarantineKeepsTheCorruptDatabaseAndItsSidecars() {
        val cacheDir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = File(cacheDir, "quarantine-${System.nanoTime()}").apply { mkdirs() }
        val db = File(dir, "kept.db").apply { writeBytes(byteArrayOf(1)) }
        val wal = File(dir, "kept.db-wal").apply { writeBytes(byteArrayOf(2)) }
        val shm = File(dir, "kept.db-shm").apply { writeBytes(byteArrayOf(3)) }

        val target = quarantineCorruptDatabase(db, now = 1234)

        assertNotNull(target)
        assertEquals("kept.db.corrupt-1234", target.name)
        assertTrue(byteArrayOf(1).contentEquals(target.readBytes()))
        assertTrue(byteArrayOf(2).contentEquals(File(dir, "kept.db.corrupt-1234-wal").readBytes()))
        assertTrue(byteArrayOf(3).contentEquals(File(dir, "kept.db.corrupt-1234-shm").readBytes()))
        assertFalse(db.exists())
        assertFalse(wal.exists())
        assertFalse(shm.exists())
        dir.deleteRecursively()
    }
}
