// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.UserSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser

internal fun inMemoryDatabases(context: Context): Databases =
    Databases(
        openCatalog(AndroidSqliteDriver(CatalogSchema, context, name = null)),
        openKept(AndroidSqliteDriver(KeptSchema, context, name = null)),
        openUser(AndroidSqliteDriver(UserSchema, context, name = null)),
        openDerived(AndroidSqliteDriver(DerivedSchema, context, name = null)),
    )
