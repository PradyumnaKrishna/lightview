// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BackupManifestTest {
    private val manifest =
        BackupManifest
            .new(
                createdAt = Instant.parse("2026-11-12T06:00:00Z"),
                appVersion = "0.5.0",
                device = "Pixel",
                level = BackupLevel.Data,
                folders = listOf(BackupFolder("drive", crypt = true, id = "1AbC", name = "Library")),
                counts = BackupCounts(ops = 1, contents = 0, thumbnails = 0, previews = 0),
                bytes = 1,
            ).encode()

    @Test
    fun `a newer format is read when it needs no more than this app reads, and refused when it does`() {
        val additive =
            manifest
                .replace("\"version\": 3", "\"version\": 4")
                .replace("\"bytes\"", "\"later\": 1, \"bytes\"")
        val breaking = additive.replace("\"readVersion\": 3", "\"readVersion\": 4")

        assertIs<BackupManifest.Decoded.Valid>(BackupManifest.decode(additive))
        assertEquals(BackupManifest.Decoded.Invalid(BackupRefusal.MadeByNewer), BackupManifest.decode(breaking))
    }

    @Test
    fun `a backup of an earlier format is refused`() {
        val old =
            """{"format": "lightview-backup", "version": 2, "readVersion": 2, "createdAt": "2026-11-04T10:00:00Z", "level": "data"}"""

        assertEquals(BackupManifest.Decoded.Invalid(BackupRefusal.MadeEarlier), BackupManifest.decode(old))
    }
}
