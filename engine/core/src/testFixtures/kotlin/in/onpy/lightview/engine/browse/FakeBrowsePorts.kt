// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse

import `in`.onpy.lightview.engine.source.FakePhoneMedia
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.readUpTo
import java.io.File
import java.nio.file.Files

fun testBrowse(
    display: PhoneDisplay = FakePhoneMedia(),
    originals: OriginalFiles = FakeOriginals(),
    players: Players = FakePlayers(),
    downloads: DownloadNotices = FakeDownloads(),
): BrowsePorts = BrowsePorts(display, originals, players, downloads)

class FakePlayers(var plays: Boolean = true) : Players {
    override fun assetLink(assetId: String) = "asset:$assetId"

    override fun motionLink(assetId: String) = "motion:$assetId"

    override fun plays(width: Int, height: Int) = plays
}

/** Reads each file's source to its end, as the cache does on a miss, so what it reads is counted and gated. */
open class FakeOriginals : OriginalFiles {
    val saved = mutableListOf<String>()
    val shared = mutableListOf<String>()

    /** Content keys whose view is cached. */
    val cached: MutableSet<String> = mutableSetOf()

    /** Null answers a view of the file read. */
    var viewResult: ViewResult? = null

    private val shares by lazy { ShareFolder(Files.createTempDirectory("shared").toFile()) }

    override suspend fun view(file: OriginalFile, tracker: DownloadTracker?): ViewResult {
        viewResult?.let { return it }
        read(file, tracker)
        return ViewResult.Ready(File("original-${file.contentKey}.jpg"), 1 to 1)
    }

    override suspend fun save(file: OriginalFile, tracker: DownloadTracker?): ItemExport {
        saved += file.assetId
        read(file, tracker)
        return ItemExport.Done("Downloads/Light View/${file.name}")
    }

    override suspend fun share(files: List<OriginalFile>, tracker: DownloadTracker?): List<ItemExport> =
        files.map { file ->
            shared += file.assetId
            read(file, tracker)
            ItemExport.Done("shared/${file.name}")
        }

    override fun hasView(contentKey: String) = contentKey in cached

    override fun startShare(): ShareFolder.Share = shares.start()

    override fun cachedBytes(): Long = 0

    override fun clear() = Unit

    override fun limit(bytes: Long) = Unit

    private fun read(file: OriginalFile, tracker: DownloadTracker?) {
        file.source.open(file.locator, ReadPattern.Sequential).use { it.readUpTo(0, it.size.toInt()) }
        tracker?.fileDone(file.size)
    }
}

/** Runs each download at once, or answers as one the user stopped while [stopping]. */
class FakeDownloads :
    DownloadNotices,
    DownloadTracker {
    var stopping = false

    /** Each run that ended, by the kind of download. */
    val ended = mutableListOf<String>()

    /** Each export's `videos`, in order. */
    val videos = mutableListOf<Boolean>()

    override suspend fun original(bytes: Long, read: suspend (DownloadTracker) -> OriginalResult) =
        run("original", read)

    override suspend fun save(files: Int, bytes: Long, videos: Boolean, read: suspend (DownloadTracker) -> ExportRun) =
        run("save", read).also { this.videos += videos }

    override suspend fun share(files: Int, bytes: Long, videos: Boolean, read: suspend (DownloadTracker) -> ExportRun) =
        run("share", read).also { this.videos += videos }

    override fun bytes(n: Int) = Unit

    override fun fileDone(size: Long) = Unit

    private suspend fun <T> run(kind: String, read: suspend (DownloadTracker) -> T): T? =
        (if (stopping) null else read(this)).also { ended += kind }
}
