// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system

import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.system.diagnostics.BuildInfo
import `in`.onpy.lightview.engine.system.diagnostics.ProcessExits
import `in`.onpy.lightview.engine.system.health.PhoneFacts
import `in`.onpy.lightview.engine.system.settings.OriginalCache
import `in`.onpy.lightview.engine.system.settings.PrefsStore

/**
 * @property files the no-backup folder the databases, kept previews and models live in.
 * @property originals the cache of originals the user opened, sized by the limit the engine gives it.
 */
class SystemPorts(
    val files: LocalFiles,
    val freeSpace: FreeSpace,
    val prefs: PrefsStore,
    val build: BuildInfo,
    val facts: PhoneFacts,
    val exits: ProcessExits,
    val originals: OriginalCache,
)
