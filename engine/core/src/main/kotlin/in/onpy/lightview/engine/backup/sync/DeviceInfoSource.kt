// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo

/** How sync names this phone to the user's others. */
fun interface DeviceInfoSource {
    fun info(): DeviceInfo
}
