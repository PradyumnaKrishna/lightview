// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse

/** What showing the library needs from the phone it runs on. */
class BrowsePorts(
    val display: PhoneDisplay,
    val originals: OriginalFiles,
    val players: Players,
    val downloads: DownloadNotices,
)

/** What Android shows of the phone's own items: their tiles, in its trash too, their files and their links. */
interface PhoneDisplay {
    /**
     * A file's tile as JPEG, with [side] as its short side, in Android's trash too; of a very long picture only the
     * middle. Null when there is none.
     */
    fun thumbnail(id: Long, side: Int, orientation: Int?, frontCamera: Boolean): ByteArray?

    /** Its file and its size upright, in Android's trash too; null when the store no longer has it. @throws SourceException when refused. */
    fun shown(id: Long): PhoneShown?

    /** The link other apps open it by. */
    fun link(id: Long): String
}

/** The links Android's players open an item by, and the video sizes this phone's hardware plays. */
interface Players {
    fun assetLink(assetId: String): String

    fun motionLink(assetId: String): String

    /** True when the size isn't known, so a video is never refused on a guess. */
    fun plays(width: Int, height: Int): Boolean
}

/** The cache of originals the user opened, sized by the limit the engine gives it. */
interface OriginalCache {
    fun cachedBytes(): Long

    fun clear()

    /** Files past [bytes] go, oldest first, at the next file kept; none go until the engine gives a limit. */
    fun limit(bytes: Long)
}

/**
 * Each original is downloaded once into a cache that viewing, saving and sharing all read, so a share after a view
 * downloads nothing. Every read goes through [OriginalFile.source].
 */
interface OriginalFiles : OriginalCache {
    suspend fun view(file: OriginalFile, tracker: DownloadTracker? = null): ViewResult

    suspend fun save(file: OriginalFile, tracker: DownloadTracker? = null): ItemExport

    suspend fun share(files: List<OriginalFile>, tracker: DownloadTracker? = null): List<ItemExport>

    fun hasView(contentKey: String): Boolean

    fun startShare(): ShareFolder.Share
}

/**
 * A download the user waits for, shown with its progress and a way to stop it while [read] runs. Each returns null
 * once the user stopped it; the caller's own cancellation still throws. An export's `videos` says every file is a
 * video, which the notice names.
 */
interface DownloadNotices {
    suspend fun original(bytes: Long, read: suspend (DownloadTracker) -> OriginalResult): OriginalResult?

    suspend fun save(files: Int, bytes: Long, videos: Boolean, read: suspend (DownloadTracker) -> ExportRun): ExportRun?

    suspend fun share(
        files: Int,
        bytes: Long,
        videos: Boolean,
        read: suspend (DownloadTracker) -> ExportRun,
    ): ExportRun?
}

interface DownloadTracker {
    fun bytes(n: Int)

    /** Counts as done either way: a cached file downloads nothing, yet progress must reach the total. */
    fun fileDone(size: Long)
}
