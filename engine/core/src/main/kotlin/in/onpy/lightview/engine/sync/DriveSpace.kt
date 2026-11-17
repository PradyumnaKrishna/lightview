// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceException

/**
 * What Light View's data in Drive takes, in bytes, by what it holds: the user's [choices]
 * (the keyring, device entries and cards, and batches of choices), [details] and [previews] (packs of
 * items and their indexes), and dated [copies]; [other] is what can't be told apart (every
 * file before this device holds the library's key). [free] is the account's free space, or
 * null when Drive gives no limit or won't say.
 */
data class DriveSpace(
    val choices: Long,
    val details: Long,
    val previews: Long,
    val copies: Long,
    val other: Long,
    val free: Long?,
) {
    val total: Long get() = choices + details + previews + copies + other

    companion object {
        /** A failure to read the free space (a token that may not ask) leaves it out rather than failing the rest. */
        fun measure(appData: AppData, key: DataKey?, store: SyncStore): DriveSpace {
            val files = appData.list()
            val packKinds =
                key
                    ?.let { k ->
                        store.packs().flatMap { pack ->
                            val kind = store.itemsOf(pack.name.name).firstOrNull()?.kind ?: ItemKind.Details
                            val index = Logical(FileKind.Index, pack.name.stream, pack.name.n)
                            listOf(k.nameOf(pack.name.name) to kind, k.nameOf(index.name) to kind)
                        }
                    }.orEmpty()
                    .toMap()
            val sizes = LongArray(5)
            for (file in files) {
                val kind = key?.kindOf(file)
                val at =
                    when {
                        file.name == Keyring.FILE || file.name.startsWith(Epoch.PREFIX) ||
                            kind == FileKind.Device || kind == FileKind.Ops || kind == FileKind.Card -> {
                            0
                        }

                        kind == FileKind.Pack || kind == FileKind.Index -> {
                            if (packKinds[file.name] == ItemKind.Preview) 2 else 1
                        }

                        kind == FileKind.Copy -> {
                            3
                        }

                        else -> {
                            4
                        }
                    }
                sizes[at] += file.size
            }
            val free =
                try {
                    appData.freeSpace()
                } catch (_: SourceException) {
                    null
                }
            return DriveSpace(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4], free)
        }
    }
}
