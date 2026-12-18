// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.smart.analysis.Device
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class ExitLogTest {
    @Test
    fun `each exit is logged once, in the run log's words, and the latest tells how the last process ended`() {
        val catalog = TestCatalog()
        val reported =
            listOf(
                ProcessExit(ExitReason.Known.LowMemory, Instant.ofEpochMilli(2_000), null),
                ProcessExit(ExitReason.Known.Crash, Instant.ofEpochMilli(1_000), null),
                ProcessExit(ExitReason.Unknown(99), Instant.ofEpochMilli(500), null),
            )
        val log = ExitLog(catalog.db, { at -> reported.filter { it.at > at } }, Logger.None)

        val first = log.record()
        log.record()

        assertEquals(LastExit(Device.Exit.Memory, stoppedByUser = false), first)
        assertEquals(
            listOf("low memory", "crash", "reason 99"),
            catalog.db.runLogQueries
                .recent(10)
                .executeAsList()
                .map { it.trigger },
        )
    }
}
