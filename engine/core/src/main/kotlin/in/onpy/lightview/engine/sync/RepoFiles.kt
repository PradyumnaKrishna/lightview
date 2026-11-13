// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

/**
 * What a file in Light View's app data is, as its tag says ([DataKey.tagOf]); every file
 * but `keyring.json` is one of these.
 */
enum class FileKind(val wire: String) {
    /** A device's entry, `dev/<stream>`: rewritten in place by its device only. */
    Device("dev"),

    /** A batch of one device's choices, `ops/<stream>/<seq>`. */
    Ops("ops"),

    /** The index of one pack, `idx/<stream>/<n>`. */
    Index("idx"),

    /** Items of kept data, `pack/<stream>/<n>`. */
    Pack("pack"),

    /** A dated copy of one device's library, `copy/<stream>/<seq>`: the automatic backup. */
    Copy("copy"),
}

/** Sealed inside the file and hashed into its Drive name. */
data class Logical(val kind: FileKind, val stream: String, val n: Long = 0) {
    val name: String get() = if (kind == FileKind.Device) "dev/$stream" else "${kind.wire}/$stream/$n"

    override fun toString() = name

    companion object {
        fun device(stream: String) = Logical(FileKind.Device, stream)

        fun ops(stream: String, seq: Long) = Logical(FileKind.Ops, stream, seq)

        fun index(stream: String, n: Long) = Logical(FileKind.Index, stream, n)

        fun pack(stream: String, n: Long) = Logical(FileKind.Pack, stream, n)

        fun copy(stream: String, seq: Long) = Logical(FileKind.Copy, stream, seq)

        private val PATTERN = Regex("(dev|ops|idx|pack|copy)/([^/]+)(?:/([0-9]+))?")

        fun parse(name: String): Logical? {
            val match = PATTERN.matchEntire(name) ?: return null
            val kind = FileKind.entries.first { it.wire == match.groupValues[1] }
            val n = match.groupValues[3]
            if ((kind == FileKind.Device) != n.isEmpty()) return null
            return Logical(kind, match.groupValues[2], n.toLongOrNull() ?: 0)
        }
    }
}

/** Seals [plain] as the file [logical] (§10.2), tagged as its kind, and uploads it; its Drive ID. */
fun AppData.createSealed(key: DataKey, logical: Logical, plain: ByteArray): String {
    val name = key.nameOf(logical.name)
    return create(name, key.seal(logical.name, plain), key.propertiesOf(logical.kind, name))
}

/**
 * Opens [file], read from Drive as [bytes], as a file of [kind]: its logical name and
 * content when it is one; null when it is damaged, under another key, renamed, or another
 * kind of file than its tag says.
 */
fun DataKey.openAs(kind: FileKind, file: AppDataFile, bytes: ByteArray): Pair<Logical, ByteArray>? {
    val opened = open(file.name, bytes) as? DataKey.Opened.Open ?: return null
    val logical = Logical.parse(opened.logical)?.takeIf { it.kind == kind } ?: return null
    return logical to opened.plain
}
