// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.common.replaceThrough
import java.io.File
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration

/**
 * Each account's Google picture, kept in [dir] so it shows offline.
 *
 * @param fetch blocks on the network; null when the account has none or Google can't be asked now.
 */
class AccountPhotos(
    private val dir: File,
    private val clock: Clock = Clock.systemUTC(),
    private val fetch: (account: String) -> ByteArray?,
) {
    /** Blocks on the network when none is kept, or it is old; an old one stands in when Google can't be asked. */
    fun of(account: String): File? {
        val file = fileOf(account)
        if (clock.millis() - file.lastModified() >= FRESH.toMillis()) {
            fetch(account)?.let { photo ->
                dir.mkdirs()
                file.replaceThrough(File(dir, "${file.name}.tmp")) { it.write(photo) }
                file.setLastModified(clock.millis())
            }
        }
        return file.takeIf(File::isFile)
    }

    fun forget(account: String) {
        fileOf(account).delete()
    }

    // Emails hold characters file names can't.
    private fun fileOf(account: String) =
        File(
            dir,
            MessageDigest
                .getInstance("SHA-256")
                .digest(account.lowercase().toByteArray())
                .take(12)
                .joinToString("") { "%02x".format(it) },
        )

    private companion object {
        val FRESH: Duration = Duration.ofDays(30)
    }
}
