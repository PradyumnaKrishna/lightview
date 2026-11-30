// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.ml.ModelCatalog
import `in`.onpy.lightview.engine.ml.PhoneLoad
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val markers =
        File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "xnnpack-test",
        ).apply { deleteRecursively() }
    private val r50 =
        ModelCatalog.RELEASE.packs
            .flatMap { it.models }
            .single { it.name == "arcface-r50" }

    private fun started(exit: String?, version: Long = 1, capable: Boolean = true) =
        Device(markers, PhoneLoad.Idle, version) { capable }.apply { started(exit) }

    @Test
    fun aNativeCrashWithR50UnderXnnpackKeepsItOnTheCpu() {
        assertTrue(started(null).opening(r50))

        assertFalse(started(Reliability.NATIVE_CRASH).opening(r50))
    }

    @Test
    fun anOwnersStopWithR50UnderXnnpackLeavesItAccelerated() {
        assertTrue(started(null).opening(r50))

        assertTrue(started("stopped by the user").opening(r50))
    }

    @Test
    fun anUpdateReleasesR50HeldByMemoryExitsOnTheCpu() {
        assertFalse(started(null, capable = false).opening(r50))
        assertFalse(started(Reliability.LOW_MEMORY, capable = false).opening(r50))

        assertTrue(started(Reliability.LOW_MEMORY).holds(r50))
        assertFalse(started(null, version = 2).holds(r50))
    }
}
