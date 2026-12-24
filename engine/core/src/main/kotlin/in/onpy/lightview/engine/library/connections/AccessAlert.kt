// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.library.scan.FolderWalks
import `in`.onpy.lightview.engine.library.scan.Scanner
import java.time.Instant

/** At most one at a time, the first that holds: signed out, then access lost, then stale. */
sealed interface AccessAlert {
    val key: String

    /** [accounts] is empty when no account was ever signed in here for the folders. */
    data class SignedOut(val accounts: List<String>) : AccessAlert {
        override val key = "signed-out:${accounts.joinToString("|")}"
    }

    data class AccessLost(val folders: List<String>) : AccessAlert {
        override val key = "access-lost:${folders.joinToString("|")}"
    }

    /** [since] is null when [folder] was never checked in full. */
    data class NotChecked(val folder: String, val since: Instant?) : AccessAlert {
        override val key = "not-checked:$folder"
    }

    companion object {
        /** While [paused] no folder is told as unchecked: resuming lists them. A sign-out or lost access still is. */
        fun of(
            signedOut: SignedOut?,
            walks: List<FolderWalks>,
            lost: List<String>,
            now: Instant,
            paused: Boolean = false,
        ): AccessAlert? {
            if (walks.isEmpty()) return null
            if (signedOut != null) return signedOut
            if (lost.isNotEmpty()) return AccessLost(lost)
            if (paused) return null
            return walks
                .filter { it.late(now, Scanner.OVERDUE_AFTER) }
                .minByOrNull { it.finished ?: Instant.EPOCH }
                ?.let { NotChecked(it.folder, it.finished) }
        }
    }
}

/** Shown outside the app, where the user sees it without opening it. */
fun interface AccessNotices {
    /** Posts [alert] once, or clears the one shown when there is none. */
    fun show(alert: AccessAlert?)
}
