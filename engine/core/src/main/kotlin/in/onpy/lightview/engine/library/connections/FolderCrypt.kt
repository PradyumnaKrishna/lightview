// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.TokenProvider

/** The library's one rclone crypt config, kept as a secret. Blocks: call off the main thread. */
class FolderCrypt internal constructor(
    private val choices: FolderChoices,
    private val secrets: SecretStore,
    private val tokens: TokenProvider,
    private val driveApi: String,
    private val changed: () -> Unit,
) {
    /** Derived once: scrypt is deliberately slow. */
    private var crypt: Pair<CryptConfig, CryptKeys>? = null

    @Synchronized
    internal fun keys(): Pair<CryptConfig, CryptKeys>? =
        crypt ?: secrets
            .load()
            ?.let { text ->
                (CryptConfig.parse(text) as? CryptConfig.Parsed.Valid)?.config?.let { it to CryptKeys.derive(it) }
            }?.also { crypt = it }

    /**
     * Kept only when it opens the library's encrypted folders: a config with other passwords
     * would make every file read as unreadable. Blocks on the network.
     */
    @Synchronized
    fun import(text: String): CryptConfig.Parsed {
        val parsed = CryptConfig.parse(text)
        if (parsed !is CryptConfig.Parsed.Valid) return parsed
        val keys = CryptKeys.derive(parsed.config)
        refusal(parsed.config, keys)?.let { return CryptConfig.Parsed.Invalid(it) }
        secrets.save(parsed.section)
        crypt = parsed.config to keys
        recordChecks()
        return parsed
    }

    /** With no encrypted folder shown here, [config] must fit one of the library's checks, if any. */
    private fun refusal(config: CryptConfig, keys: CryptKeys): CryptProblem? {
        val encrypted = encrypted()
        val fits = { folder: LibraryFolder ->
            folder.cryptCheck?.let { ConfigCheck.fits(config, keys, folder.root, it) }
        }
        for (folder in encrypted.filter { it.shown }) {
            val check =
                fits(folder) ?: ConfigCheck.of(config, DriveSource(folder.root, tokens, driveApi), keys).let {
                    if (it is ConfigCheck.CantCheck) {
                        return CryptProblem.CantCheck(folder.name, it.error)
                    }
                    it == ConfigCheck.Opens
                }
            if (!check) {
                return CryptProblem.DoesNotOpen(folder.name)
            }
        }
        if (encrypted.none { it.shown } && encrypted.any { it.cryptCheck != null } &&
            encrypted.none { fits(it) == true }
        ) {
            return CryptProblem.DoesNotOpenLibrary
        }
        return null
    }

    /** Folders added before crypt checks were kept have none, and other devices need one. */
    internal fun recordChecks() {
        val missing = encrypted().filter { it.shown && it.cryptCheck == null }
        if (missing.isEmpty()) return
        val (config, keys) = keys() ?: return
        missing.forEach { choices.setCryptCheck(it.key, ConfigCheck.value(config, keys, it.root)) }
        changed()
    }

    fun remote(): String? =
        secrets
            .load()
            ?.lineSequence()
            ?.firstOrNull()
            ?.removeSurrounding("[", "]")

    internal fun checkOf(kind: FolderKind, folderId: String): String? {
        if (kind != FolderKind.DriveCrypt) return null
        return keys()?.let { (config, keys) -> ConfigCheck.value(config, keys, folderId) }
    }

    /** Forgets the config once no encrypted folder is shown here; on [import]'s lock, so none lands between. */
    @Synchronized
    internal fun forgetUnused() {
        if (encrypted().none { it.shown }) {
            secrets.delete()
            crypt = null
        }
    }

    private fun encrypted() = choices.folded().byName.filter { FolderKind.of(it.kind) == FolderKind.DriveCrypt }
}
