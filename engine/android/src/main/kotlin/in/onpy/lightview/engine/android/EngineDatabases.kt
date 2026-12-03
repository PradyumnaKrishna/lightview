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
 * No-backup storage: the databases hold decrypted file names, header bytes and which items are
 * hidden. `kept.db` holds what cost bandwidth and is never rebuilt, so it is never replaced and
 * lives outside the cache. `derived.db` is rebuildable but takes hours, so it outlives a catalog
 * rebuild.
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
