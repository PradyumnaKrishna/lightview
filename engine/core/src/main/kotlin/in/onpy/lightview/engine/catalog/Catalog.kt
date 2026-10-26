// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/**
 * Opens the catalog on [driver], creating or migrating the schema as needed.
 *
 * The schema version lives in SQLite's `user_version`, the same place Android's
 * `SupportSQLiteOpenHelper` keeps it, so a driver that already created or migrated
 * the schema (as `AndroidSqliteDriver` does) leaves nothing to do here.
 * Foreign keys are enabled per connection because SQLite leaves them off by default.
 *
 * @throws IllegalStateException when the file was written by a newer schema version.
 */
fun openCatalog(driver: SqlDriver): CatalogDatabase {
    driver.execute(null, "PRAGMA foreign_keys = ON", 0)
    val target = CatalogDatabase.Schema.version
    val current =
        driver
            .executeQuery(null, "PRAGMA user_version", { cursor ->
                QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
            }, 0)
            .value
    check(current <= target) { "Catalog schema $current is newer than this app's $target" }
    val db = CatalogDatabase(driver)
    if (current < target) {
        db.transaction {
            if (current == 0L) {
                CatalogDatabase.Schema.create(driver)
            } else {
                CatalogDatabase.Schema.migrate(driver, current, target)
            }
            driver.execute(null, "PRAGMA user_version = $target", 0)
        }
    }
    return db
}
