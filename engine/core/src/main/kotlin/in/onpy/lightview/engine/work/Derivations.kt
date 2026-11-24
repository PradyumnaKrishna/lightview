// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.metadata.MediaRules
import `in`.onpy.lightview.engine.metadata.TagReader
import `in`.onpy.lightview.engine.ml.Analysis
import `in`.onpy.lightview.engine.preview.Previews

/**
 * The versions of everything the engine derives, which say when derived data is out of
 * date. Bumping [extractor], [rules], [thumbnails], [faces] or [image] re-derives from kept
 * data with no downloads. [decoder] is the exception: originals that
 * failed under an older decoder are downloaded once more, within the daily budget.
 *
 * [faces] and [image] are our own pre-processing of a smart feature's analysis (decoding,
 * alignment, what is kept of the model's output); with the installed pack's id and version
 * they make its derivation (`ModelPack.derivation`).
 *
 * The defaults are the engine's own; tests bump one to see what re-derives.
 */
data class Derivations(
    val extractor: Long = TagReader.EXTRACTOR_VERSION,
    val rules: Long = MediaRules.RULES_VERSION,
    val thumbnails: Long = Previews.THUMB_VERSION,
    val decoder: Long = Previews.DECODER_VERSION,
    val faces: Long = Analysis.FACES_VERSION,
    val image: Long = Analysis.IMAGE_VERSION,
) {
    /**
     * Records the targets in the catalog, so its `*_due` views (shared by work queries
     * and status) know what "current" means. Each pass records them before working; the
     * engine records them when it opens.
     */
    fun record(db: CatalogDatabase) {
        db.workQueries.setMetadataTarget(extractor, rules)
        db.workQueries.setThumbnailTarget(thumbnails)
    }
}
