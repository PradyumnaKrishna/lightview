// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.library.connections.FolderCrypt
import `in`.onpy.lightview.engine.library.connections.FolderSources
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.FakePhoneMedia
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.drive.DRIVE_API
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider

/** Unless told otherwise, with no crypt config and signed out of Drive. */
fun testFolders(
    catalog: CatalogDatabase,
    choices: FolderChoices,
    tokens: TokenProvider = SignedOut,
    driveApi: String = DRIVE_API,
    phone: PhoneMedia = FakePhoneMedia(),
    secrets: SecretStore = NoSecret,
    extra: FolderSources = FolderSources.NONE,
    askReader: suspend (FolderKind?) -> Unit = {},
): Folders {
    val crypt = FolderCrypt(choices, secrets, tokens, driveApi, changed = {})
    val sources = Sources(catalog, crypt, tokens, driveApi, phone, extra)
    return Folders(catalog, choices, sources, crypt, Sweep(catalog), changed = {}, askReader)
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
