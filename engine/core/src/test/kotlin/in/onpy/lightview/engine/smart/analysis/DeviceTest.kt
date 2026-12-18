// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Accelerator
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.Role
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
    private val encoder =
        r50.copy(
            role = Role.ImageEncoder,
            name = "image",
            profile = null,
            accelerator = Accelerator.Gpu,
        )

    private fun device(version: Long = 1, capable: Boolean = true, build: String = "os-1") =
        Device(markers, PhoneLoad.Idle, version, build, { capable })

    private fun started(exit: Device.Exit, version: Long = 1, capable: Boolean = true, build: String = "os-1") =
        device(version, capable, build).apply { lastExit(exit) }

    @Test
    fun `a native crash with r50 under XNNPACK keeps it on the CPU`() {
        assertTrue(started(Device.Exit.Other).accelerates(r50))

        assertFalse(started(Device.Exit.NativeCrash).accelerates(r50))
    }

    @Test
    fun `only a native crash inside a GPU call keeps the encoder on the CPU`() {
        assertTrue(started(Device.Exit.Other).accelerates(encoder))
        assertTrue(started(Device.Exit.NativeCrash).accelerates(encoder))

        val next = started(Device.Exit.Other).inAccelerator(encoder) { started(Device.Exit.NativeCrash) }

        assertFalse(next.accelerates(encoder))
    }

    @Test
    fun `a GPU crash's marker outlives an open tried before the next process started`() {
        val first = started(Device.Exit.Other).apply { accelerates(encoder) }

        first.inAccelerator(encoder) {
            val next = device()
            assertTrue(next.holds(encoder))
            assertFalse(next.accelerates(encoder))

            next.lastExit(Device.Exit.NativeCrash)
            assertFalse(next.accelerates(encoder))
        }
    }

    @Test
    fun `the GPU goes at its third refusal, and comes back with an OS update`() {
        val device = started(Device.Exit.Other)
        repeat(2) { device.refused(encoder, "values that aren't numbers") }
        assertTrue(device.accelerates(encoder))

        device.refused(encoder, "values that aren't numbers")
        assertFalse(device.accelerates(encoder))
        assertTrue(started(Device.Exit.Other, build = "os-2").accelerates(encoder))
    }

    @Test
    fun `memory exits with the encoder open hold it`() {
        started(Device.Exit.Other).accelerates(encoder)
        started(Device.Exit.Memory).accelerates(encoder)

        assertTrue(started(Device.Exit.Memory).holds(encoder))
    }

    @Test
    fun `a user's stop with r50 under XNNPACK leaves it accelerated`() {
        assertTrue(started(Device.Exit.Other).accelerates(r50))

        assertTrue(started(Device.Exit.Other).accelerates(r50))
    }

    @Test
    fun `an update releases r50 held by memory exits on the CPU`() {
        assertFalse(started(Device.Exit.Other, capable = false).accelerates(r50))
        assertFalse(started(Device.Exit.Memory, capable = false).accelerates(r50))

        assertTrue(started(Device.Exit.Memory).holds(r50))
        assertFalse(started(Device.Exit.Other, version = 2).holds(r50))
    }
}
