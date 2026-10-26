// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/**
 * A [MediaSource] over a local directory.
 *
 * Used for development against fixture media without any cloud bandwidth. It
 * lists one directory at a time, mirroring how a document provider is queried.
 * Locators are root-relative paths with `/` separators.
 */
class LocalFolderSource(private val root: Path) : MediaSource {
    override suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult {
        if (!Files.isDirectory(root)) return WalkResult.Incomplete(listOf(""), SourceError.NotFound)

        val failedDirs = mutableListOf<String>()
        var cause: SourceError? = null
        val pending = ArrayDeque(listOf(""))
        while (pending.isNotEmpty()) {
            val dir = pending.removeFirst()
            val children =
                try {
                    withContext(Dispatchers.IO) { listDirectory(dir) }
                } catch (e: AccessDeniedException) {
                    failedDirs += dir
                    cause = cause ?: SourceError.PermissionRevoked
                    continue
                } catch (e: IOException) {
                    failedDirs += dir
                    cause = cause ?: SourceError.Unknown
                    continue
                }
            for ((path, attributes) in children) {
                val locator = locatorOf(path)
                if (attributes.isDirectory) {
                    pending += locator
                } else if (attributes.isRegularFile) {
                    visit(
                        SourceEntry(
                            locator = locator,
                            remoteId = null,
                            name = path.fileName.toString(),
                            parentPath = dir,
                            size = attributes.size(),
                            modifiedAt = attributes.lastModifiedTime().toInstant(),
                            mimeType = null,
                        ),
                    )
                }
            }
        }
        return if (failedDirs.isEmpty()) {
            WalkResult.Complete
        } else {
            WalkResult.Incomplete(
                failedDirs,
                cause ?: SourceError.Unknown,
            )
        }
    }

    override fun open(locator: String): SourceFile {
        val channel =
            try {
                FileChannel.open(root.resolve(locator), StandardOpenOption.READ)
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

    private fun listDirectory(dir: String): List<Pair<Path, BasicFileAttributes>> =
        Files.newDirectoryStream(if (dir.isEmpty()) root else root.resolve(dir)).use { stream ->
            stream.map { path ->
                // Symbolic links are not followed, so a link cannot pull files from outside the root.
                path to Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }
        }

    private fun locatorOf(path: Path): String = root.relativize(path).joinToString("/")
}
