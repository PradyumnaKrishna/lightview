// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.OFF
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.ON
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.SWITCH
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Op
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.user.db.Library_folder
import `in`.onpy.lightview.engine.user.db.UserDatabase
import `in`.onpy.lightview.engine.user.db.UserQueries

/** [cryptCheck] tells whether a crypt config opens the folder; [shown] is this device's own choice. */
data class LibraryFolder(
    val key: String,
    val kind: String,
    val name: String,
    val cryptCheck: String?,
    val shown: Boolean,
    /** The Google account that reads a Drive folder; null for the phone's, or until an account takes it. */
    val account: String? = null,
    /** The crypt config that opens an encrypted folder, by its key among those imported. */
    val crypt: String? = null,
) {
    val root: String get() = key.substringAfter(':')
}

/** `drive:<Drive folder ID>`, alike whether the folder is read plain or through crypt. */
fun folderKey(kind: String, root: String): String = "${kind.substringBefore('-')}:$root"

/** The phone's own photos: one folder, whose choices never leave the phone, as no other device can read it. */
val PHONE_KEY = folderKey(FolderKind.Phone.dbValue, "")

/**
 * The folder list, names, crypt checks and everywhere-exclusions are operations, so they sync and survive a
 * catalog rebuild; what this device shows or hides inside stays here. `folder` follows the fold.
 */
class FolderChoices internal constructor(private val log: ChoiceLog, private val projection: Kind, user: UserDatabase) {
    internal val choices = user.userQueries

    @Volatile private var lastFold: Pair<Long, FolderFold>? = null

    /** Asked for every file read in the background, so kept until the next choice. */
    fun folded(): FolderFold {
        val generation = choices.generation().executeAsOne()
        return lastFold?.takeIf { it.first == generation }?.second
            ?: choices.folded().also { lastFold = generation to it }
    }

    /** Also shows the folder here; one already in the library keeps its name. */
    fun addFolder(kind: String, root: String, name: String, access: FolderAccess = FolderAccess.NONE) =
        log.locked {
            val key = folderKey(kind, root)
            val now = choices.libraryFolder(key).executeAsOneOrNull()
            val ops =
                listOfNotNull(
                    Op(key, FOLDER, value = kind).takeIf { now?.kind != kind },
                    Op(key, FOLDER_NAME, value = folderName(name, root)).takeIf { now == null },
                ) + access.ops(key, now)
            log.write(ops, copy = projection::follow, local = { choices.show(key) })
        }

    /** False when [key] is not in the library, as for every folder write. */
    fun renameFolder(key: String, name: DisplayName): Boolean =
        folderWrite(key) { listOf(Op(key, FOLDER_NAME, value = name.value)) }

    /** [fromLibrary] also removes it from the library, so no device shows it; choices and backed-up data stay. */
    fun removeFolder(key: String, fromLibrary: Boolean): Boolean =
        log.locked {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@locked false
            log.write(
                listOfNotNull(Op(key, FOLDER, value = null).takeIf { fromLibrary }),
                copy = projection::follow,
                local = { choices.unshow(key) },
            )
            true
        }

    fun showFolder(key: String): Boolean =
        log.locked {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@locked false
            log.write(emptyList(), copy = projection::follow, local = { choices.show(key) })
            true
        }

    /** Nulls leave what the folder reads with as it is. */
    fun setAccess(key: String, access: FolderAccess): Boolean =
        folderWrite(key) { access.ops(key, choices.libraryFolder(key).executeAsOneOrNull()) }

    /** Only files directly in [dir]; folders inside it keep their own choice. */
    fun excludeEverywhere(key: String, dir: String, excluded: Boolean): Boolean =
        folderWrite(key) { listOf(Op(key, EXCLUDED, dir, if (excluded) ON else OFF)) }

    /**
     * [path] is below the root, as walks name it; folders inside keep their own choice. Showing also clears
     * the choice in the places [key] moved from.
     */
    fun skipHere(key: String, path: String, skipped: Boolean) {
        require(path.isNotEmpty()) { "The library folder itself can't be skipped" }
        log.write(
            emptyList(),
            copy = projection::follow,
            local = {
                if (skipped) {
                    choices.skipHere(key, path)
                } else {
                    (listOf(key) + folded().earlierPlacesOf(key)).forEach { choices.unskipHere(it, path) }
                }
            },
        )
    }

