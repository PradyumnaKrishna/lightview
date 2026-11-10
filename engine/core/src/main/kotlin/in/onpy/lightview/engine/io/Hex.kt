// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

/** These bytes as lowercase hex, two characters each: digests named in files and keys. */
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
