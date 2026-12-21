// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.WrappedRemote
import java.text.Collator

/** As rclone has it: `root_folder_id`, else `team_drive`, else `root`; a `/` inside a name is `／`. */
data class DriveLocation(val rootFolderId: String, val path: String) {
    companion object {
        val PLAIN = DriveLocation("root", "")

        /** Null for a remote that isn't on Drive. */
        fun of(remote: WrappedRemote): DriveLocation? =
            if (remote.type != "drive") {
                null
            } else {
                DriveLocation(
                    remote.settings["root_folder_id"] ?: remote.settings["team_drive"] ?: "root",
                    remote.path.trim('/'),
                )
            }
    }
}

/**
 * @param location null when not known; the user pastes a link then.
 * @param names null for a folder that is not the library's (its name does not decrypt).
 */
class DriveFolders(
    private val drive: DriveSource,
    private val location: DriveLocation?,
    private val names: (String) -> String? = { it },
) {
    /** Matches names exactly; with a repeated name, the first Drive lists. */
    fun top(): Browse {
        val location = location ?: return Browse.NotFound
        var id = location.rootFolderId
        for (name in location.path
            .split('/')
            .filter { it.isNotEmpty() }
            .map { it.replace('／', '/') }) {
            id =
                when (val listing = folders(id)) {
                    is Listing.Failed -> return Browse.Failed(listing.error)
                    is Listing.Listed -> listing.dirs.firstOrNull { it.path == name }?.id ?: return Browse.NotFound
                }
        }
        return open(id)
    }

    /** Whether the keys fit is not judged here (a plain folder reached by a link has none); adding checks it. */
    fun open(id: String): Browse =
        when (val listing = folders(id)) {
            is Listing.Failed -> {
                Browse.Failed(listing.error)
            }

            is Listing.Listed -> {
                Browse.At(
                    id,
                    listing.dirs
                        .mapNotNull { dir -> names(dir.path)?.let { PickableFolder(dir.id, it) } }
                        .sortedWith(compareBy(Collator.getInstance()) { it.name }),
                )
            }
        }

    /** An ID not of Drive's shape never reaches a query. */
    private fun folders(id: String): Listing =
        if (DRIVE_ID.matches(id)) drive.folders(id) else Listing.Failed(SourceError.NotFound)

    companion object {
        private val LINK = Regex("""(?:/folders/|[?&]id=)([A-Za-z0-9_-]{10,})""")
        private val ID = Regex("""[A-Za-z0-9_-]{10,}""")

        private val DRIVE_ID = Regex("""[A-Za-z0-9_-]+""")

        fun folderIdOf(link: String): String? {
            val text = link.trim()
            return LINK.find(text)?.groupValues?.get(1) ?: text.takeIf { ID.matches(it) }
        }
    }
}

sealed interface Browse {
    data class At(val id: String, val folders: List<PickableFolder>) : Browse

    data object NotFound : Browse

    data object NoConfig : Browse

    data class Failed(val error: SourceError) : Browse
}

data class PickableFolder(val id: String, val name: String)

sealed interface Nesting {
    data class Inside(val root: String) : Nesting

    data class Holds(val root: String) : Nesting

    data object Apart : Nesting

    data class Unknown(val error: SourceError) : Nesting

    companion object {
        /** Costs a request per folder level, each way. */
        fun of(id: String, roots: List<String>, drive: (root: String) -> DriveSource): Nesting {
            for (root in roots.filter { it != id }) {
                for ((outer, inner, found) in listOf(Triple(root, id, Inside(root)), Triple(id, root, Holds(root)))) {
                    when (val presence = drive(outer).probe(inner)) {
                        Presence.Present -> return found
                        Presence.Gone -> Unit
                        is Presence.Unknown -> return Unknown(presence.error)
                    }
                }
            }
            return Apart
        }
    }
}
