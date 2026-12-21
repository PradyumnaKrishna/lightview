// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

/**
 * The remote an rclone crypt remote wraps, as rclone's file describes it: its [type], the [path] after its
 * name, and the [settings] kept from its section, never a token, a client or a key.
 */
data class WrappedRemote(val type: String, val path: String, val settings: Map<String, String>)