    /**
     * Records the move ([MOVED_TO]) so every device that showed [from] shows the new place with what it hid
     * there, and its catalog folder keeps its files for the next walk to match.
     */
    fun reconnectFolder(from: String, kind: String, root: String, access: FolderAccess) =
        log.locked {
            val old = choices.libraryFolder(from).executeAsOneOrNull() ?: return@locked
            val key = folderKey(kind, root)
            val moved = key != from
            val excluded = if (moved) choices.itemWinnerOps(from, EXCLUDED).filter { it.value == ON } else emptyList()
            val ops =
                listOfNotNull(
                    Op(from, FOLDER, value = null).takeIf { moved },
                    Op(from, MOVED_TO, value = key).takeIf { moved },
                    Op(key, FOLDER, value = kind),
                    Op(key, FOLDER_NAME, value = old.name),
                ) + access.ops(key, null) + excluded.map { Op(key, EXCLUDED, it.item, ON) }
            log.write(ops, copy = projection::follow)
        }

    private fun folderWrite(key: String, ops: () -> List<Op>): Boolean =
        log.locked {
            if (choices.libraryFolder(key).executeAsOneOrNull() == null) return@locked false
            log.write(ops(), copy = projection::follow)
            true
        }

    internal companion object {
        const val FOLDER = "folder"
        const val FOLDER_NAME = "folderName"
        const val CRYPT_CHECK = "cryptCheck"
        const val ACCOUNT = "account"
        const val CRYPT = "crypt"
        const val EXCLUDED = "excluded"

        /** On a folder removed because it moved: the key of its new place. */
        const val MOVED_TO = "movedTo"

        val CHECK = Regex("[0-9a-f]{32}")

        val CRYPT_KEY = Regex("[0-9a-f]{64}")

        /** Left out of an unencrypted backup. */
        val PRIVATE = setOf(CRYPT_CHECK, ACCOUNT, CRYPT)

        val FIELDS = setOf(FOLDER, FOLDER_NAME, CRYPT_CHECK, ACCOUNT, CRYPT, EXCLUDED, MOVED_TO)
    }

    internal class Kind(user: UserDatabase, private val rows: FolderRows) : ChoiceKind {
        private val choices = user.userQueries

        override val fields = FIELDS

        override fun isWellFormed(op: LoggedOp): Boolean =
            with(op) {
                when (field) {
                    FOLDER -> ':' in subject && item.isEmpty() && value?.isEmpty() != true
                    FOLDER_NAME -> item.isEmpty() && value != null && DisplayName.parse(value)?.value == value
                    MOVED_TO -> ':' in subject && item.isEmpty() && value != null && ':' in value && value != subject
                    CRYPT_CHECK -> item.isEmpty() && (value == null || value.matches(CHECK))
                    ACCOUNT -> item.isEmpty() && value != null && '@' in value
                    CRYPT -> item.isEmpty() && value != null && value.matches(CRYPT_KEY)
                    EXCLUDED -> item.isNotEmpty() && value in SWITCH
                    else -> false
                }
            }

        override fun fold(keys: Set<Pair<String, String>>) =
            keys.mapTo(mutableSetOf()) { it.first }.forEach(::foldFolder)

        override fun copy(keys: Set<Pair<String, String>>) = follow()

        override fun copyAll() = follow()

        fun follow() = rows.follow(choices.folded())

        /** A removed folder loses its row; its operations and this device's choices about it stay for [folded]. */
        private fun foldFolder(key: String) {
            val kind = choices.winner(key, FOLDER, "").executeAsOneOrNull()?.value_
            if (kind == null) {
                choices.removeLibraryFolder(key)
                return
            }
            choices.putLibraryFolder(
                Library_folder(
                    folder = key,
                    kind = kind,
                    name = choices.winner(key, FOLDER_NAME, "").executeAsOneOrNull()?.value_ ?: key.substringAfter(':'),
                    crypt_check = choices.winner(key, CRYPT_CHECK, "").executeAsOneOrNull()?.value_,
                    account = choices.winner(key, ACCOUNT, "").executeAsOneOrNull()?.value_,
                    crypt = choices.winner(key, CRYPT, "").executeAsOneOrNull()?.value_,
                ),
            )
            choices.clearExcluded(key)
            choices.itemWinners(key, EXCLUDED).executeAsList().filter { it.value_ == ON }.forEach {
                choices.putExcluded(key, it.item)
            }
        }
    }
}

