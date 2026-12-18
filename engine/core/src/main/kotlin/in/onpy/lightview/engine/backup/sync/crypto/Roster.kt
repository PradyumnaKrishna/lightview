// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.crypto

class Roster(private val signKeys: Map<String, ByteArray>) {
    fun signKeyOf(stream: String): ByteArray? = signKeys[stream]

    val streams: Set<String> get() = signKeys.keys

    /** Changes whenever the members do, so files that waited under another stamp are read again. */
    val stamp: String get() = signKeys.keys.sorted().joinToString(",")
}
