// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.io.LocalFiles
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.user.db.UserDatabase

/**
 * Opens the engine's three databases in no-backup storage: they hold decrypted file
 * names, header bytes and which items are hidden, so they must stay out of device
 * backups (a full backup or a choices export moves them instead).
 *
 * - `catalog.db` is rebuildable from a listing plus `kept.db` and `user.db`.
 * - `kept.db` holds what cost bandwidth and is never rebuilt; it lives beside the
 *   catalog rather than in the cache, so clearing the cache cannot lose it.
 * - `user.db` holds the user's choices (marks, albums) and is never rebuilt.
 *
 * Opening first applies a restore staged from a full backup (see [Backups.stage]),
 * so it replaces the files before anything has them open. It may create or migrate
 * schemas; call it off the main thread.
 */
internal object EngineDatabases {
    class Opened(val catalog: CatalogDatabase, val kept: KeptDatabase, val user: UserDatabase)

    fun open(context: Context): Opened {
        Backups.restoreStaging(context, LocalFiles(context.noBackupFilesDir)).applyIfReady()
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
        val user =
            AndroidSqliteDriver(
                schema = UserDatabase.Schema,
                context = context,
                name = "user.db",
                callback =
                    object : AndroidSqliteDriver.Callback(UserDatabase.Schema) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            // Album items cascade with their album.
                            db.setForeignKeyConstraintsEnabled(true)
                            db.enableWriteAheadLogging()
                        }
                    },
                useNoBackupDirectory = true,
            )
        return Opened(openCatalog(catalog), openKept(kept), openUser(user))
    }
}
