// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.WrappedRemote
import java.text.Collator

/**
 * What browsing passes through that is no folder, so can't be added. Their IDs hold a colon, which no
 * Drive ID does.
 */
enum class DrivePlace(val id: String) {
    /** Lists the other places the account has. */
    Start(":start"),
    MyDrive("root"),
    SharedDrives(":shared-drives"),
    SharedWithMe(":shared-with-me"),
    ;

    companion object {
        fun of(id: String): DrivePlace? = entries.firstOrNull { it.id == id }
    }
}

/** As rclone has it: `root_folder_id`, else `team_drive`, else what is shared with the user, else `root`; a `/` inside a name is `／`. */
data class DriveLocation(val rootFolderId: String, val path: String) {
    companion object {
        val PLAIN = DriveLocation(DrivePlace.Start.id, "")

        /** Null for a remote that isn't on Drive. */
        fun of(remote: WrappedRemote): DriveLocation? =
            if (remote.type != "drive") {
                null
            } else {
                DriveLocation(
                    remote.settings["root_folder_id"]
                        ?: remote.settings["team_drive"]
                        ?: DrivePlace.SharedWithMe.id.takeIf { remote.settings["shared_with_me"] == "true" }
                        ?: "root",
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
    private val places: DrivePlaces,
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
        when (val listing = if (id == DrivePlace.Start.id) return start() else folders(id)) {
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

    /** A pasted link's folder, with its own name, which no listing gave. */
    fun openLinked(id: String): Browse =
        when (val at = open(id)) {
            is Browse.At -> {
                try {
                    at.copy(name = places.nameOf(id)?.let(names))
                } catch (e: SourceException) {
                    Browse.Failed(e.error)
                }
            }

            else -> {
                at
            }
        }

    /** An account with nothing shared starts in My Drive itself. */
    private fun start(): Browse =
        try {
            val shared =
                listOfNotNull(
                    DrivePlace.SharedDrives.takeIf { places.anySharedDrive() },
                    DrivePlace.SharedWithMe.takeIf { places.anySharedWithMe() },
                )
            if (shared.isEmpty()) {
                open(DrivePlace.MyDrive.id)
            } else {
                Browse.At(DrivePlace.Start.id, (listOf(DrivePlace.MyDrive) + shared).map { PickableFolder(it.id, "") })
            }
        } catch (e: SourceException) {
            Browse.Failed(e.error)
        }

    /** An ID not of Drive's shape never reaches a query. */
    private fun folders(id: String): Listing =
        when {
            id == DrivePlace.SharedDrives.id -> listed(places::sharedDrives)
            id == DrivePlace.SharedWithMe.id -> listed(places::sharedWithMe)
            DRIVE_ID.matches(id) -> drive.folders(id)
            else -> Listing.Failed(SourceError.NotFound)
        }

    private fun listed(folders: () -> List<PickableFolder>): Listing =
        try {
            Listing.Listed(emptyList(), folders().map { SourceDir(it.id, it.name) }, complete = true)
        } catch (e: SourceException) {
            Listing.Failed(e.error)
        }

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
    /** [name] is known only for a pasted link's folder. */
    data class At(val id: String, val folders: List<PickableFolder>, val name: String? = null) : Browse {
        val place: DrivePlace? get() = DrivePlace.of(id)
    }

    data object NotFound : Browse

    data object NoConfig : Browse

    data class Failed(val error: SourceError) : Browse
}

/** [name] is empty for a [place], which the app names. */
data class PickableFolder(val id: String, val name: String) {
    val place: DrivePlace? get() = DrivePlace.of(id)
}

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
