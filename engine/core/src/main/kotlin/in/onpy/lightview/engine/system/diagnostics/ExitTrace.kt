// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics

/**
 * The threads of an ANR dump that say why the app froze: the main thread, any thread holding a lock
 * it waits for, and Flutter's engine threads (`1.raster`, `1.io`), which the main thread waits on
 * while a surface is set up. Every other thread is dropped, and a path keeps only its file's name,
 * so a native frame still names its library (and its BuildId, to symbolise it).
 *
 * @return null when [dump] has no main thread
 */
object ExitTrace {
    fun of(dump: String): String? {
        val threads = threads(dump)
        val main = threads.firstOrNull { it.name == "main" } ?: return null
        val holders = HELD_BY.findAll(main.lines.joinToString("\n")).map { it.groupValues[1] }.toSet()
        return threads
            .filter { it === main || it.name.startsWith("1.") || it.tid in holders }
            .joinToString("\n") { thread ->
                (listOf(thread.lines.first()) + thread.lines.drop(1).filterNot { it.trimStart().startsWith("|") })
                    .take(MOST_LINES)
                    .joinToString("") { fileNamesOnly(it) + "\n" }
            }
    }

    private class Thread(val name: String, val tid: String?, val lines: List<String>)

    private fun threads(dump: String): List<Thread> {
        val threads = mutableListOf<Thread>()
        var lines: MutableList<String>? = null

        fun close() {
            val block = lines ?: return
            val header = block.first()
            threads += Thread(header.substring(1, header.indexOf('"', 1)), TID.find(header)?.groupValues?.get(1), block)
            lines = null
        }
        for (line in dump.lineSequence()) {
            when {
                line.startsWith('"') && line.indexOf('"', 1) > 0 -> {
                    close()
                    lines = mutableListOf(line)
                }

                line.isBlank() -> {
                    close()
                }

                else -> {
                    lines?.add(line)
                }
            }
        }
        close()
        return threads
    }

    private fun fileNamesOnly(line: String): String = PATH.replace(line) { it.value.substringAfterLast('/') }

    private const val MOST_LINES = 80
    private val TID = Regex("""\btid=(\d+)""")
    private val HELD_BY = Regex("""held by (?:thread|tid=)\s*(\d+)""")
    private val PATH = Regex("""(?<![\w.])/[^\s/]+/\S*""")
}
