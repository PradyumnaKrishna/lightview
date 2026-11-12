// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.source.SourceError

/**
 * Whether a later attempt may succeed without the user: a dropped connection or a
 * server error may, while lost access or an expired sign-in waits for them (and is
 * shown as such), so retrying it would only spend battery.
 */
internal val SourceError.mayPassOnItsOwn: Boolean
    get() = this != SourceError.PermissionRevoked && this != SourceError.AuthExpired

/** [days] is null when no daily limit is set. */
data class PreviewEstimate(
    val scope: PreviewScope,
    val items: Long,
    val downloadBytes: Long,
    val storageBytes: Long,
    val days: Long?,
)

enum class Start {
    Started,

    SignedOut,
}
