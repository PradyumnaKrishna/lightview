// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.content.Context
import android.net.Uri
import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.ImportResult
import `in`.onpy.lightview.engine.android.LightViewEngine
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug builds only: hooks for integration tests on the `lightview/debug` channel.
 * Release and profile builds register nothing.
 *
 * - `addFixtureFolder` adds [FixtureDocumentsProvider]'s tree as a library folder and
 *   answers `added` or `alreadyAdded`.
 * - `moveFixture {from, to}` moves a fixture file, keeping its modified time, as a move
 *   in the cloud would; paths are relative to `files/fixtures`.
 * - `importFile {path}` imports an export file from `files/`, as the file picker would
 *   hand it over, and answers `matched,waiting`.
 */
internal object DebugHooks {
    fun register(
        messenger: BinaryMessenger,
        scope: CoroutineScope,
        engine: suspend () -> LightViewEngine,
        context: Context,
    ) {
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

                "moveFixture" -> {
                    val root = File(context.filesDir, "fixtures")
                    val from = File(root, call.argument<String>("from")!!)
                    val to = File(root, call.argument<String>("to")!!)
                    to.parentFile!!.mkdirs()
                    if (from.renameTo(to)) result.success(null) else result.error("move", "Could not move $from", null)
                }

                "importFile" -> {
                    val file = File(context.filesDir, call.argument<String>("path")!!)
                    scope.launch {
                        when (val imported = engine().choices.import(Uri.fromFile(file))) {
                            is ImportResult.Imported -> {
                                result.success(
                                    "${imported.report.matched},${imported.report.waiting}",
                                )
                            }

                            else -> {
                                result.error("import", imported.toString(), null)
                            }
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
