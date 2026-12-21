// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DriveLocationTest {
    private val crypt = File(System.getProperty("lightview.crypt"), "standard/rclone.conf").readText()

    private fun locationOn(remote: String, wrapped: String): DriveLocation? {
        val config =
            assertIs<CryptConfig.Parsed.Valid>(
                CryptConfig.parse("${crypt}remote = $remote\n\n$wrapped"),
            ).config
        return config.wraps?.let(DriveLocation::of)
    }

    @Test
    fun `a crypt remote on a Drive remote gives its folder, from the Drive remote's root`() {
        assertEquals(
            DriveLocation("root", "Backups/photos"),
            locationOn("gdrive:/Backups/photos/", "[gdrive]\ntype = drive\n"),
        )
        assertEquals(
            DriveLocation("folder-id", "photos"),
            locationOn("gdrive:photos", "[gdrive]\ntype = drive\nroot_folder_id = folder-id\nteam_drive = shared\n"),
        )
        assertEquals(
            DriveLocation("shared", ""),
            locationOn("gdrive:", "[gdrive]\ntype = drive\nteam_drive = shared\n"),
        )
    }

    @Test
    fun `a crypt remote on another type of remote gives none`() {
        assertNull(locationOn("bucket:photos", "[bucket]\ntype = s3\n"))
    }

    @Test
    fun `the kept section names another type of remote it wraps and keeps none of its secrets`() {
        val imported =
            assertIs<CryptConfig.Parsed.Valid>(
                CryptConfig.parse(
                    "${crypt}remote = bucket:photos\n\n[bucket]\ntype = s3\nsecret_access_key = hidden\n",
                ),
            )
        assertEquals("\n[bucket]\ntype = s3\n", imported.section.substring(imported.section.indexOf("\n[bucket]")))
        val kept = assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(imported.section)).config
        assertNull(kept.wraps?.let(DriveLocation::of))
    }
}
