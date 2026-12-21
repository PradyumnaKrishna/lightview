// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What Android code shows is read from `engine/android/src/main/res/values/strings.xml`, so it can be
 * translated. In the files that build a notification, a channel, an ending or a share, no literal holds
 * a sentence, and none is a label: a one-word literal elsewhere is an ID, a key or a MIME type.
 */
class NoticeWordingArchitectureTest {
    private val root = File("../..").canonicalFile

    @Test
    fun `notices hold no sentence or label literal`() {
        val files =
            listOf("engine/android/src/main/kotlin", "app/android/app/src/main/kotlin")
                .flatMap {
                    root
                        .resolve(it)
                        .walk()
                        .filter { file -> file.extension == "kt" }
                        .toList()
                }.filter { NOTICE.containsMatchIn(it.readText()) }
        val found =
            files.flatMap { file ->
                val code =
                    file
                        .readText()
                        .replace(COMMENT, "")
                        .lines()
                        .filterNot { line -> SKIPPED.any { it in line } }
                        .joinToString("\n")
                (SENTENCE.findAll(code) + LABEL.findAll(code)).map { "${file.name}: ${it.value.trim()}" }
            }

        assertTrue(files.size >= 10, "scanned only ${files.size} files")
        assertEquals(emptyList(), found)
    }

    private companion object {
        val NOTICE =
            Regex("""android\.app\.Notification|NotificationCompat|NotificationChannel\(|EXTRA_SUBJECT|Ending\(""")
        val COMMENT = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val SKIPPED = listOf("Log.")
        val SENTENCE = Regex(""""[^"\n]*[A-Za-z] +[A-Za-z$][^"\n]*"""")
        val LABEL =
            Regex(
                """(Action\.Builder\([^,]*,|NotificationChannel\([^,]*,|EXTRA_SUBJECT,|""" +
                    """\.bigText\(|Ending\(|\.setContentTitle\(|\.setContentText\()\s*"[^"\n]*"""",
            )
    }
}
