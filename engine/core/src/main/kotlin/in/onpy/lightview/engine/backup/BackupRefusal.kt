// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

enum class BackupRefusal {
    /** Not a Light View backup at all. */
    NotABackup,

    MadeByNewer,

    /** A backup older than format 2, which is not read. */
    MadeBefore050,

    Damaged,

    Incomplete,
}
