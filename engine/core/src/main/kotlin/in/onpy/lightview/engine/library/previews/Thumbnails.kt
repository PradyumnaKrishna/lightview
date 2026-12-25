// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.PendingThumbnails
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.db.writing
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.media.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.media.preview.PreviewCodec
import `in`.onpy.lightview.engine.media.preview.ThumbnailInput
import `in`.onpy.lightview.engine.media.preview.ThumbnailResult
import `in`.onpy.lightview.engine.media.tags.RawTags
import `in`.onpy.lightview.engine.work.Derivations
import java.io.File

/** Tiles come from kept data only, a master or the thumbnail embedded in the original, so none costs a download. */
internal class Thumbnails(
    private val catalog: CatalogDatabase,
    private val kept: KeptStore,
    private val files: PreviewFiles,
    private val codec: PreviewCodec,
    private val storage: LocalStorage,
    private val derivations: Derivations = Derivations(),
) {
    fun deriveThumbnails(
        sourceId: Long,
        keepGoing: () -> Boolean = { true },
        onDone: () -> Unit = {},
    ): ThumbnailReport {
        derivations.record(catalog)
        var report = ThumbnailReport()
        // Finding what is due reads every file, however few are asked for, so many batches come of one look.
        val page = ArrayDeque<PendingThumbnails>()
        while (true) {
            if (page.isEmpty()) page += catalog.previewQueries.pendingThumbnails(sourceId, PAGE).executeAsList()
            if (page.isEmpty()) return report
            val batch = stillDue(List(minOf(BATCH, page.size)) { page.removeFirst() })
            // Decode outside any transaction, then record the batch in one short one, so
            // status queries re-run once per batch and other writers never wait on a decode.
            val plans = mutableListOf<ThumbnailPlan>()
            try {
                for (item in batch) {
                    if (!keepGoing()) break
                    storage.check()?.let { return report.copy(finished = false, storageFull = it) }
                    plans += planThumbnail(item.content_key, item.orientation)
                    onDone()
                }
                record(plans)
            } catch (e: Exception) {
                return report.copy(finished = false, storageFull = LocalStorage.fullIn(e) ?: throw e)
            }
            plans.forEach { report = report.counting(it.from) }
            if (plans.size < batch.size) return report.copy(finished = false)
        }
    }

    /** Another stage may have made one, or archiving cleaned it up, since the page was read. */
    private fun stillDue(items: List<PendingThumbnails>): List<PendingThumbnails> {
        val due =
            catalog.previewQueries
                .thumbnailsDueAmong(items.map { it.asset_id })
                .executeAsList()
                .toSet()
        return items.filter { it.asset_id in due }
    }

    fun deriveThumbnail(contentKey: String, orientation: Long?, masterWebp: ByteArray? = null) {
        record(listOf(planThumbnail(contentKey, orientation, masterWebp)))
    }

    /** @property master null when [mirrorMaster] means "fetch again". */
    private class ThumbnailPlan(
        val contentKey: String,
        val from: ThumbnailFrom,
        val tier: String?,
        val rendered: ThumbnailResult.Encoded?,
        val mirrorMaster: Boolean,
        val master: String?,
        val superseded: File?,
    )

    /** Every plan leaves the item not pending once recorded, so a pass cannot loop on it. */
    private fun planThumbnail(contentKey: String, orientation: Long?, masterWebp: ByteArray? = null): ThumbnailPlan {
        val master = kept.master(contentKey)
        var mirrorMaster = false
        var masterState: String? = null
        if (master != null && master.failure != null) {
            mirrorMaster = true
            masterState = MASTER_UNDECODABLE
        } else if (master != null) {
            val file = files.master(contentKey)
            val rendered =
                if (file.isFile) {
                    render(contentKey, TIER_MASTER, ThumbnailInput.Master(masterWebp ?: file.readBytes()))
                } else {
                    null
                }
            // Missing file: fetch again. Unrenderable master: never retried for this version.
            mirrorMaster = true
            masterState =
                when {
                    rendered != null -> MASTER_KEPT
                    file.isFile -> MASTER_UNDECODABLE
                    else -> null
                }
            if (rendered != null) {
                return plan(contentKey, ThumbnailFrom.Master, TIER_MASTER, rendered, mirrorMaster, masterState)
            }
        }
        val embedded = embeddedPreview(contentKey, orientation)?.let { render(contentKey, TIER_EMBEDDED, it) }
        if (embedded != null) {
            return plan(contentKey, ThumbnailFrom.Embedded, TIER_EMBEDDED, embedded, mirrorMaster, masterState)
        }
        return plan(contentKey, ThumbnailFrom.Nothing, null, null, mirrorMaster, masterState)
    }

    private fun plan(
        contentKey: String,
        from: ThumbnailFrom,
        tier: String?,
        rendered: ThumbnailResult.Encoded?,
        mirrorMaster: Boolean,
        master: String?,
    ): ThumbnailPlan {
        val previous = catalog.previewQueries.stateOf(contentKey).executeAsOneOrNull()
        val oldTier = previous?.thumb_tier
        val oldVersion = previous?.thumb_version
        val old = if (oldTier != null && oldVersion != null) files.thumbnail(contentKey, oldTier, oldVersion) else null
        val new = tier?.let { files.thumbnail(contentKey, it, derivations.thumbnails) }
        return ThumbnailPlan(contentKey, from, tier, rendered, mirrorMaster, master, old.takeIf { it != new })
    }

    private fun record(plans: List<ThumbnailPlan>) {
        if (plans.isEmpty()) return
        catalog.writing {
            for (plan in plans) {
                if (plan.mirrorMaster) catalog.previewQueries.setMaster(plan.contentKey, plan.master)
                catalog.previewQueries.setThumbnail(
                    plan.contentKey,
                    derivations.thumbnails,
                    plan.tier,
                )
            }
        }
        plans.forEach { it.superseded?.delete() }
    }

    private fun render(contentKey: String, tier: String, input: ThumbnailInput): ThumbnailResult.Encoded? =
        when (val result = codec.thumbnail(input)) {
            is ThumbnailResult.Undecodable -> {
                null
            }

            is ThumbnailResult.Encoded -> {
                result.also {
                    files.write(files.thumbnail(contentKey, tier, derivations.thumbnails), it.image.bytes)
                }
            }
        }

    private fun embeddedPreview(contentKey: String, orientation: Long?): ThumbnailInput.Embedded? {
        val bytes = kept.embedded(contentKey) ?: return null
        val preview = kept.dump(contentKey)?.let { EmbeddedPreview.locate(RawTags.decode(it.tags)) } ?: return null
        return if (bytes.size == preview.length) ThumbnailInput.Embedded(preview, bytes, orientation?.toInt()) else null
    }

    private enum class ThumbnailFrom { Master, Embedded, Nothing }

    private fun ThumbnailReport.counting(from: ThumbnailFrom) =
        when (from) {
            ThumbnailFrom.Master -> copy(fromMasters = fromMasters + 1)
            ThumbnailFrom.Embedded -> copy(fromEmbedded = fromEmbedded + 1)
            ThumbnailFrom.Nothing -> copy(waitingForMaster = waitingForMaster + 1)
        }

    private companion object {
        const val TIER_MASTER = "master"
        const val TIER_EMBEDDED = "embedded"

        const val BATCH = 50

        const val PAGE = 1_000L
    }
}

internal data class ThumbnailReport(
    val fromMasters: Int = 0,
    val fromEmbedded: Int = 0,
    val waitingForMaster: Int = 0,
    val finished: Boolean = true,
    val storageFull: StorageFull? = null,
)
