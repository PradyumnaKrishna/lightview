// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.data.choices.readIgnoredProblems
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.SquashedSchema
import `in`.onpy.lightview.engine.data.db.UserSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.io.File

/**
 * No-backup storage: the databases hold decrypted file names, header bytes and which items are
 * hidden. `kept.db` holds what cost bandwidth and is never rebuilt, so it is never replaced and
 * lives outside the cache. `derived.db` is rebuildable but takes hours, so it outlives a catalog
 * rebuild.
 */
internal object EngineDatabases {
    fun open(context: Context): Databases {
        val user = openUser(driver(context, UserSchema, "user.db", foreignKeys = false, replaceOlder = true))
        val catalog =
            driver(context, CatalogSchema, "catalog.db", foreignKeys = true, replaceOlder = true) { old, version ->
                keepIgnored(context, old, version, user)
            }
        val kept = driver(context, KeptSchema, "kept.db", foreignKeys = false, replaceOlder = false)
        val derived = driver(context, DerivedSchema, "derived.db", foreignKeys = false, replaceOlder = true)
        return Databases(openCatalog(catalog), openKept(kept), user, openDerived(derived))
    }

    /** Opened as the version it is, so nothing migrates it. One that can't be read has nothing to give. */
    private fun keepIgnored(context: Context, old: File, version: Long, user: UserDatabase) {
        val asItIs =
            object : SqlSchema<QueryResult.Value<Unit>> {
                override val version = version

                override fun create(driver: SqlDriver) = QueryResult.Unit

                override fun migrate(
                    driver: SqlDriver,
                    oldVersion: Long,
                    newVersion: Long,
                    vararg callbacks: AfterVersion,
                ) = QueryResult.Unit
            }
        val rows =
            try {
                AndroidSqliteDriver(asItIs, context, old.name, useNoBackupDirectory = true).use {
                    readIgnoredProblems(it)
                }
            } catch (_: SQLiteException) {
                return
            }
        if (rows.isEmpty()) return
        // Destination write failures (e.g. disk full) must propagate so the old catalog is not discarded.
        user.transaction { rows.forEach { (stage, key) -> user.userQueries.ignoreProblem(stage, key) } }
    }

    // Reading a version must never delete a database: an unreadable one is left for quarantine or recovery.
    private val keepOnCorruption = DatabaseErrorHandler { }

    private fun storedVersion(file: File): Long? =
        try {
            SQLiteDatabase
                .openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, keepOnCorruption)
                .use { it.version.toLong() }
        } catch (_: SQLiteException) {
            null
        }

    private fun driver(
        context: Context,
        schema: SquashedSchema,
        name: String,
        foreignKeys: Boolean,
        replaceOlder: Boolean,
        keep: (File, Long) -> Unit = { _, _ -> },
    ): AndroidSqliteDriver {
        if (replaceOlder) schema.discardIfOlder(File(context.noBackupFilesDir, name), ::storedVersion, keep)
        val irreplaceable = name == "user.db" || name == "kept.db"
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

                    override fun onCorruption(db: SupportSQLiteDatabase) {
                        if (!irreplaceable) {
                            super.onCorruption(db)
                            return
                        }
                        val path = db.path
                        try {
                            db.close()
                        } catch (_: Exception) {
                        }
                        if (path != null) quarantineCorruptDatabase(File(path))
                    }
                },
            useNoBackupDirectory = true,
        )
    }
}

/**
 * Renames [file] and its SQLite sidecars aside instead of deleting them, so a corrupt user or kept
 * database can still be inspected or recovered. Returns the quarantined main file.
 */
internal fun quarantineCorruptDatabase(file: File, now: Long = System.currentTimeMillis()): File? {
    if (file.path.isBlank() || file.path.startsWith(":")) return null
    val suffixes = listOf("", "-wal", "-shm", "-journal")
    if (suffixes.none { File(file.path + it).exists() }) return null
    var target = File(file.path + ".corrupt-$now")
    var attempt = 1
    while (suffixes.any { File(target.path + it).exists() }) {
        target = File(file.path + ".corrupt-$now-${attempt++}")
    }
    suffixes.forEach { suffix ->
        val source = File(file.path + suffix)
        if (source.exists()) source.renameTo(File(target.path + suffix))
    }
    return target.takeIf { it.exists() }
}
