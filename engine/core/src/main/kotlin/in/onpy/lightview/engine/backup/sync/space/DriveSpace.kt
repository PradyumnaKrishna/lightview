// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.space

import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.crypto.Epoch
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.format.ItemKind
import `in`.onpy.lightview.engine.backup.sync.format.Logical
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.source.SourceException

/**
 * [other] is what can't be told apart (every file before this device holds the library's key);
 * [free] is null when Drive gives no limit or won't say.
 */
data class DriveSpace(val choices: Long, val details: Long, val previews: Long, val other: Long, val free: Long?) {
    val total: Long get() = choices + details + previews + other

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
            val sizes = LongArray(4)
            for (file in files) {
                val kind = key?.kindOf(file)
                val at =
                    when {
                        file.name.startsWith(Epoch.PREFIX) || kind == FileKind.Device || kind == FileKind.Ops ||
                            kind == FileKind.Copy -> {
                            0
                        }

                        kind == FileKind.Pack || kind == FileKind.Index -> {
                            if (packKinds[file.name] == ItemKind.Preview) 2 else 1
                        }

                        else -> {
                            3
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
            return DriveSpace(sizes[0], sizes[1], sizes[2], sizes[3], free)
        }
    }
}
