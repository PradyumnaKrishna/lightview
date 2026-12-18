// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import java.io.File

/** One definition, so the engine and the storage measurement name the same files. */
class LocalFiles(val root: File) {
    fun database(name: String) = File(root, name)

    val masters = File(root, "kept/masters")

    val thumbnails = File(root, "thumbs")
}
