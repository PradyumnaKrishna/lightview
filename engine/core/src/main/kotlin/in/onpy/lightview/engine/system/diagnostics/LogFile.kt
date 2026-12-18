// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics
import `in`.onpy.lightview.engine.source.SourceException
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant

/**
 * Android's own log rolls over within minutes, so what went wrong before would be lost.
 * Like the [DiagnosticsReport], it names no file, folder or device: a failure is written by
 * its classes and frames only, never its message, which may quote a name, and a line loses
 * any absolute path, which the model runtimes' own messages carry.
 */
class LogFile(private val dir: File, private val most: Long = 1L shl 20, private val clock: Clock = Clock.systemUTC()) {
    private val current = File(dir, "engine.log")
    private val older = File(dir, "engine.1.log")

    @Synchronized
    fun write(level: Char, message: String, error: Throwable? = null) {
        val line =
            buildString {
                append(Instant.now(clock))
                    .append(' ')
                    .append(level)
                    .append(' ')
                    .append(withoutPaths(message))
                    .append('\n')
                error?.let { append(failure(it)) }
            }
        try {
            dir.mkdirs()
            if (current.length() + line.length > most && current.exists()) {
                older.delete()
                current.renameTo(older)
            }
            current.appendText(line)
        } catch (_: IOException) {
            // Dropped: the log never fails the work it records.
        }
    }

    @Synchronized
    fun text(): String =
        listOf(older, current).filter(File::exists).joinToString("") {
            try {
                it.readText()
            } catch (_: IOException) {
                ""
            }
        }

    companion object {
        private const val FRAMES = 12
        private val PATH = Regex("""(?<![\w.])/[^\s/]+/\S*""")

        fun withoutPaths(message: String): String = PATH.replace(message, "<path>")

        fun failure(error: Throwable): String =
            buildString {
                var e: Throwable? = error
                var first = true
                while (e != null) {
                    append(if (first) "  " else "  caused by ").append(e.javaClass.name)
                    if (e is SourceException) append(" (").append(e.error.name).append(')')
                    append('\n')
                    e.stackTrace.take(FRAMES).forEach { append("    at ").append(it).append('\n') }
                    first = false
                    e = e.cause?.takeIf { it !== e }
                }
            }
    }
}
