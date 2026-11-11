// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.backup.LibraryBackup
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData

/**
 * Keeps copies of what each device keeps (header blocks and tag dumps, and optionally
 * previews) in Drive's app data, so a new device or a reinstall takes them from there
 * instead of downloading originals.
 *
 * Each device uploads its kept contents that no pack in Drive carries yet as packs
 * (`packs/<stream>/<seq>`, sealed like every file there): small ZIPs in the backup file's
 * content layout, written and merged by [LibraryBackup]. It reads every other device's
 * packs, which [ChoiceSync] finds in app data's changes and leaves waiting in `user.db`,
 * and merges each as a file restore merges contents. What Drive holds is learnt from this
 * device's uploads and from every pack it reads ([UserData.backedUp]), so a content is
 * uploaded once by whichever device has it first, and again only to add its preview.
 *
 * Packs both ways count against the daily limit ([DownloadBudget.spend]): a run stops at
 * the first that doesn't fit, and the next goes on from there. Packs are never rewritten,
 * compacted or deleted, except by deleting all of Light View's data in Drive.
 *
 * Failures to reach Drive are [SourceException]s; what was done before one stays done.
 */
class ContentSync(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val backup: LibraryBackup,
    private val budget: DownloadBudget,
    /** The bound on a pack's plain ZIP; tests make it small. */
    private val packBytes: Long = PACK_BYTES,
) {
    /**
     * What a run did: contents put back from other devices' packs ([received]) and sent in
     * this device's ([sent]), packs refused; [stopped] when cancelled, [budgetSpent] when it
     * stopped at the daily limit.
     */
    data class Report(
        val received: Int,
        val sent: Int,
        val damaged: Int,
        val otherKey: Int,
        val stopped: Boolean = false,
        val budgetSpent: Boolean = false,
    )

    /**
     * Reads the packs waiting from other devices, then uploads what Drive lacks at [level]:
     * nothing at [BackupLevel.Data], details at Details, details and previews at Complete.
     * Runs after [ChoiceSync.run], which starts this device's stream and finds the packs.
     *
     * @param previews whether this device keeps previews from packs it reads (its Previews setting).
     * @param progress packs read of those waiting, then contents sent of those to send.
     * @param stopped asked before each pack; true ends the run there, keeping what it did.
     */
    fun run(
        level: BackupLevel,
        previews: Boolean,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        stopped: () -> Boolean = { false },
    ): Report {
        val stream = user.syncState().stream
        require(stream.isNotEmpty()) { "Choices sync first, which starts this device's stream" }
        val read = download(stream, previews, progress, stopped)
        if (read.stopped || read.budgetSpent || level == BackupLevel.Data) return read
        val sent = upload(stream, level, progress, stopped)
        return read.copy(sent = sent.contents, stopped = sent.stopped, budgetSpent = sent.budgetSpent)
    }

    private fun download(
        stream: String,
        previews: Boolean,
        progress: (done: Int, total: Int) -> Unit,
        stopped: () -> Boolean,
    ): Report {
        val pending = user.pendingPacks()
        var received = 0
        var damaged = 0
        var otherKey = 0

        fun report(stop: Boolean = false, spent: Boolean = false) =
            Report(received, 0, damaged, otherKey, stopped = stop, budgetSpent = spent)
        progress(0, pending.size)
        for ((i, file) in pending.withIndex()) {
            if (stopped()) return report(stop = true)
            if (!budget.spend(file.size)) return report(spent = true)
            val bytes =
                try {
                    data.read(file.file_id)
                } catch (e: SourceException) {
                    // Gone since it was seen: nothing to read.
                    if (e.error != SourceError.NotFound) throw e
                    null
                }
            when (val opened = bytes?.let { key.open(file.name.removePrefix(PACK_PREFIX), it) }) {
                null -> {}

                is DataKey.Opened.Open -> {
                    val writer = PACK_NAME.matchEntire(opened.logical)?.groupValues?.get(1)
                    // This device's own packs are never read back.
                    if (writer != stream) {
                        val merged = writer?.let { backup.mergePack(opened.plain, previews) }
                        if (merged == null) {
                            damaged++
                        } else {
                            user.backedUp(merged.carried.map { it.fingerprint to it.preview })
                            received += merged.contents
                        }
                    }
                }

                DataKey.Opened.OtherKey -> {
                    otherKey++
                }

                DataKey.Opened.Damaged -> {
                    damaged++
                }
            }
            user.dropPendingPacks(listOf(file.file_id))
            progress(i + 1, pending.size)
        }
        return report()
    }

    /** What [upload] did: contents sent, and whether it stopped (cancelled) or reached the daily limit first. */
    private class Uploaded(val contents: Int, val stopped: Boolean = false, val budgetSpent: Boolean = false)

    private fun upload(
        stream: String,
        level: BackupLevel,
        progress: (done: Int, total: Int) -> Unit,
        stopped: () -> Boolean,
    ): Uploaded {
        val inDrive = user.backedUp()
        val packs =
            backup.packs(level, packBytes) { fingerprint, previewMade ->
                when (inDrive[fingerprint]) {
                    null -> true

                    // In Drive without its preview: sent again once this device has one to add.
                    false -> previewMade

                    true -> false
                }
            }
        var sent = 0
        progress(0, packs.total)
        while (sent < packs.total) {
            if (stopped()) return Uploaded(sent, stopped = true)
            // Checked before building and sealing one: a pack that can't go today isn't made.
            if (budget.roomToday() < minOf(packBytes, PACK_BYTES)) return Uploaded(sent, budgetSpent = true)
            val pack = packs.next() ?: break
            val seq = user.syncState().next_pack
            val logical = packName(stream, seq)
            val sealed = key.seal(logical, pack.bytes)
            if (!budget.spend(sealed.size.toLong())) return Uploaded(sent, budgetSpent = true)
            data.create(driveName(key, logical), sealed, PROPERTIES)
            user.backedUp(pack.contents.map { it.fingerprint to it.preview }, nextPack = seq + 1)
            sent += pack.contents.size
            progress(sent, packs.total)
        }
        return Uploaded(sent)
    }

    companion object {
        /**
         * A pack's plain ZIP stays under this, so sealed (gzip, then padded to a power of two)
         * it takes 8 MiB: one failed upload costs little.
         */
        const val PACK_BYTES = (8L shl 20) - (64L shl 10)

        /**
         * A pack's app properties: not secret, so other devices tell packs from choices
         * before reading them, and leave them to the daily limit.
         */
        val PROPERTIES = mapOf("kind" to "pack")

        /**
         * Packs are named `pack-<HMAC>`, not by the bare hex HMAC choice files have:
         * an early build reads every file named like a choice file, so it would download
         * each pack, past the daily limit, and report it damaged.
         */
        const val PACK_PREFIX = "pack-"

        fun isPack(file: AppDataFile) = file.properties["kind"] == "pack" && file.name.startsWith(PACK_PREFIX)

        /** The Drive name of the pack whose logical name is [logical]. */
        fun driveName(key: DataKey, logical: String) = PACK_PREFIX + key.nameOf(logical)

        /** The logical name of a pack, and the stream that wrote it. */
        private val PACK_NAME = Regex("packs/([^/]+)/[0-9]+")

        /** The logical name of [stream]'s pack [seq]. */
        fun packName(stream: String, seq: Long) = "packs/$stream/$seq"
    }
}
