// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.io.SecretStore
import `in`.onpy.lightview.engine.source.Token
import `in`.onpy.lightview.engine.source.TokenProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class FoldersTest {
    private val catalog = TestCatalog()
    private val folders =
        Folders(
            catalog.db,
            catalog.userData(),
            changed = {},
            secrets = NoSecret,
            tokens = SignedOut,
            sources = { _, _ -> FakeMediaSource() },
        )

    @Test
    fun `adding a folder twice keeps one copy`() {
        val first = folders.add("test", "root", "Test") as AddFolderResult.Added

        assertEquals(AddFolderResult.AlreadyAdded(first.sourceId), folders.add("test", "root", "Test"))
    }

    @Test
    fun `a removed folder leaves the library`() {
        val id = (folders.add("test", "root", "Test") as AddFolderResult.Added).sourceId

        folders.remove(id, fromLibrary = false)

        assertFalse(folders.exists(id))
    }

    private object NoSecret : SecretStore {
        override fun save(text: String) = Unit

        override fun load(): String? = null

        override fun delete() = Unit
    }

    private object SignedOut : TokenProvider {
        override fun token() = Token.SignInNeeded

        override fun invalidate(token: String) = Unit
    }
}
