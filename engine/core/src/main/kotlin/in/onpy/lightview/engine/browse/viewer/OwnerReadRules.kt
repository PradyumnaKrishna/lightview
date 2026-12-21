// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.browse.OriginalFile
import `in`.onpy.lightview.engine.catalog.db.Asset_content
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.data.db.onPhone
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.PhoneState
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.flow.StateFlow

/**
 * The rules every read the user waits for keeps: counted against the day but never limited, held back on a metered
 * network unless originals may use mobile data, and ahead of background reads ([gate]). Reads built on [source] are
 * counted by construction; each caller asks [waitsForWifi] and holds [gate] itself.
 */
internal class OwnerReadRules(
    private val catalog: CatalogDatabase,
    private val sources: Sources,
    private val budget: DownloadBudget,
    private val prefs: Preference<WorkPreferences>,
    private val phone: StateFlow<PhoneState>,
    val gate: OwnerReadGate,
) {
    fun source(sourceId: Long): MediaSource = MeteredMediaSource(sources.of(sourceId), budget)

    fun onPhone(sourceId: Long): Boolean = catalog.librarySourceQueries.onPhone(sourceId)

    fun fileOf(content: Asset_content): OriginalFile =
        OriginalFile(
            assetId = content.asset_id,
            name = content.name,
            contentKey = content.content_key,
            locator = content.locator,
            source = source(content.source_id),
            stillBytes = content.motion_video_length?.let { content.size - it },
            size = content.size,
        )

    fun waitsForWifi(): Boolean = MobileData.Originals !in prefs.value.onMobile && phone.value.metered
}
