// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PreprocessorConfigTest {
    @Test
    fun `parses a Hugging Face config and rescales normalized means and stds to 0-255`() {
        val contract =
            assertNotNull(
                PreprocessorConfig.parse(
                    """
                    {
                      "size": {"width": 384, "height": 320},
                      "do_rescale": true,
                      "rescale_factor": 0.00392156862745098,
                      "image_mean": [0.5, 0.5, 0.5],
                      "image_std": [0.25, 0.25, 0.25],
                      "data_format": "channels_first",
                      "pad_value": 114,
                      "input": "pixel_values",
                      "outputs": ["image_embeds"],
                      "dimension": 768
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(384, contract.width)
        assertEquals(320, contract.height)
        assertEquals(127.5f, contract.mean, 1e-3f)
        assertEquals(63.75f, contract.std, 1e-3f)
        assertEquals(114, contract.pad)
        assertEquals(ModelPack.Contract.Layout.Nchw, contract.layout)
        assertEquals("pixel_values", contract.input)
        assertEquals(listOf("image_embeds"), contract.outputs)
        assertEquals(768, contract.dimension)
    }

    @Test
    fun `parses array size, channels_last and nonzero sub-one mean without rescale`() {
        val contract =
            assertNotNull(
                PreprocessorConfig.parse(
                    """
                    {
                      "size": [112, 112],
                      "do_rescale": false,
                      "rescale_factor": 0.00392156862745098,
                      "image_mean": [127.5, 127.5, 127.5],
                      "image_std": 128.0,
                      "data_format": "nhwc",
                      "input": "input",
                      "outputs": ["embedding"],
                      "dimension": 512
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(112, contract.width)
        assertEquals(112, contract.height)
        assertEquals(127.5f, contract.mean)
        assertEquals(128f, contract.std)
        assertEquals(ModelPack.Contract.Layout.Nhwc, contract.layout)
        assertEquals(512, contract.dimension)
    }

    @Test
    fun `a rescale factor without do_rescale still converts means and stds`() {
        val contract =
            assertNotNull(
                PreprocessorConfig.parse(
                    """
                    {
                      "size": {"width": 224, "height": 224},
                      "rescale_factor": 0.00392156862745098,
                      "image_mean": 0.0,
                      "image_std": 1.0,
                      "data_format": "channels_last",
                      "pad_value": 0
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(0f, contract.mean)
        assertEquals(255f, contract.std, 1e-2f)
        assertEquals(ModelPack.Contract.Layout.Nhwc, contract.layout)
        assertEquals("input", contract.input)
        assertEquals(emptyList(), contract.outputs)
        assertEquals(0, contract.dimension)
    }

    @Test
    fun `keeps per-channel means and stds when they differ`() {
        val contract =
            assertNotNull(
                PreprocessorConfig.parse(
                    """
                    {
                      "size": {"width": 4, "height": 4},
                      "do_rescale": false,
                      "image_mean": [1, 2, 3],
                      "image_std": [4, 5, 6]
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(listOf(1f, 2f, 3f), contract.meanChannels)
        assertEquals(listOf(4f, 5f, 6f), contract.stdChannels)
        assertEquals(2f, contract.meanOf(1))
        assertEquals(6f, contract.stdOf(2))
    }

    @Test
    fun `malformed configs parse to null`() {
        assertNull(PreprocessorConfig.parse("""{"size": {"width": 0, "height": 10}}"""))
        assertNull(PreprocessorConfig.parse("""{"image_mean": [1, 2]}"""))
        assertNull(PreprocessorConfig.parse("not json"))
    }
}
