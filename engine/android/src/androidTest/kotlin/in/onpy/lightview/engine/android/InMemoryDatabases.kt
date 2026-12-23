// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.UserSchema

internal fun inMemoryDatabases(context: Context): Databases =
    Databases(
        AndroidSqliteDriver(CatalogSchema, context, name = null),
        AndroidSqliteDriver(KeptSchema, context, name = null),
        AndroidSqliteDriver(UserSchema, context, name = null),
        AndroidSqliteDriver(DerivedSchema, context, name = null),
    )
