// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.kept.db.KeptDatabase

/**
 * Opens the engine's two databases in no-backup storage: they hold decrypted file
 * names and header bytes, so they must stay out of device backups.
 *
 * - `catalog.db` is rebuildable from a listing plus `kept.db`.
 * - `kept.db` holds what cost bandwidth and is never rebuilt; it lives beside the
 *   catalog rather than in the cache, so clearing the cache cannot lose it.
 *
 * Opening may create or migrate schemas; call it off the main thread.
 */
internal object EngineDatabases {
    fun open(context: Context): Pair<CatalogDatabase, KeptDatabase> {
        val catalog =
            AndroidSqliteDriver(
                schema = CatalogDatabase.Schema,
                context = context,
                name = "catalog.db",
                callback =
                    object : AndroidSqliteDriver.Callback(CatalogDatabase.Schema) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            db.setForeignKeyConstraintsEnabled(true)
                            db.enableWriteAheadLogging()
                        }
                    },
                useNoBackupDirectory = true,
            )
        val kept =
            AndroidSqliteDriver(
                schema = KeptDatabase.Schema,
                context = context,
                name = "kept.db",
                callback =
                    object : AndroidSqliteDriver.Callback(KeptDatabase.Schema) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            db.enableWriteAheadLogging()
                        }
                    },
                useNoBackupDirectory = true,
            )
        return openCatalog(catalog) to openKept(kept)
    }
}
