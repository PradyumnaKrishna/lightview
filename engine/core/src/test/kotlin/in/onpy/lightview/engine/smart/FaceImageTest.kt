// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.Engine
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.testDatabases
import `in`.onpy.lightview.engine.testPlatform
import `in`.onpy.lightview.engine.testSmart
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class FaceImageTest {
    private val clock = MutableClock()

    @Test
    fun `a face keeps its crop once its photo is no longer on the phone`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            try {
                val made = File(root, "crop.jpg")
                val databases = testDatabases()
                val fingerprint = "a".repeat(64)
                val face = assertNotNull(FaceKey.parse("$fingerprint:250,250,750,750"))
                databases.catalog.peopleQueries.putFace(
                    People_face(face.toString(), fingerprint, "content", 250, 250, 750, 750, 0.9, null, null, null),
                )

                Engine(
                    testPlatform(root, clock, smart = testSmart(CachedOnly(made))),
                    databases,
                    Activity(clock),
                ).use {
                    assertEquals(made, it.smartFeatures.people.faceImage(face))
                }
            } finally {
                root.deleteRecursively()
            }
        }

    // Cuts nothing: the photo is gone, so only a crop made before can be shown.
    private class CachedOnly(private val made: File) : FaceImages {
        override fun cached(face: FaceKey, contentKey: String): File = made

        override fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File? = null

        override fun prune(faces: Collection<String>) = Unit
    }
}
