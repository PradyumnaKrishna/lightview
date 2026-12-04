// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.Flow

/** Keeps work the user started going when the app leaves (on Android, a foreground service). */
interface OwnerTasks {
    /** When the platform refuses to hold it, [block] still runs, unprotected. */
    suspend fun <P : Any, T> during(title: String, progress: Flow<P?>, line: (P) -> String, block: suspend () -> T): T
}
