// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModelsTest {
    private val root = Files.createTempDirectory("models").toFile()
    private val catalog = fakeCatalog()
    private val models = Models(root, catalog.packs)
    private val pack = catalog.packOf(catalog.model(Role.FaceDetector))

    private fun staged(write: (Model) -> ByteArray = { fakeModelBytes(it.file) }): File =
        models.staging(pack).also { dir -> pack.models.forEach { File(dir, it.file).writeBytes(write(it)) } }

    @Test
    fun `a pack whose files match their pins is installed`() {
        assertEquals(Models.Install.Installed, models.install(pack, staged()))

        assertIs<Models.State.On>(models.state(pack))
    }

    @Test
    fun `a file that doesn't match its pin installs nothing`() {
        val outcome = models.install(pack, staged { "other bytes".toByteArray() })

        assertIs<Models.Install.HashMismatch>(outcome)
        assertEquals(Models.State.Off, models.state(pack))
    }

    @Test
    fun `a download a dead process left is kept to resume, unless its pack is no longer offered`() {
        staged()

        Models(root, catalog.packs).cleanUp()
        assertTrue(models.staged(pack).isDirectory)

        Models(root, listOf(pack.copy(version = pack.version + 1))).cleanUp()
        assertEquals(emptyList(), root.list()!!.toList())
    }

    @Test
    fun `removing a component deletes its files`() {
        models.installFake(pack)

        models.remove(Component.People)

        assertEquals(Models.State.Off, models.state(pack))
        assertEquals(emptyList(), root.list()!!.toList())
    }

    private fun addOn(): ModelPack {
        val bytes = fakeModelBytes("add-on.onnx")
        val hash = sha256(bytes)
        val contract = pack.model(Role.FaceDetector).contract
        return ModelPack(
            id = "fake-add-on",
            version = 1,
            component = Component.People,
            downloads =
                listOf(
                    ModelPack.Download(
                        "https://huggingface.co/fake/add-on.onnx",
                        hash,
                        bytes.size.toLong(),
                        "add-on.onnx",
                    ),
                ),
            models = listOf(Model(Role.FaceDetector, "add-on", "add-on.onnx", hash, bytes.size.toLong(), contract)),
            licence = pack.licence,
        )
    }

    @Test
    fun `installing an add-on pack leaves the base installed`() {
        val both = Models(root, listOf(pack, addOn()))
        both.installFake(pack)

        both.installFake(addOn())

        assertIs<Models.State.On>(both.state(pack))
        assertIs<Models.State.On>(both.state(addOn()))
    }

    @Test
    fun `removing a component deletes its add-on packs too`() {
        val both = Models(root, listOf(pack, addOn()))
        both.installFake(pack)
        both.installFake(addOn())

        both.remove(Component.People)

        assertEquals(emptyList(), root.list()!!.toList())
    }

    @Test
    fun `a pack whose version this release replaced is cleaned away`() {
        models.installFake(pack)

        Models(root, listOf(pack.copy(version = pack.version + 1))).cleanUp()

        assertEquals(emptyList(), root.list()!!.toList())
    }

    @Test
    fun `a renamed pack with the same pinned files is adopted instead of re-downloaded`() {
        models.installFake(pack)
        val renamed = pack.copy(id = "renamed-pack")
        val next = Models(root, listOf(renamed))

        next.cleanUp()

        assertIs<Models.State.On>(next.state(renamed))
        assertEquals(listOf("renamed-pack-v${renamed.version}"), root.list()!!.toList())
    }
}
