// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.backup.BackupPorts
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.library.LibraryPorts
import `in`.onpy.lightview.engine.media.MediaPorts
import `in`.onpy.lightview.engine.smart.SmartPorts
import `in`.onpy.lightview.engine.system.SystemPorts
import `in`.onpy.lightview.engine.work.WorkPorts

/**
 * What the [Engine] needs from the phone it runs on, grouped by the part of the engine that uses it:
 * Android provides it, and tests give fakes.
 */
class Platform(
    val basics: Basics,
    val system: SystemPorts,
    val work: WorkPorts,
    val library: LibraryPorts,
    val media: MediaPorts,
    val smart: SmartPorts,
    val backup: BackupPorts,
)
