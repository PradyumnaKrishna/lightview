// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.photosearch

import `in`.onpy.lightview.engine.models.orElse
import org.json.JSONObject
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The reference is Hugging Face's tokenizer on each query as the engine sends it, lowercased,
 * with the padding left out.
 */
class SentencePieceTest {
    private val model =
        File(System.getProperty("lightview.fixtures") ?: ".cache/fixtures", "models")
            .listFiles { file -> file.isFile && file.extension == "model" }
            ?.singleOrNull()
            ?: File(".missing-tokenizer-model")

    @Test
    fun `gives the reference IDs for every query`() {
        assumeTrue(model.isFile, "fixtures not built; run tools/fixtures/build.sh")
        val tokenizer = SentencePiece.read(model).orElse { error(it.detail) }
        val reference = JSONObject(javaClass.getResource("/tokenizer-tokens.json")!!.readText())
        val length = reference.getInt("length")
        val cases = reference.getJSONArray("cases")
        val wrong =
            (0 until cases.length()).map(cases::getJSONObject).mapNotNull { case ->
                val query = case.getString("query")
                val ids = case.getJSONArray("ids")
                val expected = List(length) { ids.optInt(it, 0) }
                val actual = tokenizer.ids(query, length).toList()
                if (actual == expected) null else "$query\n  expected $expected\n  actual   $actual"
            }
        assertEquals(emptyList(), wrong)
    }
}
