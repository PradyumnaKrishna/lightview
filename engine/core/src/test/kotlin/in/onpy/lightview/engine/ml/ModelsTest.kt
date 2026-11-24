// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ModelsTest {
    private val root = Files.createTempDirectory("models").toFile()
    private val catalog = fakeCatalog()
    private val models = Models(root, catalog)
    private val pack = catalog.packFor(Component.People)

    private fun staged(write: (ModelPack.Model) -> ByteArray = { fakeModelBytes(it.file) }): File =
        models.staging(pack).also { dir -> pack.models.forEach { File(dir, it.file).writeBytes(write(it)) } }

    @Test
    fun `a pack whose files match their pins is installed`() {
        assertEquals(Models.Install.Installed, models.install(pack, staged()))

        assertIs<Models.State.On>(models.state(Component.People))
    }

    @Test
    fun `a file that doesn't match its pin installs nothing`() {
        val outcome = models.install(pack, staged { "other bytes".toByteArray() })

        assertIs<Models.Install.HashMismatch>(outcome)
        assertEquals(Models.State.Off, models.state(Component.People))
    }

    @Test
    fun `an install a dead process left is cleaned away`() {
        staged()

        Models(root, catalog).cleanUp()

        assertEquals(emptyList(), root.list()!!.toList())
        assertEquals(Models.State.Off, models.state(Component.People))
    }

    @Test
    fun `removing a component deletes its files`() {
        models.installFake(pack)

        models.remove(Component.People)

        assertEquals(Models.State.Off, models.state(Component.People))
        assertEquals(emptyList(), root.list()!!.toList())
    }
}
