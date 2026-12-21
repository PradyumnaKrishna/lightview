// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.library.connections.FolderSources
import `in`.onpy.lightview.engine.smart.analysis.ModelSource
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
