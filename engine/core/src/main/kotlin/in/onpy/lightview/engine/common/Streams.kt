// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** A result of exactly [limit] bytes may mean more remains. Not `readNBytes`, which needs API 33. */
fun InputStream.readBytesUpTo(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
