// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.test.runTest
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountTest {
    @Test
    fun `with Drive folders, signing in as another account signs out and is refused`() =
        runTest {
            val catalog = TestCatalog()
            catalog.db.librarySourceQueries.insert("drive", "root", "Photos", 0)
            val auth = FakeAuth("token", email = "user@example.com")
            val account = Account(auth, {}, catalog.db, Clock.systemUTC(), MemoryPreference(WorkPreferences())) {}

            val result = account.signIn { SignInResult.SignedIn("other@example.com") }

            assertEquals(SignInResult.OtherAccount("user@example.com"), result)
            assertNull(auth.account.value)
        }
}
