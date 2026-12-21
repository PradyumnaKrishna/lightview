// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import java.io.IOException

internal inline fun <T> offlineOnDrop(message: String = "No connection", block: () -> T): T =
    try {
        block()
    } catch (e: IOException) {
        throw SourceException(SourceError.Offline, e.message ?: message, e)
    }

internal const val REASON_BYTES = 4096L
