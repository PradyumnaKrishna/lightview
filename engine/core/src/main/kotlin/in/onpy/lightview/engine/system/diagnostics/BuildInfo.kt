// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics

/** The app's build and the phone's. */
interface BuildInfo {
    val versionCode: Long

    /** The phone's build fingerprint: a system update may change how models run. */
    val fingerprint: String
}
