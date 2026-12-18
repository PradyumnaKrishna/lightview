// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync
import `in`.onpy.lightview.engine.source.SourceError
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncProblemTest {
    @Test
    fun `Drive unavailable after the pacer's retries passes, so sync is tried again soon, an unknown error doesn't`() {
        assertTrue(SyncProblem.Unreachable(SourceError.Unavailable).passes)
        assertFalse(SyncProblem.Unreachable(SourceError.Unknown).passes)
    }
}
