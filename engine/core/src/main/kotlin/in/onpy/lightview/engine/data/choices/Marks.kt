// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.LOCAL
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.OFF
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.ON
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Companion.SWITCH
import `in`.onpy.lightview.engine.data.choices.ChoiceLog.Op
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.user.db.UserDatabase

enum class Mark(val dbValue: String) {
    Favorite("favorite"),
    Archived("archived"),
    Hidden("hidden"),
}

/**
 * [changed] names only the items whose mark moved, so undoing touches exactly those. [unarchived]
 * is set when an item left the archive: the one change with kept data to bring back.
 */
data class ItemsChange(val changed: List<String>, val notReady: List<String>, val unarchived: Boolean = false)

internal val MARK_FIELDS = Mark.entries.map { it.dbValue }.toSet()

class Marks internal constructor(
    private val log: ChoiceLog,
    private val kind: MarkKind,
    user: UserDatabase,
    private val catalog: CatalogDatabase,
    private val folders: FolderChoices,
) {
    private val choices = user.userQueries

    fun mark(fingerprints: Set<Fingerprint>, mark: Mark, on: Boolean) {
        if (fingerprints.isEmpty()) return
        val hexes = fingerprints.map { it.hex }
        log.write(hexes.map { Op(it, mark.dbValue, value = if (on) ON else OFF) }, copy = { kind.copyMarksOf(hexes) })
    }

    /**
     * Marks catalog items. One still waiting for metadata has no [Fingerprint] to key the mark by
     * yet, so it comes back as not ready rather than failing the request.
     */
    fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange {
        // The phone's own photos have no Archive: they go to Android's trash.
        val onPhone =
            if (mark == Mark.Archived && on) {
                assetIds.chunked(IN_CHUNK).flatMapTo(HashSet()) {
                    catalog.sourceObjectQueries
                        .phoneFilesOf(it)
                        .executeAsList()
                        .map { f -> f.asset_id }
                }
            } else {
                emptySet()
            }
        val found =
            assetIds
                .filterNot { it in onPhone }
                .distinct()
                .chunked(IN_CHUNK)
                .flatMap { catalog.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        val fingerprints = found.values.toSet()
        val before = marked(fingerprints, mark)
        mark(fingerprints, mark, on)
        val moved = found.filterValues { (it in before) != on }.keys.toList()
        return ItemsChange(
            moved,
            assetIds.filterNot { it in found || it in onPhone },
            unarchived = mark == Mark.Archived && !on && moved.isNotEmpty(),
        )
    }

    fun marked(fingerprints: Set<Fingerprint>, mark: Mark): Set<Fingerprint> =
        fingerprints
            .map { it.hex }
            .chunked(IN_CHUNK)
            .flatMap { choices.marksFor(it).executeAsList() }
            .filter { it.kind == mark.dbValue }
            .mapTo(mutableSetOf()) { Fingerprint(it.fingerprint) }

    /** Archived before [time], in epoch millis; see `archive_since` for marks older than archiving's clean-up. */
    fun archivedBefore(time: Long): List<Fingerprint> = choices.archivedBefore(time).executeAsList().map(::Fingerprint)

    /**
     * A file edited in place keeps its marks. Operation IDs are fixed by the pair, so repeating it adds
     * nothing; [from]'s marks stay until [releaseUnreferenced].
     */
    fun carryOver(from: Fingerprint, to: Fingerprint) =
        log.locked {
            if (from == to) return@locked
            val ops = marksOf(from.hex).map { Op(to.hex, it, value = ON, id = carried(from, to, it)) }
            log.write(ops, copy = { kind.copyMarksOf(listOf(from.hex, to.hex)) })
        }

    /**
     * Clean-up on this phone, not the user's choice: its operations are never exported, so another phone
     * that still has the file keeps its choices. Nothing is cleared while a library folder is hidden here,
     * as a copy may sit there, out of the catalog.
     */
    fun releaseUnreferenced(fingerprints: Collection<Fingerprint>): Int =
        log.locked {
            val hexes = fingerprints.map { it.hex }.toSet()
            if (hexes.isEmpty() || folders.folded().hidesAny) return@locked 0
            val referenced =
                hexes
                    .chunked(IN_CHUNK)
                    .flatMap {
                        catalog.assetMetadataQueries.referencedFingerprints(it).executeAsList().mapNotNull { r ->
                            r.fingerprint
                        }
                    }.toSet()
            val released = (hexes - referenced).associateWith(::marksOf).filterValues { it.isNotEmpty() }
            if (released.isEmpty()) return@locked 0
            val ops = released.flatMap { (hex, marks) -> marks.map { Op(hex, it, value = OFF, origin = LOCAL) } }
            log.write(ops, copy = { kind.copyMarksOf(released.keys) })
            released.size
        }

    private fun marksOf(hex: String): List<String> = choices.marksFor(listOf(hex)).executeAsList().map { it.kind }

    internal fun marksOn(keys: Collection<Pair<String, String>>): Set<Pair<String, String>> {
        val marked = keys.filter { it.second in MARK_FIELDS }.toSet()
        return marked
            .map { it.first }
            .distinct()
            .chunked(IN_CHUNK)
            .flatMap { choices.marksFor(it).executeAsList() }
            .map { it.fingerprint to it.kind }
            .filterTo(mutableSetOf()) { it in marked }
    }

    internal fun matched(fingerprints: List<String>): Int =
        fingerprints.chunked(IN_CHUNK).sumOf {
            catalog.assetMetadataQueries
                .referencedFingerprints(it)
                .executeAsList()
                .size
        }
}

internal class MarkKind(user: UserDatabase, catalog: CatalogDatabase) : ChoiceKind {
    private val choices = user.userQueries
    private val mirror = catalog.userMirrorQueries

    override val fields = MARK_FIELDS

    override fun isWellFormed(op: LoggedOp) = Fingerprint.isValid(op.subject) && op.item.isEmpty() && op.value in SWITCH

    override fun fold(keys: Set<Pair<String, String>>) =
        keys.forEach { (fingerprint, kind) ->
            val won = choices.winner(fingerprint, kind, "").executeAsOneOrNull()
            if (won?.value_ == ON) choices.setMark(fingerprint, kind, won.at) else choices.removeMark(fingerprint, kind)
        }

    override fun copy(keys: Set<Pair<String, String>>) = copyMarksOf(keys.map { it.first }.distinct())

    override fun copyAll() {
        mirror.clearMarks()
        choices.marks().executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
    }

    fun copyMarksOf(fingerprints: Collection<String>) =
        fingerprints.chunked(IN_CHUNK).forEach { chunk ->
            mirror.removeMarksFor(chunk)
            choices.marksFor(chunk).executeAsList().forEach { mirror.putMark(it.fingerprint, it.kind) }
        }
}

private fun carried(from: Fingerprint, to: Fingerprint, what: String) = "carry:${from.hex}:${to.hex}:$what"
