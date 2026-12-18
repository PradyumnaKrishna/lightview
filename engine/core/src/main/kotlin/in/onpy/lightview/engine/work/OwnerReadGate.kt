// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes

/**
 * Background work yields to reads the user waits for before each next file: every read shares one
 * Drive rate limit, so a photo opened mid-backfill would otherwise wait in line.
 */
class OwnerReadGate {
    private val waiting = MutableStateFlow(0)

    suspend fun <T> reading(read: suspend () -> T): T {
        waiting.update { it + 1 }
        try {
            return read()
        } finally {
            waiting.update { it - 1 }
        }
    }

    /** Waits while the user's reads run, at most [OWNER_YIELD]. */
    suspend fun awaitIdle() {
        withTimeoutOrNull(OWNER_YIELD) { waiting.first { it == 0 } }
    }

    private companion object {
        val OWNER_YIELD = 1.minutes
    }
}
