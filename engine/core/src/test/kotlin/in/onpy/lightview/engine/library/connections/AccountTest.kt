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

    @Test
    fun `rememberAccount is called only after sign-in is accepted, not on a rejected account`() =
        runTest {
            val catalog = TestCatalog()
            catalog.db.librarySourceQueries.insert("drive", "root", "Photos", 0)
            val remembered = mutableListOf<String>()
            val base = FakeAuth("token", email = "user@example.com")
            val auth =
                object : Auth by base {
                    override fun rememberAccount(email: String) {
                        remembered += email
                    }
                }
            val account = Account(auth, {}, catalog.db, Clock.systemUTC(), MemoryPreference(WorkPreferences())) {}

            assertEquals(
                SignInResult.OtherAccount("user@example.com"),
                account.signIn { SignInResult.SignedIn("wrong@example.com") },
            )
            assertEquals(emptyList(), remembered)

            assertEquals(
                SignInResult.SignedIn("user@example.com"),
                account.signIn { SignInResult.SignedIn("user@example.com") },
            )
            assertEquals(listOf("user@example.com"), remembered)
        }
}
