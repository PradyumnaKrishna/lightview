// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.net.Uri
import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.AlbumResult
import `in`.onpy.lightview.engine.user.ChoiceLogFile
import `in`.onpy.lightview.engine.user.FileHint
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.UserState
import `in`.onpy.lightview.engine.user.UserStateFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock

/**
 * The user's choices about items, as the app makes them: marks, albums, and
 * export/import. Items arrive as asset IDs and are resolved here to the
 * [Fingerprint]s choices are kept under; an item still waiting for metadata has
 * none yet and is reported back as not ready rather than failing the request.
 *
 * Nothing here writes to the library: choices live in `user.db`, and an export is
 * written only to the phone's Downloads through MediaStore, never through a
 * document picker that could point into the cloud.
 */
class Choices internal constructor(
    private val db: CatalogDatabase,
    private val userData: UserData,
    private val keys: BackupKeys,
    private val resolver: ContentResolver,
    private val clock: Clock,
) {
    /**
     * Sets or clears [mark] on the items; [ItemsChange.changed] names the ones whose mark
     * moved, so undoing touches exactly those (a favorite already set stays one).
     */
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(Dispatchers.IO) {
            val (found, notReady) = fingerprintsOf(assetIds)
            val fingerprints = found.values.toSet()
            val before = userData.marked(fingerprints, mark)
            userData.mark(fingerprints, mark, on)
            ItemsChange(changed = found.filterValues { (it in before) != on }.keys.toList(), notReady = notReady)
        }

    suspend fun createAlbum(name: String): CreateAlbumResult =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext CreateAlbumResult.InvalidName
            CreateAlbumResult.Created(userData.createAlbum(valid))
        }

    suspend fun renameAlbum(albumId: String, name: String): AlbumChange =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext AlbumChange.InvalidName
            userData.renameAlbum(albumId, valid).toChange()
        }

    suspend fun deleteAlbum(albumId: String): AlbumChange =
        withContext(Dispatchers.IO) {
            userData.deleteAlbum(albumId).toChange()
        }

    suspend fun addToAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            // Hidden items never join albums: they are left out and reported like ones not ready.
            val hidden =
                assetIds
                    .chunked(
                        CHUNK,
                    ).flatMapTo(mutableSetOf()) { db.userMirrorQueries.hiddenAmong(it).executeAsList() }
            val (fingerprints, notReady) = resolve(assetIds - hidden)
            AlbumItemsChange(userData.addToAlbum(albumId, fingerprints).toChange(), notReady + hidden)
        }

    suspend fun removeFromAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            val (fingerprints, notReady) = resolve(assetIds)
            AlbumItemsChange(userData.removeFromAlbum(albumId, fingerprints).toChange(), notReady)
        }

    /** Null goes back to the newest item. */
    suspend fun setAlbumCover(albumId: String, assetId: String?): AlbumChange =
        withContext(Dispatchers.IO) {
            val cover =
                assetId?.let {
                    resolve(listOf(it)).first.singleOrNull()
                        ?: return@withContext AlbumChange.NotReady
                }
            userData.setAlbumCover(albumId, cover).toChange()
        }

    /**
     * Writes the whole log of choices to `Downloads/Light View/`, encrypted with the
     * user's key (it names hidden items), named by the local date and time so exports
     * never overwrite each other.
     */
    suspend fun export(): ExportResult =
        withContext(Dispatchers.IO) {
            val key = keys.kept() ?: return@withContext ExportResult.NeedsPassphrase
            val state = userData.snapshot()
            val hints =
                state.fingerprints
                    .map { it.hex }
                    .chunked(500)
                    .flatMap { db.assetMetadataQueries.filesFor(it).executeAsList() }
                    .associate { Fingerprint(it.fingerprint!!) to FileHint(it.name, it.parent_path, it.size) }
            val text = ChoiceLogFile.encode(userData.log(), hints, clock.instant())
            val name = "lightview-choices-${clock.fileStamp()}.lvchoices"
            val saved =
                resolver.saveToDownloads(name, "application/octet-stream") { out ->
                    BackupCipher.encrypting(out, key).use { it.write(text.toByteArray()) }
                }
            when (saved) {
                is DownloadsWrite.Saved -> ExportResult.Saved(saved.path, state.marks.size, state.albums.size)
                is DownloadsWrite.Failed -> ExportResult.Failed(saved.reason, saved.cause)
            }
        }

    /**
     * Describes the choices in a file the user picked, read once and read-only, changing
     * nothing: what [import] would merge.
     */
    suspend fun inspect(file: Uri, passphrase: String? = null): RestoreFile =
        withContext(Dispatchers.IO) {
            when (val opened = open(file, passphrase)) {
                is Opened.Refused -> opened.refusal
                is Opened.Log -> userData.describe(opened.ops).let { RestoreFile.Choices(it.marks, it.albums) }
                is Opened.State -> RestoreFile.Choices(opened.state.marks.size, opened.state.albums.size)
            }
        }

    /**
     * Adds the choices in a file the user picked (read once, read-only): a choices log,
     * encrypted (with the kept key, or one [passphrase] gives), or a plain export from
     * before the log. Files larger than [MAX_IMPORT_BYTES] are
     * refused.
     */
    suspend fun import(file: Uri, passphrase: String? = null): ImportResult =
        withContext(Dispatchers.IO) {
            when (val opened = open(file, passphrase)) {
                is Opened.Refused -> {
                    opened.refusal
                }

                is Opened.Log -> {
                    ImportResult
                        .Imported(
                            userData.mergeLog(opened.ops),
                            opened.skipped,
                        ).also { opened.adopt() }
                }

                is Opened.State -> {
                    ImportResult
                        .Imported(
                            userData.merge(opened.state),
                            opened.skipped,
                        ).also { opened.adopt() }
                }
            }
        }

    /** A choices file, read and decoded; [adopt] keeps the passphrase that opened it, once used. */
    private sealed interface Opened {
        class Log(val ops: List<UserData.LoggedOp>, val skipped: Int, val adopt: () -> Unit) : Opened

        /**
         * An export from before the log.
         *
         * Deprecated: the format from before the log (this app's older exports and the
         * earliest ones). Plain choice logs stay.
         */
        class State(val state: UserState, val skipped: Int, val adopt: () -> Unit) : Opened

        class Refused(val refusal: Refusal) : Opened
    }

    /** Reads a picked choices file once, decrypting it when it is encrypted, and decodes it. Call on IO. */
    private fun open(file: Uri, passphrase: String?): Opened =
        read(file, resolver, Opened::Refused) { input ->
            when (val plain = keys.open(input, passphrase)) {
                is BackupKeys.Plain.Shut -> {
                    Opened.Refused(plain.refusal)
                }

                is BackupKeys.Plain.Open -> {
                    val bytes = plain.stream.readBytesUpTo(MAX_IMPORT_BYTES + 1)
                    if (bytes.size > MAX_IMPORT_BYTES) {
                        Opened.Refused(Refusal.Invalid("The file is too large to be an export"))
                    } else {
                        decode(bytes.decodeToString(), plain.adopt)
                    }
                }
            }
        }

    private fun decode(text: String, adopt: () -> Unit): Opened =
        when (val log = ChoiceLogFile.decode(text)) {
            is ChoiceLogFile.Decoded.Valid -> {
                Opened.Log(log.ops, log.skipped, adopt)
            }

            is ChoiceLogFile.Decoded.Invalid -> {
                Opened.Refused(Refusal.Invalid(log.reason))
            }

            ChoiceLogFile.Decoded.NotALog -> {
                when (val decoded = UserStateFile.decode(text)) {
                    is UserStateFile.Decoded.Invalid -> Opened.Refused(Refusal.Invalid(decoded.reason))
                    is UserStateFile.Decoded.Valid -> Opened.State(decoded.state, decoded.skipped, adopt)
                }
            }
        }

    private fun resolve(assetIds: List<String>): Pair<Set<Fingerprint>, List<String>> =
        fingerprintsOf(assetIds).let { (found, notReady) -> found.values.toSet() to notReady }

    private fun fingerprintsOf(assetIds: List<String>): Pair<Map<String, Fingerprint>, List<String>> {
        val found =
            assetIds
                .distinct()
                .chunked(500)
                .flatMap { db.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        return found to assetIds.filterNot { it in found }
    }

    private fun AlbumResult.toChange() =
        when (this) {
            AlbumResult.Done -> AlbumChange.Done
            AlbumResult.NotFound -> AlbumChange.NotFound
        }

    private companion object {
        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500

        /** Far beyond any real export (about 150 bytes per choice). */
        const val MAX_IMPORT_BYTES = 32 * 1024 * 1024
    }
}

data class ItemsChange(val changed: List<String>, val notReady: List<String>)

sealed interface CreateAlbumResult {
    data class Created(val albumId: String) : CreateAlbumResult

    data object InvalidName : CreateAlbumResult
}

enum class AlbumChange {
    Done,
    NotFound,
    InvalidName,
    NotReady,
}

data class AlbumItemsChange(val result: AlbumChange, val notReady: List<String>)

sealed interface ExportResult {
    data class Saved(val path: String, val marks: Int, val albums: Int) : ExportResult

    /** No passphrase is set yet: exports are always encrypted. */
    data object NeedsPassphrase : ExportResult

    data class Failed(val reason: String, val cause: Cause) : ExportResult
}

/** What [Choices.import] did, or [Refusal]. */
sealed interface ImportResult {
    /** Merged: [report] of what was added; [skipped] entries were malformed and left out. */
    data class Imported(val report: UserData.MergeReport, val skipped: Int) : ImportResult
}
