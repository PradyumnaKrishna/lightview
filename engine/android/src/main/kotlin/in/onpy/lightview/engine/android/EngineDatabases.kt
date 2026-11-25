// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.catalog.CatalogSchema
import `in`.onpy.lightview.engine.catalog.DerivedSchema
import `in`.onpy.lightview.engine.catalog.KeptSchema
import `in`.onpy.lightview.engine.catalog.SquashedSchema
import `in`.onpy.lightview.engine.catalog.UserSchema
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openDerived
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.store.KeptStore
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.io.File

/**
 * Opens the engine's four databases in no-backup storage: they hold decrypted file
 * names, header bytes and which items are hidden, so they must stay out of device
 * backups (backups to a file and Drive sync carry what matters instead).
 *
 * - `catalog.db` is rebuildable from a listing plus `kept.db` and `user.db`.
 * - `kept.db` holds what cost bandwidth and is never rebuilt; it lives beside the
 *   catalog rather than in the cache, so clearing the cache cannot lose it.
 * - `user.db` holds the user's choices (marks, albums); nothing rebuilds it, but a file from
 *   before the current schema is replaced, as sync and backups carry the choices.
 * - `derived.db` holds what smart features found in photos: rebuilt from kept previews
 *   with no downloads, but hours of work, so it outlives a catalog rebuild.
 *
 * Opening may create schemas or replace an older file, except `kept.db`, which is opened as written; call it off the main thread.
 */
internal object EngineDatabases {
    class Opened(
        val catalog: CatalogDatabase,
        val kept: KeptStore,
        val user: UserDatabase,
        val derived: DerivedDatabase,
    )

    fun open(context: Context): Opened {
        val catalog = driver(context, CatalogSchema, "catalog.db", foreignKeys = true, replaceOlder = true)
        val kept = driver(context, KeptSchema, "kept.db", foreignKeys = false, replaceOlder = false)
        // Album items cascade with their album.
        val user = driver(context, UserSchema, "user.db", foreignKeys = true, replaceOlder = true)
        val derived = driver(context, DerivedSchema, "derived.db", foreignKeys = false, replaceOlder = true)
        return Opened(openCatalog(catalog), openKept(kept), openUser(user), openDerived(derived))
    }

    private fun storedVersion(file: File): Long? =
        try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version.toLong() }
        } catch (_: SQLiteException) {
            null
        }

    private fun driver(
        context: Context,
        schema: SquashedSchema,
        name: String,
        foreignKeys: Boolean,
        replaceOlder: Boolean,
    ): AndroidSqliteDriver {
        if (replaceOlder) schema.discardIfOlder(File(context.noBackupFilesDir, name), ::storedVersion)
        return AndroidSqliteDriver(
            schema = schema,
            context = context,
            name = name,
            callback =
                object : AndroidSqliteDriver.Callback(schema) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(foreignKeys)
                        db.enableWriteAheadLogging()
                    }
                },
            useNoBackupDirectory = true,
        )
    }
}
