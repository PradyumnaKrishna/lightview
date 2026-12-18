// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.Context
import `in`.onpy.lightview.engine.backup.sync.state.IntentSecrets
import java.io.File

/**
 * Each secret in its own file in no-backup storage, sealed under the Keystore. The names never change:
 * secrets kept under them must stay readable.
 */
internal class KeystoreSecrets(context: Context) {
    private val dir = context.noBackupFilesDir

    val backupKey = KeystoreSecretStore(File(dir, "backup.key.enc"))

    val backupPassphrase = KeystoreUnlockedSecretStore(context, File(dir, "backup.passphrase.enc"))

    val syncKey = KeystoreSecretStore(File(dir, "sync.key.enc"))

    val cryptConfig = KeystoreSecretStore(File(dir, "crypt.conf.enc"))

    val intents = intentSecrets(File(dir, "sync.intents"))
}

// One file per intent, so one that can't be read never costs another.
private fun intentSecrets(dir: File): IntentSecrets {
    fun store(name: String) = KeystoreSecretStore(File(dir, "$name$SECRET"))
    return object : IntentSecrets {
        override fun load(name: String) = store(name).load()

        override fun save(name: String, text: String) {
            dir.mkdirs()
            store(name).save(text)
        }

        override fun delete(name: String) = store(name).delete()

        override fun names(): Set<String> =
            dir.listFiles().orEmpty().mapNotNullTo(mutableSetOf()) { file ->
                file.name.takeIf { it.endsWith(SECRET) }?.removeSuffix(SECRET)
            }
    }
}

private const val SECRET = ".enc"
