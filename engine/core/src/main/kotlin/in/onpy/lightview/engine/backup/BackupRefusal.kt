// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

enum class BackupRefusal {
    /** Not a Light View backup at all. */
    NotABackup,

    MadeByNewer,

    MadeEarlier,

    Damaged,

    Incomplete,
}
