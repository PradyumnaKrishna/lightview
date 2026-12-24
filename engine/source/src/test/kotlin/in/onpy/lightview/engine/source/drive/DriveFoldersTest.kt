// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.NameCipher
import `in`.onpy.lightview.engine.source.drive.Browse
import `in`.onpy.lightview.engine.source.drive.DriveFolders
import `in`.onpy.lightview.engine.source.drive.DriveLocation
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import `in`.onpy.lightview.engine.source.drive.Nesting
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class DriveFoldersTest {
    private val case = File(System.getProperty("lightview.crypt"), "standard")

    private val myDrive =
        Files.createTempDirectory("mydrive").toFile().apply {
            case.resolve("cipher").copyRecursively(resolve("Backups/photos"))
            resolve("Documents").mkdirs()
        }
    private val drive = FakeDrive(myDrive)
    private val tokens =
        object : TokenProvider {
            override fun token() = Token.Granted(drive.token)

            override fun invalidate(token: String) = Unit
        }
    private val source = DriveSource("root", tokens, drive.api)
    private val places = DrivePlaces(tokens, drive.api)

    @AfterTest
    fun stop() {
        drive.close()
        myDrive.deleteRecursively()
    }

    private fun kept(remote: String, drive: String = "[gdrive]\ntype = drive\n"): CryptConfig {
        val text = case.resolve("rclone.conf").readText() + "remote = $remote\n\n$drive"
        val imported = assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(text))
        assertFalse("token" in imported.section, "the Drive remote's token is never kept")
        return assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(imported.section)).config
    }

    private fun browse(config: CryptConfig) =
        DriveFolders(
            source,
            places,
            config.wraps?.let(DriveLocation::of),
            NameCipher(CryptKeys.derive(config), config)::decryptFolder,
        )

    @Test
    fun `a folder inside a library folder, or holding one, overlaps it, and a sibling does not`() {
        val backups = drive.id("Backups")
        val photos = drive.id("Backups/photos")
        val rooted = { root: String -> DriveSource(root, tokens, drive.api) }

        assertEquals(Nesting.Inside(backups), Nesting.of(photos, listOf(backups), rooted))
        assertEquals(Nesting.Holds(photos), Nesting.of(backups, listOf(photos), rooted))
        assertEquals(Nesting.Apart, Nesting.of(drive.id("Documents"), listOf(photos), rooted))
    }

    @Test
    fun `browsing starts at the remote's folder, found from its path, with names decrypted`() {
        val folders = browse(kept("gdrive:Backups/photos"))
        val top = assertIs<Browse.At>(folders.top())
        assertEquals(listOf("2024", "sizes"), top.folders.map { it.name })
        assertEquals(
            listOf("Goa trip"),
            assertIs<Browse.At>(folders.open(top.folders.first().id)).folders.map { it.name },
        )
    }

    @Test
    fun `the Drive remote's root folder is kept and the path starts there`() {
        val backups = assertIs<Listing.Listed>(source.folders("root")).dirs.single { it.path == "Backups" }.id
        val rooted = kept("gdrive:photos", "[gdrive]\ntype = drive\nroot_folder_id = $backups\ntoken = secret\n")

        assertEquals(browse(kept("gdrive:Backups/photos")).top(), browse(rooted).top())
    }

    @Test
    fun `with no Drive remote in the config, or no folder at its path, browsing starts from a link`() {
        assertEquals(Browse.NotFound, browse(kept("gdrive:Backups/photos", drive = "")).top())
        assertEquals(Browse.NotFound, browse(kept("gdrive:Backups/elsewhere")).top())
    }

    @Test
    fun `a plain Drive library is browsed from My Drive, names as they are`() {
        val top = assertIs<Browse.At>(DriveFolders(source, places, DriveLocation.PLAIN).top())

        assertEquals(listOf("Backups", "Documents"), top.folders.map { it.name })
    }

    @Test
    fun `what others share is browsed beside My Drive, a shared drive as a folder`() {
        drive.sharedWithMe = listOf("Backups")
        drive.sharedDrives = listOf("Documents")
        val folders = DriveFolders(source, places, DriveLocation.PLAIN)

        fun open(id: String) = assertIs<Browse.At>(folders.open(id)).folders

        val top = assertIs<Browse.At>(folders.top())
        assertEquals(
            listOf(DrivePlace.MyDrive, DrivePlace.SharedDrives, DrivePlace.SharedWithMe),
            top.folders.map { it.place },
        )
        assertEquals(listOf("Documents"), open(DrivePlace.SharedDrives.id).map { it.name })
        val shared = open(DrivePlace.SharedWithMe.id).single()
        assertEquals("Backups", shared.name)
        assertEquals(listOf("photos"), open(shared.id).map { it.name })
    }

    @Test
    fun `a remote of what is shared with the user starts there`() {
        drive.sharedWithMe = listOf("Backups")
        val shared = kept("gdrive:Backups/photos", "[gdrive]\ntype = drive\nshared_with_me = true\n")

        assertEquals(browse(kept("gdrive:Backups/photos")).top(), browse(shared).top())
    }

    @Test
    fun `a pasted link's folder comes with its own name`() {
        val folders = DriveFolders(source, places, DriveLocation.PLAIN)

        assertEquals("Backups", assertIs<Browse.At>(folders.openLinked(drive.id("Backups"))).name)
    }

    @Test
    fun `a pasted Drive link gives its folder ID`() {
        assertEquals(
            "1AbCdEfGhIjK",
            DriveFolders.folderIdOf("https://drive.google.com/drive/folders/1AbCdEfGhIjK?usp=sharing"),
        )
        assertEquals("1AbCdEfGhIjK", DriveFolders.folderIdOf("https://drive.google.com/drive/u/0/folders/1AbCdEfGhIjK"))
        assertEquals("1AbCdEfGhIjK", DriveFolders.folderIdOf("https://drive.google.com/open?id=1AbCdEfGhIjK"))
        assertEquals("1AbCdEfGhIjK", DriveFolders.folderIdOf(" 1AbCdEfGhIjK "))
        assertNull(DriveFolders.folderIdOf("my photos"))
    }
}
