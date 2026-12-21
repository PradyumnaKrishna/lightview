// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class CauseTest {
    @Test
    fun `a full disk is NoSpace, another failure Unreadable`() {
        val full = IOException("write failed", Exception("write failed: ENOSPC (No space left on device)"))

        assertEquals(Cause.NoSpace, full.ownerCause())
        assertEquals(Cause.Unreadable, IOException("read failed: EIO (I/O error)").ownerCause())
    }
}
