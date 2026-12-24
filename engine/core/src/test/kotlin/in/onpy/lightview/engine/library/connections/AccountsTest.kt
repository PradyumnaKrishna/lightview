// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.folder
import `in`.onpy.lightview.engine.library.folders.testAccounts
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountsTest {
    private val pipeline = PipelineHarness()
    private val folders = pipeline.choices.folders
    private val auth = FakeAuth("token", "a@example.com", "b@example.com")
    private val accounts = testAccounts(auth, folders, pipeline.catalog.db)

    private fun accountOf(root: String) = folders.folder("drive:$root")?.account

    @Test
    fun `folders from before accounts go to the first one signed in, and stay with it`() =
        runTest {
            folders.addFolder("drive", "old", "Old")

            accounts.signIn { SignInResult.SignedIn("a@example.com") }
            accounts.signIn { SignInResult.SignedIn("b@example.com") }

            assertEquals("a@example.com", accountOf("old"))
        }

    @Test
    fun `the account a former release used takes the older folders, not one signed in before it`() =
        runTest {
            auth.formerAccount = "b@example.com"
            auth.accounts.value = listOf("a@example.com")
            folders.addFolder("drive", "old", "Old")

            accounts.signIn { SignInResult.SignedIn("a@example.com") }
            assertNull(accountOf("old"))

            auth.accounts.value += "b@example.com"
            accounts.signIn { SignInResult.SignedIn("b@example.com") }
            assertEquals("b@example.com", accountOf("old"))
        }

    @Test
    fun `signing one account out asks for it, and work stops only once no folder can be read`() =
        runTest {
            folders.addFolder("drive", "one", "One", FolderAccess("a@example.com", null, null))
            folders.addFolder("drive", "two", "Two", FolderAccess("b@example.com", null, null))

            auth.signOut("b@example.com")
            assertEquals(AccessAlert.SignedOut(listOf("b@example.com")), accounts.signedOut())
            assertFalse(accounts.allSignedOut())

            auth.signOut("a@example.com")
            assertTrue(accounts.allSignedOut())
        }

    @Test
    fun `removing an account removes its folders alone`() =
        runTest {
            folders.addFolder("drive", "one", "One", FolderAccess("a@example.com", null, null))
            folders.addFolder("drive", "two", "Two", FolderAccess("b@example.com", null, null))
            val removed = mutableListOf<String>()

            accounts.remove("a@example.com") { removed += it }

            assertEquals(listOf("drive:one"), removed)
            assertEquals(listOf("b@example.com"), auth.accounts.value)
        }
}
