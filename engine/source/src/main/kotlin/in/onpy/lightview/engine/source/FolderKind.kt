// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

/** A library folder's kind, by the string `library_source.kind` and the user's folder keys store: never change one. */
enum class FolderKind(val dbValue: String, val encryption: Encryption) {
    Drive("drive", Encryption.None),
    DriveCrypt("drive-crypt", Encryption.RcloneCrypt),
    Phone("phone", Encryption.None),
    ;

    val signsIn: Boolean get() = this != Phone

    companion object {
        /** Null for a kind the engine doesn't know, such as a test's. */
        fun of(dbValue: String): FolderKind? = entries.firstOrNull { it.dbValue == dbValue }

        fun drive(encryption: Encryption): FolderKind = if (encryption == Encryption.RcloneCrypt) DriveCrypt else Drive
    }
}

enum class Encryption {
    None,

    RcloneCrypt,
}
