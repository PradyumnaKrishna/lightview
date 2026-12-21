// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.browse.DownloadTracker
import `in`.onpy.lightview.engine.browse.ExportRun
import `in`.onpy.lightview.engine.browse.ItemExport
import `in`.onpy.lightview.engine.browse.OriginalFile
import `in`.onpy.lightview.engine.catalog.db.Asset_content
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.ownerCause
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** Saving and sharing what the user picked; hidden items are refused, the phone's own are shared from where they are. */
class Exports internal constructor(
    private val catalog: CatalogDatabase,
    private val files: PreviewFiles,
    private val rules: OwnerReadRules,
    private val ports: BrowsePorts,
    private val io: CoroutineContext,
) {
    suspend fun saveOriginals(assetIds: List<String>): ExportRun =
        originals(assetIds, ports.downloads::save) { files, tracker -> files.map { ports.originals.save(it, tracker) } }

    /** Reads nothing from the source, so sharing previews never downloads. */
    suspend fun sharePreviews(assetIds: List<String>): List<ItemExport> =
        withContext(io) {
            val share = ports.originals.startShare()
            exportable(assetIds).map { found ->
                val content =
                    when (found) {
                        is Exportable.Found -> found.content
                        is Exportable.Refused -> return@map found.why
                    }
                val preview =
                    files
                        .master(content.content_key)
                        .takeIf { content.kind == MediaKind.Image && it.isFile }
                        ?: return@map ItemExport.NoPreview
                try {
                    ItemExport.Done(
                        share.copy(preview, "${content.name.substringBeforeLast('.')}.${preview.extension}").path,
                    )
                } catch (e: IOException) {
                    ItemExport.Failed(e.ownerCause())
                }
            }
        }

    suspend fun shareOriginals(assetIds: List<String>): ExportRun =
        originals(assetIds, ports.downloads::share, ports.originals::share)

    // One rule for both: the whole export waits for Wi-Fi, and refused items keep their place among the results.
    private suspend fun originals(
        assetIds: List<String>,
        notice: suspend (Int, Long, Boolean, suspend (DownloadTracker) -> ExportRun) -> ExportRun?,
        export: suspend (List<OriginalFile>, DownloadTracker) -> List<ItemExport>,
    ): ExportRun =
        rules.gate.reading {
            withContext(io) {
                val items = exportable(assetIds)
                if (rules.waitsForWifi() && items.any { it is Exportable.Found }) {
                    return@withContext ExportRun(assetIds.map { ItemExport.WaitingForWifi })
                }
                val found = items.filterIsInstance<Exportable.Found>().map { it.content }
                notice(found.size, found.sumOf { it.size }, videos(found)) { tracker ->
                    val done = export(found.map(rules::fileOf), tracker).iterator()
                    ExportRun(
                        items.map {
                            when (it) {
                                is Exportable.Found -> done.next()
                                is Exportable.Refused -> it.why
                            }
                        },
                    )
                } ?: ExportRun(emptyList(), stopped = true)
            }
        }

    private sealed interface Exportable {
        class Found(val content: Asset_content) : Exportable

        class Refused(val why: ItemExport) : Exportable
    }

    private fun exportable(assetIds: List<String>): List<Exportable> {
        val hidden = hiddenAmong(assetIds)
        return assetIds.map { id ->
            if (id in hidden) return@map Exportable.Refused(ItemExport.Hidden)
            val content =
                catalog.previewQueries.contentOf(id).executeAsOneOrNull()
                    ?: return@map Exportable.Refused(ItemExport.Gone)
            onPhone(content)?.let(Exportable::Refused) ?: Exportable.Found(content)
        }
    }

    private fun videos(found: List<Asset_content>) = found.isNotEmpty() && found.all { it.kind == MediaKind.Video }

    private fun hiddenAmong(assetIds: List<String>): Set<String> =
        assetIds.chunked(IN_CHUNK).flatMapTo(HashSet()) { catalog.userMirrorQueries.hiddenAmong(it).executeAsList() }

    private fun onPhone(content: Asset_content): ItemExport.OnPhone? =
        if (rules.onPhone(content.source_id)) {
            ItemExport.OnPhone(ports.display.link(PhoneSource.idOf(content.locator)), content.name)
        } else {
            null
        }
}
