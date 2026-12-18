// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.health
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

        /** @param walks each folder's name and when its last complete walk ended (epoch millis), if ever. */
        fun of(signedIn: Boolean, walks: List<Pair<String, Long?>>, lost: List<String>, now: Instant): AccessAlert? {
            if (walks.isEmpty()) return null
            if (!signedIn) return SignedOut
            if (lost.isNotEmpty()) return AccessLost(lost)
            val due = now.minus(STALE).toEpochMilli()
            return walks
                .filter { (_, finished) -> (finished ?: 0) < due }
                .minByOrNull { it.second ?: 0 }
                ?.let { (folder, finished) -> NotChecked(folder, finished?.let(Instant::ofEpochMilli)) }
        }
    }
}
