// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BackupManifestTest {
    @Test
    fun `a backup from the previous app can be restored`() {
        val manifest =
            BackupManifest(
                createdAt = Instant.parse("2026-11-04T10:00:00Z"),
                appVersion = "0.3.5",
                schemas = BackupDatabase.entries.associateWith { it.schemaVersion },
                includesPreviews = false,
                databaseBytes = 1,
                thumbnails = 0,
                thumbnailBytes = 0,
                previews = 0,
                previewBytes = 0,
            )
        val previousApp = manifest.encode().replace("\"lightview-backup\"", "\"lumavault-backup\"")

        assertTrue(assertIs<BackupManifest.Decoded.Valid>(BackupManifest.decode(previousApp)).manifest.fromPreviousApp)
    }

    @Test
    fun `a backup names its library folders, so a restore can tell another library apart`() {
        val folders = listOf(BackupFolder("drive-crypt", "1AbC", "Library"))
        val manifest =
            BackupManifest(
                Instant.EPOCH,
                "1",
                BackupDatabase.entries.associateWith { 1L },
                false,
                1,
                0,
                0,
                0,
                0,
                folders,
            )

        assertEquals(
            folders,
            assertIs<BackupManifest.Decoded.Valid>(BackupManifest.decode(manifest.encode())).manifest.folders,
        )
    }
}
