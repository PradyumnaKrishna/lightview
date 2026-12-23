// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import `in`.onpy.lightview.engine.catalog.db.Asset
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.LibrarySourceQueries
import `in`.onpy.lightview.engine.catalog.db.PreviewQueries
import `in`.onpy.lightview.engine.catalog.db.Scan_run
import `in`.onpy.lightview.engine.catalog.db.Source_object
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.LocalDate
import java.time.ZoneOffset

/** The engine's four databases, opened through their schemas. Their owner closes the drivers. */
class Databases(catalog: SqlDriver, kept: SqlDriver, user: SqlDriver, derived: SqlDriver) {
    val catalog: CatalogDatabase = openCatalog(catalog)
    val kept: KeptStore = openKept(kept)
    val user: UserDatabase = openUser(user)
    val derived: DerivedDatabase = openDerived(derived)

    internal val derivedFile = DatabaseFile(derived)
    internal val files = listOf(DatabaseFile(catalog), DatabaseFile(kept), DatabaseFile(user), derivedFile)
}

/** The phone's own photo holding [contentKey], by its media store id; null when it is not on the phone. */
internal fun PreviewQueries.phoneIdOf(contentKey: String): Long? =
    phoneLocatorOf(contentKey).executeAsOneOrNull()?.let(PhoneSource::idOf)

internal fun LibrarySourceQueries.onPhone(sourceId: Long): Boolean = byId(sourceId).executeAsOneOrNull()?.on_phone == 1L

/** Browse.sq's `:mark` for every photo neither hidden nor archived. */
internal const val SHOWN_MARK = ""

/** Well under SQLite's limit on bound parameters. */
const val IN_CHUNK = 500

internal const val DAY_MILLIS = 86_400_000L

/** Stored times are wall-clock millis read as UTC. */
internal fun LocalDate.startMillis() = atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

fun openCatalog(driver: SqlDriver): CatalogDatabase {
    val kind = TextColumn(MediaKind.entries, MediaKind::dbValue)
    return CatalogDatabase(
        driver,
        assetAdapter = Asset.Adapter(kind),
        scan_runAdapter = Scan_run.Adapter(TextColumn(ScanStatus.entries, ScanStatus::dbValue)),
        source_objectAdapter = Source_object.Adapter(kind),
    ).also { ensureSchema(driver, CatalogSchema) }
}

fun openKept(driver: SqlDriver): KeptStore = KeptStore(driver.also { ensureSchema(it, KeptSchema) })

fun openUser(driver: SqlDriver): UserDatabase = UserDatabase(driver).also { ensureSchema(driver, UserSchema) }

fun openDerived(driver: SqlDriver): DerivedDatabase =
    DerivedDatabase(driver).also { ensureSchema(driver, DerivedSchema) }

/**
 * The version lives in `user_version`, where Android's `SupportSQLiteOpenHelper` keeps it, so a driver that already
 * created or migrated the schema leaves nothing to do. SQLite turns foreign keys off per connection by default.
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
