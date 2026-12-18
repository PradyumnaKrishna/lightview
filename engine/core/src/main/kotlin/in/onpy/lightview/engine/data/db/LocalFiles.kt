// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import java.io.File

/** One definition, so the engine and the storage measurement name the same files. */
class LocalFiles(val root: File) {
    fun database(name: String) = File(root, name)

    val masters = File(root, "kept/masters")

    val thumbnails = File(root, "thumbs")

    val previews = PreviewFiles(masters, thumbnails)

    val models = File(root, "models")

    internal val modelWants = File(root, "model-downloads")

    internal val pipelineRequests = File(root, "pipeline.json")

    internal val xnnpack = File(root, "xnnpack")

    /** Older builds kept every sync intent's secret in this one file; start deletes it. */
    internal val legacyIntentSecrets = File(root, "sync.intents.enc")
}
