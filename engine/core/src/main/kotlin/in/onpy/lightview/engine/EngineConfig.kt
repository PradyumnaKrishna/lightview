// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.models.ModelSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.drive.DRIVE_API

/**
 * Where the engine reaches beyond the phone. A release build uses [RELEASE]; tests and the debug
 * build's fake Drive point it elsewhere.
 *
 * @property sources a source for a folder kind the engine doesn't know, for tests.
 */
class EngineConfig(
    val driveApi: String = DRIVE_API,
    val models: ModelSource = ModelSource.RELEASE,
    val sources: FolderSources = FolderSources.NONE,
) {
    companion object {
        val RELEASE = EngineConfig()
    }
}

/** Opens a folder of a kind the engine doesn't know; null leaves it to the engine. */
fun interface FolderSources {
    fun sourceFor(kind: String, root: String): MediaSource?

    companion object {
        val NONE = FolderSources { _, _ -> null }
    }
}
