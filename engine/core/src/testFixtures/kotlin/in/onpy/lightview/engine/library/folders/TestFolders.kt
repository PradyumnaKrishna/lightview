// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders

import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.connections.Accounts
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.CryptConfigs
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.library.connections.FolderSources
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.drive.DRIVE_API
import `in`.onpy.lightview.engine.work.WorkPreferences
import java.io.File
import java.time.Clock

/** Unless told otherwise, with no crypt config and signed out of Drive. */
fun testFolders(
    catalog: CatalogDatabase,
    choices: FolderChoices,
    auth: Auth = FakeAuth("", emails = emptyArray()),
    driveApi: String = DRIVE_API,
    phone: PhoneMedia = FakePhoneMedia(),
    secrets: SecretStore = NoSecret,
    extra: FolderSources = FolderSources.NONE,
    askReader: suspend (FolderKind?) -> Unit = {},
): Folders {
    val crypt = CryptConfigs(choices, secrets)
    val sources = Sources(catalog, choices, crypt, testAccounts(auth, choices, catalog), driveApi, phone, extra)
    val files = PreviewFiles(File("masters"), File("thumbs"))
    return Folders(
        catalog,
        choices,
        Subfolders(catalog, choices, Sweep(catalog), files, changed = {}),
        sources,
        crypt,
        changed = {},
        askReader,
    )
}

private object NoSecret : SecretStore {
    override fun save(text: String) = Unit

    override fun load(): String? = null

    override fun delete() = Unit
}

fun testAccounts(
    auth: Auth,
    choices: FolderChoices,
    catalog: CatalogDatabase,
    foldersChanged: suspend () -> Unit = {},
): Accounts =
    Accounts(auth, choices, {
    }, catalog, Clock.systemUTC(), MemoryPreference(WorkPreferences()), foldersChanged)
