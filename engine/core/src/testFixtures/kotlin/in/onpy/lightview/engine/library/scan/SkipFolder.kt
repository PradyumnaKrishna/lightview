// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.scan

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/** Skips [path] in the catalog as `Subfolders.show` would, without the user's choices. */
fun CatalogDatabase.skipFolder(sourceId: Long, path: String, skipped: Boolean) {
    transaction {
        if (skipped) {
            librarySourceQueries.skip(sourceId, path)
        } else {
            librarySourceQueries.unskip(sourceId, path)
            scanRunQueries.releaseHolds(sourceId)
        }
    }
}
