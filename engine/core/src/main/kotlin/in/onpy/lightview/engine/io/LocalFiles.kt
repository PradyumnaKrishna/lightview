// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import java.io.File

/**
 * Where the engine keeps its files inside the app's no-backup storage [root]: the
 * three databases, kept master previews and derived thumbnails. One definition, so a
 * full backup and its restore name the same files the engine uses.
 */
class LocalFiles(val root: File) {
    fun database(name: String) = File(root, name)

    val masters = File(root, "kept/masters")

    val thumbnails = File(root, "thumbs")
}
