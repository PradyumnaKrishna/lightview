// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.user.UserData
import java.time.Clock
import java.time.Duration

class DeviceEntries(
    private val data: AppData,
    private val key: DataKey,
    private val user: UserData,
    private val store: SyncStore,
    private val device: DeviceInfo,
    private val clock: Clock,
) {
    /**
     * Its seq is counted up on the phone first, so no two writes share one, and a reader that saw a
     * higher one knows the entry went back.
     */
    fun write(force: Boolean = false, change: (DeviceEntry) -> DeviceEntry = { it }): DeviceEntry {
        val stream = user.syncState().stream
        check(stream.isNotEmpty()) { "Choices sync first, which starts this device's stream" }
        val own = store.ownEntry()
        val now = clock.instant()
        val kept = own.kept?.takeIf { it.stream == stream }
        val draft =
            change(
                DeviceEntry(
                    stream = stream,
                    info = device,
                    lastSeen = now,
                    seq = own.seq,
                    opsNext = user.syncState().next_seq,
                    copies = kept?.copies.orEmpty(),
                    condemned = kept?.condemned.orEmpty(),
                ),
            )
        val due =
            force || kept == null || own.at == null || Duration.between(own.at, now) >= EVERY ||
                draft.copy(lastSeen = kept.lastSeen, seq = kept.seq) != kept
        if (!due) return kept!!
        val entry = draft.copy(seq = store.nextEntrySeq())
        val logical = Logical.device(stream)
        val sealed = key.seal(logical.name, entry.encode())
        val fileId =
            own.fileId?.takeIf { kept != null }?.let { id ->
                try {
                    data.update(id, sealed)
                    id
                } catch (e: SourceException) {
                    // Gone (the user deleted Light View's data on Drive): written afresh below.
                    if (e.error != SourceError.NotFound) throw e
                    null
                }
            }
                ?: key.nameOf(logical.name).let { name ->
                    data.create(name, sealed, key.propertiesOf(FileKind.Device, name))
                }
        store.entryWritten(fileId, entry)
        store.sawEntry(fileId, entry)
        return entry
    }

    fun remove(stream: String) {
        require(stream != user.syncState().stream) { "This device is removed by turning sync off" }
        val names =
            setOf(key.nameOf(Logical.device(stream).name), "$PLAIN_PREFIX$stream.json") +
                store
                    .peers()
                    .firstOrNull { it.stream == stream }
                    ?.entry
                    ?.copies
                    .orEmpty()
                    .map { key.nameOf(Logical.copy(stream, it.seq).name) }
        data.list().filter { it.name in names }.forEach { file ->
            try {
                data.delete(file.id)
            } catch (e: SourceException) {
                if (e.error != SourceError.NotFound) throw e
            }
        }
        store.forgetPeer(stream)
    }

    companion object {
        /** An entry unchanged is written again after this, so other devices see when it was last seen. */
        val EVERY: Duration = Duration.ofHours(6)

        /** Plain entries of builds before this layout are named `device-<stream>.json`. */
        const val PLAIN_PREFIX = "device-"
    }
}