/**
 * Makes the catalog's folder rows follow the fold. Called inside the catalog transaction that records the mirror's
 * generation, so a crash between leaves the generation behind and the next start refills: it must write through
 * the engine's `CatalogDatabase`, as SQLDelight joins a nested transaction only on the same driver. Idempotent.
 */
internal fun interface FolderRows {
    fun follow(fold: FolderFold)
}

/**
 * A pure function of the log's winners and this device's choices, so folding again, in any order,
 * gives the same answer. A folder with no choice of its own is shown when a folder shown here moved
 * to it (through every later move), and hides what the old place hid.
 */
class FolderFold(
    val library: Map<String, LibraryFolder>,
    val excluded: Map<String, Set<String>>,
    val removed: Set<String>,
    val movedTo: Map<String, String>,
    val choices: Map<String, Boolean>,
    private val skipped: Map<String, Set<String>>,
) {
    /** Null when [key] didn't move, or its moves end out of the library. */
    fun placeOf(key: String): String? {
        val seen = mutableSetOf(key)
        var at = key
        while (at in removed) {
            at = movedTo[at]?.takeIf { seen.add(it) } ?: return null
        }
        return at.takeIf { it in library }
    }

    private val inherited: Map<String, List<String>> =
        choices
            .filter { (key, on) -> on && key in removed }
            .keys
            .mapNotNull { from -> placeOf(from)?.let { it to from } }
            .groupBy({ it.first }, { it.second })

    val shown: Set<String> =
        library.keys.filterTo(mutableSetOf()) { key -> choices[key] ?: (key in inherited) }

    fun skippedIn(key: String): Set<String> =
        skipped[key].orEmpty() + inherited[key].orEmpty().flatMap { skipped[it].orEmpty() }

    /** Unhiding a folder in [key] clears it in these too. */
    fun earlierPlacesOf(key: String): List<String> = inherited[key].orEmpty()

    val folders: List<LibraryFolder> get() = library.values.map { it.copy(shown = it.key in shown) }

    /** A hidden folder's files aren't in the catalog, so kept data and choices are freed only while false. */
    val hidesAny: Boolean get() = library.keys.any { it !in shown }

    val byName: List<LibraryFolder> get() = folders.sortedBy { it.name }
}

internal fun UserQueries.folded(): FolderFold =
    FolderFold(
        library =
            libraryFolders().executeAsList().associate {
                it.folder to it.toFolder()
            },
        excluded = excluded().executeAsList().groupBy({ it.folder }, { it.dir }).mapValues { it.value.toSet() },
        removed =
            fieldWinners(FolderChoices.FOLDER)
                .executeAsList()
                .filter { it.value_ == null }
                .mapTo(mutableSetOf()) { it.subject },
        movedTo =
            fieldWinners(FolderChoices.MOVED_TO)
                .executeAsList()
                .mapNotNull { w -> w.value_?.let { w.subject to it } }
                .toMap(),
        choices = shownChoices().executeAsList().associate { it.folder to (it.shown != 0L) },
        skipped = skippedHere().executeAsList().groupBy({ it.folder }, { it.path }).mapValues { it.value.toSet() },
    )

private fun folderName(raw: String, root: String): String =
    raw
        .trim()
        .take(DisplayName.MAX_LENGTH)
        .trim()
        .ifEmpty { root.take(DisplayName.MAX_LENGTH) }

/** What a Drive folder is read with: its account, and for an encrypted one its crypt config and check. */
data class FolderAccess(val account: String?, val crypt: String?, val cryptCheck: String?) {
    internal fun ops(key: String, now: Library_folder?): List<Op> =
        listOfNotNull(
            account?.let { Op(key, FolderChoices.ACCOUNT, value = it) }?.takeIf { now?.account != account },
            crypt?.let { Op(key, FolderChoices.CRYPT, value = it) }?.takeIf { now?.crypt != crypt },
            cryptCheck
                ?.let {
                    Op(
                        key,
                        FolderChoices.CRYPT_CHECK,
                        value = it,
                    )
                }?.takeIf { now?.crypt_check != cryptCheck },
        )

    companion object {
        val NONE = FolderAccess(null, null, null)
    }
}

/** As in the library, without whether it is shown here: one row, where [FolderChoices.folded] reads them all. */
fun FolderChoices.folder(key: String): LibraryFolder? = choices.libraryFolder(key).executeAsOneOrNull()?.toFolder()

private fun Library_folder.toFolder() = LibraryFolder(folder, kind, name, crypt_check, shown = false, account, crypt)
