// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

enum class BackupRefusal {
    NotABackup,

    MadeByNewer,

    MadeEarlier,

    Damaged,

    Incomplete,
}
