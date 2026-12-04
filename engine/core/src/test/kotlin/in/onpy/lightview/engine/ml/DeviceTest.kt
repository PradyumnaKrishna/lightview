// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceTest {
    private val markers = Files.createTempDirectory("xnnpack-test").toFile()
    private val r50 =
        ModelCatalog.RELEASE.packs
            .flatMap { it.models }
            .single { it.name == "arcface-r50" }

    private fun started(exit: Device.Exit, version: Long = 1, capable: Boolean = true) =
        Device(markers, PhoneLoad.Idle, version, { capable }).apply { started(exit) }

    @Test
    fun `a native crash with r50 under XNNPACK keeps it on the CPU`() {
        assertTrue(started(Device.Exit.Other).opening(r50))

        assertFalse(started(Device.Exit.NativeCrash).opening(r50))
    }

    @Test
    fun `a user's stop with r50 under XNNPACK leaves it accelerated`() {
        assertTrue(started(Device.Exit.Other).opening(r50))

        assertTrue(started(Device.Exit.Other).opening(r50))
    }

    @Test
    fun `an update releases r50 held by memory exits on the CPU`() {
        assertFalse(started(Device.Exit.Other, capable = false).opening(r50))
        assertFalse(started(Device.Exit.Memory, capable = false).opening(r50))

        assertTrue(started(Device.Exit.Memory).holds(r50))
        assertFalse(started(Device.Exit.Other, version = 2).holds(r50))
    }
}
