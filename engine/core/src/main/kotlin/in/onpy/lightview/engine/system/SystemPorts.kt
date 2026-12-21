// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system

import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.system.diagnostics.BuildInfo
import `in`.onpy.lightview.engine.system.diagnostics.ProcessExits
import `in`.onpy.lightview.engine.system.health.PhoneFacts
import `in`.onpy.lightview.engine.system.settings.PrefsStore

/**
 * @property files the no-backup folder the databases, kept previews and models live in.
 * @property browse what showing the library needs: the phone's tiles, the cache of originals.
 */
class SystemPorts(
    val files: LocalFiles,
    val freeSpace: FreeSpace,
    val prefs: PrefsStore,
    val build: BuildInfo,
    val facts: PhoneFacts,
    val exits: ProcessExits,
    val browse: BrowsePorts,
)
