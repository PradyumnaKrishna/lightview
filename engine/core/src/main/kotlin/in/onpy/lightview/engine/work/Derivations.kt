// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import com.drew.imaging.FileType
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.kept.db.Tag_dump
import `in`.onpy.lightview.engine.library.previews.Previews
import `in`.onpy.lightview.engine.media.tags.MediaRules
import `in`.onpy.lightview.engine.media.tags.RawTags
import `in`.onpy.lightview.engine.media.tags.TagReader

/**
 * Bumping [rules] or [thumbnails] re-derives from kept data with no downloads. Bumping [extractor]
 * reads the headers of the file types [extractorChanges] names again, and [decoder] downloads
 * originals that failed under an older decoder once more, both within the daily budget.
 */
data class Derivations(
    val extractor: Long = TagReader.EXTRACTOR_VERSION,
    val extractorChanges: Map<Long, Set<FileType>> = TagReader.EXTRACTOR_CHANGES,
    val rules: Long = MediaRules.RULES_VERSION,
    val thumbnails: Long = Previews.THUMB_VERSION,
    val decoder: Long = Previews.DECODER_VERSION,
) {
    /** Whether a kept dump stands for what the current extractor would read. */
    fun reuses(dump: Tag_dump): Boolean {
        if (dump.extractor_version >= extractor) return dump.extractor_version == extractor
        val type = RawTags.decode(dump.tags).values[TagReader.FILE_TYPE_TAG] ?: return false
        return (dump.extractor_version + 1..extractor).all { version ->
            extractorChanges[version]?.none { it.getName() == type } ?: false
        }
    }

    /** The catalog's `*_due` views read these to know what "current" means; record before each pass. */
    fun record(db: CatalogDatabase) {
        db.workQueries.setMetadataTarget(extractor, rules)
        db.workQueries.setThumbnailTarget(thumbnails)
    }
}
