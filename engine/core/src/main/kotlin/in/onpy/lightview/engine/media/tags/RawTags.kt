// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Values are library-neutral text (ISO instants, `n/d`) so kept dumps stay readable across extractor upgrades. */
@JvmInline
value class RawTags(val values: Map<String, String>) {
    operator fun get(key: String): String? = values[key]

    fun first(vararg keys: String): String? = keys.firstNotNullOfOrNull { values[it] }

    /** gzip-compressed `key<TAB>value` lines, escaped so multi-line values round-trip exactly. */
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).bufferedWriter().use { writer ->
            for ((key, value) in values) {
                writer
                    .append(escape(key))
                    .append('\t')
                    .append(escape(value))
                    .append('\n')
            }
        }
        return out.toByteArray()
    }

    companion object {
        fun decode(bytes: ByteArray): RawTags {
            val text = GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader().use { it.readText() }
            return RawTags(
                text.split('\n').filter { it.isNotEmpty() }.associate { line ->
                    val tab = line.indexOf('\t')
                    unescape(line.substring(0, tab)) to unescape(line.substring(tab + 1))
                },
            )
        }

        private fun escape(s: String) =
            s
                .replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\n", "\\n")
                .replace("\r", "\\r")

        private fun unescape(s: String): String {
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    out.append(
                        when (s[i + 1]) {
                            't' -> '\t'
                            'n' -> '\n'
                            'r' -> '\r'
                            else -> s[i + 1]
                        },
                    )
                    i += 2
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }
    }
}
