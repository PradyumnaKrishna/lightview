// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.system.settings.PreviewScope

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
