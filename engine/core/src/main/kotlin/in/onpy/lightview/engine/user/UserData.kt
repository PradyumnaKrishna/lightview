// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.User_album
import `in`.onpy.lightview.engine.catalog.db.User_album_item
import `in`.onpy.lightview.engine.user.db.Album
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Clock
import java.util.UUID

enum class Mark(val dbValue: String) {
    Favorite("favorite"),
    Archived("archived"),
    Hidden("hidden"),
}

@JvmInline
value class AlbumName private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 100

        fun parse(raw: String): AlbumName? =
            raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let(::AlbumName)
    }
}

enum class AlbumResult { Done, NotFound }

/**
 * The only writer of `user.db` and of its copy in the catalog.
 *
 * Every write commits to `user.db` first (with its generation incremented), then
 * applies the same change to the copy and records the generation copied. A crash in
 * between leaves the generations unequal, and the next [syncMirror] refills the
 * copy; every write is idempotent, so repeating one is safe. Writes are serialised.
 */
class UserData(
    private val user: UserDatabase,
    private val catalog: CatalogDatabase,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries
    private val lock = Any()

    enum class MirrorSync { Unchanged, Refilled }

    /** Makes the catalog's copy match `user.db`; run when the engine opens. */
    fun syncMirror(): MirrorSync =
        synchronized(lock) {
            if (mirror.generation().executeAsOne() == choices.generation().executeAsOne()) return MirrorSync.Unchanged
            refill()
            MirrorSync.Refilled
        }

    /** Sets or clears [mark] on [fingerprints]. */
    fun mark(fingerprints: Set<Fingerprint>, mark: Mark, on: Boolean) {
        if (fingerprints.isEmpty()) return
        val hexes = fingerprints.map { it.hex }
        write(
            change = {
                if (on) {
                    val now = clock.millis()
                    hexes.forEach { choices.putMark(it, mark.dbValue, now) }
                } else {
                    hexes.chunked(CHUNK).forEach { choices.removeMarks(mark.dbValue, it) }
                }
            },
            copy = {
                hexes.chunked(CHUNK).forEach { chunk ->
                    mirror.removeMarksFor(chunk)
                    choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
                }
            },
        )
    }

    /** Creates an empty album and returns its ID. */
    fun createAlbum(name: AlbumName): String {
        val id = UUID.randomUUID().toString()
        val now = clock.millis()
        write(change = { choices.putAlbum(Album(id, name.value, null, now, now)) }, copy = { copyAlbum(id) })
        return id
    }

    fun renameAlbum(id: String, name: AlbumName): AlbumResult =
        albumWrite(id) { choices.renameAlbum(name.value, clock.millis(), id) }

    fun deleteAlbum(id: String): AlbumResult = albumWrite(id) { choices.deleteAlbum(id) }

    fun addToAlbum(id: String, fingerprints: Set<Fingerprint>): AlbumResult =
        albumWrite(id) {
            val now = clock.millis()
            fingerprints.forEach { choices.putAlbumItem(id, it.hex, now) }
            choices.touchAlbum(now, id)
        }

    fun removeFromAlbum(id: String, fingerprints: Set<Fingerprint>): AlbumResult =
        albumWrite(id) {
            fingerprints.map { it.hex }.chunked(CHUNK).forEach { choices.removeAlbumItems(id, it) }
            choices.touchAlbum(clock.millis(), id)
        }

    /** Null goes back to the newest item. */
    fun setAlbumCover(id: String, cover: Fingerprint?): AlbumResult =
        albumWrite(id) { choices.setCover(cover?.hex, clock.millis(), id) }

    /**
     * Gives [to] every choice made for [from]: a file edited in place keeps its marks
     * and albums. Choices for [from] stay until [releaseUnreferenced]; insert-or-ignore
     * makes repeating it harmless.
     */
    fun carryOver(from: Fingerprint, to: Fingerprint) {
        if (from == to || !choices.hasChoices(from.hex).executeAsOne()) return
        write(
            change = {
                choices.carryMarks(to.hex, from.hex)
                choices.carryAlbumItems(to.hex, from.hex)
                choices.carryCovers(to.hex, from.hex)
            },
            copy = ::copyAll,
        )
    }

    /**
     * Forgets the choices for those of [fingerprints] no catalog asset still has,
     * present or missing; an unchanged copy elsewhere keeps them. Returns how many
     * fingerprints were forgotten.
     */
    fun releaseUnreferenced(fingerprints: Collection<Fingerprint>): Int {
        val hexes = fingerprints.map { it.hex }.toSet()
        if (hexes.isEmpty()) return 0
        val referenced =
            hexes
                .chunked(CHUNK)
                .flatMap { chunk ->
                    catalog.assetMetadataQueries
                        .referencedFingerprints(
                            chunk,
                        ).executeAsList()
                        .mapNotNull { it.fingerprint }
                }.toSet()
        val released = (hexes - referenced).filter { choices.hasChoices(it).executeAsOne() }
        if (released.isEmpty()) return 0
        write(
            change = {
                released.chunked(CHUNK).forEach {
                    choices.forgetMarks(it)
                    choices.forgetAlbumItems(it)
                    choices.forgetCovers(it)
                }
            },
            copy = ::copyAll,
        )
        return released.size
    }

    /** Everything chosen, for export. */
    fun snapshot(): UserState =
        synchronized(lock) {
            user.transactionWithResult {
                val items = choices.albumItems().executeAsList().groupBy { it.album_id }
                UserState(
                    marks =
                        choices.marks().executeAsList().map { m ->
                            MarkEntry(
                                Fingerprint(m.fingerprint),
                                Mark.entries.first { it.dbValue == m.kind },
                                m.marked_at,
                            )
                        },
                    albums =
                        choices.albums().executeAsList().map { a ->
                            AlbumEntry(
                                id = a.id,
                                name = AlbumName.parse(a.name)!!,
                                cover = a.cover?.let(::Fingerprint),
                                createdAt = a.created_at,
                                updatedAt = a.updated_at,
                                items =
                                    items[a.id].orEmpty().map {
                                        AlbumItemEntry(
                                            Fingerprint(it.fingerprint),
                                            it.added_at,
                                        )
                                    },
                            )
                        },
                )
            }
        }

    data class MergeReport(
        val marksAdded: Int,
        val albumsAdded: Int,
        val albumItemsAdded: Int,
        val matched: Int,
        /** No indexed file has these yet; they attach as indexing finds them. */
        val waiting: Int,
    )

    /**
     * Adds [state] to what is already chosen, never removing anything: marks and album
     * items are added if missing; an album with a known ID keeps its name and gains
     * the imported items. Importing the same file twice changes nothing the second time.
     */
    fun merge(state: UserState): MergeReport {
        var marks = 0
        var albums = 0
        var items = 0
        write(
            change = {
                for (m in state.marks) {
                    choices.putMark(m.fingerprint.hex, m.mark.dbValue, m.markedAt)
                    marks += choices.changes().executeAsOne().toInt()
                }
                for (a in state.albums) {
                    if (choices.album(a.id).executeAsOneOrNull() == null) {
                        choices.putAlbum(Album(a.id, a.name.value, a.cover?.hex, a.createdAt, a.updatedAt))
                        albums++
                    }
                    for (item in a.items) {
                        choices.putAlbumItem(a.id, item.fingerprint.hex, item.addedAt)
                        items += choices.changes().executeAsOne().toInt()
                    }
                }
            },
            copy = ::copyAll,
        )
        val all = state.fingerprints.map { it.hex }
        val matched =
            all.chunked(CHUNK).sumOf { chunk ->
                catalog.assetMetadataQueries
                    .referencedFingerprints(chunk)
                    .executeAsList()
                    .size
            }
        return MergeReport(marks, albums, items, matched, all.size - matched)
    }

    private fun albumWrite(id: String, change: () -> Unit): AlbumResult =
        synchronized(lock) {
            if (choices.album(id).executeAsOneOrNull() == null) return AlbumResult.NotFound
            write(change, copy = { copyAlbum(id) })
            AlbumResult.Done
        }

    private fun write(change: () -> Unit, copy: () -> Unit) =
        synchronized(lock) {
            val generation =
                user.transactionWithResult {
                    change()
                    choices.bumpGeneration()
                    choices.generation().executeAsOne()
                }
            catalog.transaction {
                copy()
                mirror.setGeneration(generation)
            }
        }

    private fun refill() {
        val generation = choices.generation().executeAsOne()
        catalog.transaction {
            copyAll()
            mirror.setGeneration(generation)
        }
    }

    private fun copyAll() {
        mirror.clearMarks()
        mirror.clearAlbums()
        mirror.clearAlbumItems()
        choices.marks().executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        choices.albums().executeAsList().forEach { mirror.putAlbum(it.toMirror()) }
        choices.albumItems().executeAsList().forEach {
            mirror.putAlbumItem(User_album_item(it.album_id, it.fingerprint, it.added_at))
        }
    }

    private fun copyAlbum(id: String) {
        mirror.removeAlbum(id)
        mirror.removeItemsOfAlbum(id)
        choices.album(id).executeAsOneOrNull()?.let { mirror.putAlbum(it.toMirror()) } ?: return
        choices.itemsOfAlbum(id).executeAsList().forEach {
            mirror.putAlbumItem(User_album_item(it.album_id, it.fingerprint, it.added_at))
        }
    }

    private fun Album.toMirror() = User_album(id, name, cover, created_at, updated_at)

    private companion object {
        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500
    }
}
