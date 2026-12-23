// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ModelRegistryTest {
    @Test
    fun `the bundled registry provides all five roles`() {
        val registry = ModelRegistry.bundled

        assertEquals(Role.entries.toSet(), registry.keys)
        assertNotNull(ModelCatalog.RELEASE.model(Role.FaceDetector).image)
        assertEquals("face_detector", ModelRegistry.nameOf(Role.FaceDetector))
        assertEquals("face_recognizer", ModelCatalog.RELEASE.model(Role.FaceEmbedder).name)
    }

    @Test
    fun `parsing picks the top sha256 under a slot while mirrors resolve any sha256`() {
        val current = "a".repeat(64)
        val older = "b".repeat(64)
        val json =
            """
            {
              "version": 1,
              "models": {
                "face_detector": {
                  "$current": {
                    "component": "people",
                    "file": "new.onnx",
                    "bytes": 100,
                    "urls": ["https://example.test/new"],
                    "licence": { "name": "GPL-3.0", "url": "https://example.test/l", "text": "t" }
                  },
                  "$older": {
                    "urls": ["https://example.test/old-1", "https://example.test/old-2"]
                  }
                },
                "face_recognizer": {
                  "$current": {
                    "component": "people",
                    "file": "rec.onnx",
                    "bytes": 100,
                    "urls": ["https://example.test/rec"],
                    "licence": { "name": "MIT", "url": "https://example.test/l", "text": "t" }
                  }
                },
                "image_encoder": {
                  "$current": {
                    "component": "photoSearch",
                    "file": "img.tflite",
                    "bytes": 100,
                    "urls": ["https://example.test/img"],
                    "licence": { "name": "Apache-2.0", "url": "https://example.test/l", "text": "t" }
                  }
                },
                "text_encoder": {
                  "$current": {
                    "component": "photoSearch",
                    "file": "txt.onnx",
                    "bytes": 100,
                    "urls": ["https://example.test/txt"],
                    "licence": { "name": "Apache-2.0", "url": "https://example.test/l", "text": "t" }
                  }
                },
                "tokenizer": {
                  "$current": {
                    "component": "photoSearch",
                    "file": "tok.model",
                    "bytes": 100,
                    "urls": ["https://example.test/tok"],
                    "licence": { "name": "Apache-2.0", "url": "https://example.test/l", "text": "t" }
                  }
                }
              }
            }
            """.trimIndent()

        val parsed = assertNotNull(ModelRegistry.parse(json))
        assertEquals(current, parsed.getValue(Role.FaceDetector).sha256)
        assertEquals("new.onnx", parsed.getValue(Role.FaceDetector).file)
        assertEquals(
            listOf("https://example.test/old-1", "https://example.test/old-2"),
            ModelRegistry.mirrors(json, older),
        )
        assertNull(ModelRegistry.mirrors(json, "c".repeat(64)))
    }
}
