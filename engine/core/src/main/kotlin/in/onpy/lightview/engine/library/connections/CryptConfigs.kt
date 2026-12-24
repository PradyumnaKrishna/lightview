// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import org.json.JSONObject
import java.security.MessageDigest

/** One crypt remote of an imported rclone.conf; [wraps] is where it keeps its files, as the file says. */
data class CryptRemote(val key: String, val name: String, val wraps: String)

sealed interface CryptImport {
    /** Every crypt remote in the file, each kept. */
    data class Remotes(val remotes: List<CryptRemote>) : CryptImport

    data class Unusable(val problem: CryptProblem) : CryptImport
}

/**
 * The rclone crypt configs imported on this device, sealed together as one secret. Each is keyed by the hash of
 * its section, so importing a config again keeps the one stored. Blocks: call off the main thread.
 */
class CryptConfigs internal constructor(private val choices: FolderChoices, secrets: SecretStore) {
    // Read on first use: the Keystore is slow to open.
    private val sections by lazy { CryptSections(secrets) }

    /** Derived once each: scrypt is deliberately slow. */
    private val derived = HashMap<String, Pair<CryptConfig, CryptKeys>>()

    @Synchronized
    fun import(text: String): CryptImport {
        val names = CryptConfig.remotes(text)
        if (names.isEmpty()) {
            return CryptImport.Unusable(
                (CryptConfig.parse(text) as? CryptConfig.Parsed.Invalid)?.problem ?: CryptProblem.NoCryptRemote,
            )
        }
        val parsed = names.map { CryptConfig.parse(text, it) }
        val valid = parsed.filterIsInstance<CryptConfig.Parsed.Valid>().map { it.section }
        if (valid.isEmpty()) return CryptImport.Unusable((parsed.first() as CryptConfig.Parsed.Invalid).problem)
        sections.all += valid.associateBy(::keyOf)
        return CryptImport.Remotes(valid.map { remoteOf(keyOf(it), it) })
    }

    @Synchronized
    internal fun keys(key: String): Pair<CryptConfig, CryptKeys>? =
        derived[key] ?: sections.all[key]
            ?.let { (CryptConfig.parse(it) as? CryptConfig.Parsed.Valid)?.config }
            ?.let { it to CryptKeys.derive(it) }
            ?.also { derived[key] = it }

    /** Null when this device has no such config. */
    fun remote(key: String): CryptRemote? = sections.all[key]?.let { remoteOf(key, it) }

    internal fun checkOf(key: String, folderId: String): String? =
        keys(key)?.let { (config, keys) -> ConfigCheck.value(config, keys, folderId) }

    /**
     * The stored config that opens [folder]: its own, or where another device named one this device holds
     * differently (rclone obscures a password anew in every file), any that fits the folder's check.
     */
    @Synchronized
    internal fun keyFor(folder: LibraryFolder): String? {
        val stored = sections.all.keys
        val check = folder.cryptCheck ?: return folder.crypt?.takeIf { it in stored }
        return (listOfNotNull(folder.crypt) + stored).firstOrNull { key ->
            keys(key)?.let { (config, keys) -> ConfigCheck.fits(config, keys, folder.root, check) } == true
        }
    }

    internal fun isEmpty(): Boolean = sections.all.isEmpty()

    /** Folders shown here from before configs were kept apart all read with the one there was: they take it, once. */
    @Synchronized
    internal fun adoptOlder(): Boolean {
        val only = sections.all.keys.singleOrNull() ?: return false
        val older = encrypted().filter { it.shown && it.crypt == null && (it.cryptCheck == null || keyFor(it) == only) }
        older.forEach { folder ->
            checkOf(only, folder.root)?.let { choices.setAccess(folder.key, FolderAccess(null, only, it)) }
        }
        return older.isNotEmpty()
    }

    /** Keeps only the configs a library folder uses; on [import]'s lock, so none lands between. */
    @Synchronized
    internal fun forgetUnused() {
        val used = encrypted().mapNotNullTo(mutableSetOf(), ::keyFor)
        if (sections.all.keys.all { it in used }) return
        sections.all = sections.all.filterKeys { it in used }
        derived.keys.retainAll(used)
    }

    private fun encrypted() = choices.folded().folders.filter { FolderKind.of(it.kind) == FolderKind.DriveCrypt }
}

/** The configs' sections by key, sealed together. */
private class CryptSections(private val secrets: SecretStore) {
    /** Before configs were kept apart, the secret was the one config's section itself. */
    var all: Map<String, String> =
        secrets.load().let { text ->
            when {
                text == null -> emptyMap()
                text.startsWith("{") -> JSONObject(text).let { json -> json.keySet().associateWith(json::getString) }
                else -> mapOf(keyOf(text) to text)
            }
        }
        set(sections) {
            if (sections.isEmpty()) secrets.delete() else secrets.save(JSONObject(sections).toString())
            field = sections
        }
}

private fun remoteOf(key: String, section: String) =
    CryptRemote(
        key,
        name = section.lineSequence().first().removeSurrounding("[", "]"),
        wraps =
            section
                .lineSequence()
                .firstOrNull { it.startsWith("remote =") }
                ?.substringAfter('=')
                ?.trim()
                .orEmpty(),
    )

private fun keyOf(section: String): String =
    MessageDigest.getInstance("SHA-256").digest(section.toByteArray()).joinToString("") { "%02x".format(it) }
