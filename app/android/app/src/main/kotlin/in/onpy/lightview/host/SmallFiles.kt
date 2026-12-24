// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.ContentResolver
import android.net.Uri
import `in`.onpy.lightview.engine.common.readBytesUpTo
import java.io.IOException

/** A config file the user picked, such as an rclone.conf or a Google client file: a few KB, never more. */
internal fun ContentResolver.readSmall(uri: Uri): String? =
    try {
        openInputStream(uri)?.use { it.readBytesUpTo(MAX_CONFIG_BYTES) }?.decodeToString()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

private const val MAX_CONFIG_BYTES = 1 shl 20
