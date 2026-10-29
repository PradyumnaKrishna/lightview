// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Locators and folder IDs are root-relative paths with `/` separators. */
class LocalFolderSource(private val folder: Path) : MediaSource {
    override val root = SourceDir(id = "", path = "")

    override fun list(dir: SourceDir): Listing {
        if (!Files.isDirectory(folder)) return Listing.Failed(SourceError.NotFound)
        val children =
            try {
                listDirectory(dir.path)
            } catch (e: AccessDeniedException) {
                return Listing.Failed(SourceError.PermissionRevoked)
            } catch (e: IOException) {
                return Listing.Failed(SourceError.Unknown)
            }
        val files = mutableListOf<SourceEntry>()
        val dirs = mutableListOf<SourceDir>()
        for ((path, attributes) in children) {
            val locator = locatorOf(path)
            if (attributes.isDirectory) {
                dirs += SourceDir(id = locator, path = locator)
            } else if (attributes.isRegularFile) {
                files +=
                    SourceEntry(
                        locator = locator,
                        remoteId = null,
                        name = path.fileName.toString(),
                        parentPath = dir.path,
                        size = attributes.size(),
                        modifiedAt = attributes.lastModifiedTime().toInstant(),
                        mimeType = null,
                    )
            }
        }
        return Listing.Listed(files, dirs)
    }

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        val channel =
            try {
                FileChannel.open(folder.resolve(locator), StandardOpenOption.READ)
            } catch (e: NoSuchFileException) {
                throw SourceException(SourceError.NotFound, "No such file: $locator", e)
            } catch (e: AccessDeniedException) {
                throw SourceException(SourceError.PermissionRevoked, "No access to $locator", e)
            } catch (e: IOException) {
                throw SourceException(SourceError.ReadFailed, "Cannot open $locator", e)
            }
        return object : SourceFile {
            override val size: Long = channel.size()

            override fun read(position: Long, dst: ByteBuffer): Int =
                try {
                    channel.read(dst, position)
                } catch (e: IOException) {
                    throw SourceException(SourceError.ReadFailed, "Reading $locator failed", e)
                }

            override fun close() = channel.close()
        }
    }

    override fun probe(locator: String): Presence =
        when {
            !Files.isDirectory(folder) -> Presence.Unknown(SourceError.NotFound)
            Files.isRegularFile(folder.resolve(locator), LinkOption.NOFOLLOW_LINKS) -> Presence.Present
            else -> Presence.Gone
        }

    private fun listDirectory(dir: String): List<Pair<Path, BasicFileAttributes>> =
        Files.newDirectoryStream(if (dir.isEmpty()) folder else folder.resolve(dir)).use { stream ->
            stream.map { path ->
                // Symbolic links are not followed, so a link cannot pull files from outside the root.
                path to Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }
        }

    private fun locatorOf(path: Path): String = folder.relativize(path).joinToString("/")
}
