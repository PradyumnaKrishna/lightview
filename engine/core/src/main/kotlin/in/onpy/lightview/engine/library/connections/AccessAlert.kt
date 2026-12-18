// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import java.time.Duration
import java.time.Instant

/** At most one at a time, the first that holds: signed out, then access lost, then stale. */
sealed interface AccessAlert {
    val key: String

    data object SignedOut : AccessAlert {
        override val key = "signed-out"
    }

    data class AccessLost(val folders: List<String>) : AccessAlert {
        override val key = "access-lost:${folders.joinToString("|")}"
    }

    /** [since] is null when [folder] was never checked in full. */
    data class NotChecked(val folder: String, val since: Instant?) : AccessAlert {
        override val key = "not-checked:$folder"
    }

    companion object {
        val STALE: Duration = Duration.ofDays(3)

        /** @param walks each folder's name and when its last complete walk ended, if ever. */
        fun of(signedIn: Boolean, walks: List<Pair<String, Instant?>>, lost: List<String>, now: Instant): AccessAlert? {
            if (walks.isEmpty()) return null
            if (!signedIn) return SignedOut
            if (lost.isNotEmpty()) return AccessLost(lost)
            val due = now.minus(STALE)
            return walks
                .filter { (_, finished) -> (finished ?: Instant.EPOCH) < due }
                .minByOrNull { it.second ?: Instant.EPOCH }
                ?.let { (folder, finished) -> NotChecked(folder, finished) }
        }
    }
}

/** Shown outside the app, where the user sees it without opening it. */
fun interface AccessNotices {
    /** Posts [alert] once, or clears the one shown when there is none. */
    fun show(alert: AccessAlert?)
}
