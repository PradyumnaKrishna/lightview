// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.user.db.Choice_op
import `in`.onpy.lightview.engine.user.db.UserDatabase

/** Logs an album holding [item] as builds up to 0.7.0 did, so this build's writers and readers meet one. */
fun UserDatabase.logOldAlbum(item: Fingerprint, at: Long) {
    val album = "0b0a1b2c-3d4e-4f50-8a61-72839405a6b7"
    listOf(
        Choice_op("old-album", at, 0, "old", album, "album", "", "1"),
        Choice_op("old-name", at, 1, "old", album, "name", "", "Goa"),
        Choice_op("old-item", at, 2, "old", album, "item", item.hex, "1"),
    ).forEach(userQueries::putOp)
}
