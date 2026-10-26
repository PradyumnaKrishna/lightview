// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Debug builds only: hooks for integration tests on the `lightview/debug` channel.
 * `addFixtureFolder` adds [FixtureDocumentsProvider]'s tree as a library folder and
 * answers `added` or `alreadyAdded`. Release and profile builds register nothing.
 */
internal object DebugHooks {
    fun register(messenger: BinaryMessenger, scope: CoroutineScope, engine: suspend () -> LightViewEngine) {
        MethodChannel(messenger, "lightview/debug").setMethodCallHandler { call, result ->
            when (call.method) {
                "addFixtureFolder" -> {
                    scope.launch {
                        when (engine().addFolder(FixtureDocumentsProvider.treeUri)) {
                            is AddFolderResult.Added -> result.success("added")
                            is AddFolderResult.AlreadyAdded -> result.success("alreadyAdded")
                            AddFolderResult.GrantRejected -> result.error("grant", "Fixture folder rejected", null)
                        }
                    }
                }

                else -> {
                    result.notImplemented()
                }
            }
        }
    }
}
