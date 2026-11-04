// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertIs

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

        assertIs<BackupManifest.Decoded.Valid>(BackupManifest.decode(previousApp))
    }
}
