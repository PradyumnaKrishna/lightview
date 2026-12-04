// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.ColumnAdapter
import kotlin.enums.EnumEntries

class TextColumn<E : Enum<E>>(private val values: EnumEntries<E>, private val text: (E) -> String) :
    ColumnAdapter<E, String> {
    override fun decode(databaseValue: String): E = values.first { text(it) == databaseValue }

    override fun encode(value: E): String = text(value)
}
