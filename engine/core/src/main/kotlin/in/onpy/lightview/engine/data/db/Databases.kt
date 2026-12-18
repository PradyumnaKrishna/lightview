// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.user.db.UserDatabase

/** The engine's four databases, opened through their schemas. */
class Databases(
    val catalog: CatalogDatabase,
    val kept: KeptStore,
    val user: UserDatabase,
    val derived: DerivedDatabase,
)
