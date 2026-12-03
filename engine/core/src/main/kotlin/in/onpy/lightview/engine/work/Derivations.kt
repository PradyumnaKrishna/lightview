// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.metadata.MediaRules
import `in`.onpy.lightview.engine.metadata.TagReader
import `in`.onpy.lightview.engine.preview.Previews

/**
 * Bumping [extractor], [rules] or [thumbnails] re-derives from kept data with no downloads.
 * [decoder] is the exception: originals that failed under an older decoder are downloaded
 * once more, within the daily budget.
 */
data class Derivations(
    val extractor: Long = TagReader.EXTRACTOR_VERSION,
    val rules: Long = MediaRules.RULES_VERSION,
    val thumbnails: Long = Previews.THUMB_VERSION,
    val decoder: Long = Previews.DECODER_VERSION,
) {
    /** The catalog's `*_due` views read these to know what "current" means; record before each pass. */
    fun record(db: CatalogDatabase) {
        db.workQueries.setMetadataTarget(extractor, rules)
        db.workQueries.setThumbnailTarget(thumbnails)
    }
}
