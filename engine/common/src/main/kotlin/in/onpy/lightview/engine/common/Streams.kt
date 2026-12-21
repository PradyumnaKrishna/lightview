// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.sql.SQLException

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

/**
 * sqlite-jdbc carries `SQLITE_FULL` as an error code, Android's `SQLiteFullException` has no type the JVM
 * engine can name, and a file write's `ENOSPC` is only in a message: Java's `IOException`, or Android's
 * `ErrnoException` under the one libcore rethrows.
 */
@EngineInternal
fun diskFullIn(e: Throwable): Throwable? =
    generateSequence(e) { it.cause }
        .take(MAX_CAUSES)
        .firstOrNull { it.isDiskFull() }

private fun Throwable.isDiskFull(): Boolean =
    (this is SQLException && errorCode == SQLITE_FULL) ||
        javaClass.simpleName == "SQLiteFullException" ||
        message.orEmpty().let { "ENOSPC" in it || "No space left" in it }

private const val SQLITE_FULL = 13
private const val MAX_CAUSES = 8
