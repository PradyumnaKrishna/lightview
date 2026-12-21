// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

/** One area's part of the saved settings; a change runs the settings' effects under their lock. */
@EngineInternal
interface Preference<T> {
    val value: T

    /** Returns the part as written. */
    suspend fun update(change: (T) -> T): T
}
