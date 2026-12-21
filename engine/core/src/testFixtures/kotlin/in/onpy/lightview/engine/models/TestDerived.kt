// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase

fun testDerived(): DerivedDatabase = openDerived(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))
