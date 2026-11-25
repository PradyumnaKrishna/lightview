// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.user.db.UserDatabase

/**
 * Opens the catalog on [driver], creating its schema when there is none.
 * The engine is the catalog's only writer.
 */
fun openCatalog(driver: SqlDriver): CatalogDatabase =
    CatalogDatabase(driver).also { ensureSchema(driver, CatalogSchema) }

/** Opens the kept stores (header blocks and tag dumps); see `Kept.sq`. */
fun openKept(driver: SqlDriver): KeptStore = KeptStore(KeptDatabase(driver).also { ensureSchema(driver, KeptSchema) })

/** Opens the user's choices (marks, albums); see `User.sq` and `UserData`. */
fun openUser(driver: SqlDriver): UserDatabase = UserDatabase(driver).also { ensureSchema(driver, UserSchema) }

/** Opens what the Analysis stage found in photos; see `Derived.sq` and `DerivedStore`. */
fun openDerived(driver: SqlDriver): DerivedDatabase =
    DerivedDatabase(driver).also { ensureSchema(driver, DerivedSchema) }

/**
 * Creates [schema] when the file has none, or migrates `kept.db`, inside one transaction.
 *
 * The version lives in SQLite's `user_version`, where Android's
 * `SupportSQLiteOpenHelper` keeps it, so a driver that already created or migrated
 * the schema (as `AndroidSqliteDriver` does) leaves nothing to do here. Foreign keys
 * are enabled per connection because SQLite leaves them off by default.
 *
 * @throws IllegalStateException when the file was written by a newer schema version.
 */
private fun ensureSchema(driver: SqlDriver, schema: SqlSchema<QueryResult.Value<Unit>>) {
    driver.execute(null, "PRAGMA foreign_keys = ON", 0)
    val target = schema.version
    val current =
        driver
            .executeQuery(null, "PRAGMA user_version", { cursor ->
                QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
            }, 0)
            .value
    check(current <= target) { "Schema version $current is newer than this app's $target" }
    if (current == target) return
    // SQLDelight's own transaction, so it holds one connection whatever the driver's pooling.
    object : TransacterImpl(driver) {}.transaction {
        if (current == 0L) schema.create(driver) else schema.migrate(driver, current, target)
        driver.execute(null, "PRAGMA user_version = $target", 0)
    }
}
