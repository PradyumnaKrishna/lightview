// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.db

enum class ScanStatus(val dbValue: String) {
    Running("running"),
    Complete("complete"),
    Incomplete("incomplete"),
    Failed("failed"),
    Interrupted("interrupted"),
}
