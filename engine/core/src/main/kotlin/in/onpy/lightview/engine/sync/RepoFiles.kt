// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

/**
 * What a file in Light View's app data is, as its tag says ([DataKey.tagOf]); every file
 * but `keyring.json` is one of these.
 */
enum class FileKind(val wire: String, val most: Long) {
    /** Rewritten in place by its device only. */
    Device("dev", 1L shl 20),

    Ops("ops", 16L shl 20),

    Index("idx", 16L shl 20),

    /** Read by range, never whole. */
    Pack("pack", 64L shl 20),

    Copy("copy", 64L shl 20),

    /**
     * A member device's card at one generation of keyring version 2, `card/<stream>/<gen>`:
     * left by builds before key epochs, never read again (epochs' cards are [EpochCard]s).
     */
    Card("card", 64L shl 10),
    ;

    companion object {
        /**
         * The most an untagged batch of builds before tags may hold. Each kind's [most] is
         * far above what any library writes (sealed files are padded to powers of two), so
         * only a file planted to fill memory is refused, as damaged, unread.
         */
        const val LEGACY_MOST = 1L shl 20
    }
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

        private val PATTERN = Regex("(dev|ops|idx|pack|copy|card)/([^/]+)(?:/([0-9]+))?")

        fun parse(name: String): Logical? {
            val match = PATTERN.matchEntire(name) ?: return null
            val kind = FileKind.entries.first { it.wire == match.groupValues[1] }
            val n = match.groupValues[3]
            if ((kind == FileKind.Device) != n.isEmpty()) return null
            return Logical(kind, match.groupValues[2], n.toLongOrNull() ?: 0)
        }
    }
}

fun AppData.createSealed(key: DataKey, logical: Logical, plain: ByteArray, signer: DeviceKeys? = null): String {
    val name = key.nameOf(logical.name)
    val sealed = key.seal(logical.name, plain)
    return create(name, sealed, key.propertiesOf(logical.kind, name) + signer?.signFile(name, sealed).orEmpty())
}

sealed interface Read {
    class Open(val logical: Logical, val plain: ByteArray) : Read

    /** Its writer has no card in the roster yet (or was removed): read again once the roster changes. */
    data object Waiting : Read

    data object OtherKey : Read

    data object Damaged : Read
}

/**
 * Reads [file], read from Drive as [bytes], as a file of [kind]. With a [roster] (the
 * library signs), its writer, the stream its logical name
 * names, must have a card there and must have signed it; without one (a keyring of version
 * 1) nothing is signed and nothing is asked.
 */
fun DataKey.read(kind: FileKind, file: AppDataFile, bytes: ByteArray, roster: Roster?): Read {
    val opened =
        when (val o = open(file.name, bytes, kind.most)) {
            is DataKey.Opened.Open -> o
            DataKey.Opened.OtherKey -> return Read.OtherKey
            DataKey.Opened.Damaged -> return Read.Damaged
        }
    val logical = Logical.parse(opened.logical)?.takeIf { it.kind == kind } ?: return Read.Damaged
    if (roster != null) {
        val signKey = roster.signKeyOf(logical.stream) ?: return Read.Waiting
        if (!DeviceKeys.verifyFile(signKey, file, bytes)) return Read.Damaged
    }
    return Read.Open(logical, opened.plain)
}
