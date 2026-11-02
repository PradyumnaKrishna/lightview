// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.preview

import android.content.res.AssetFileDescriptor
import `in`.onpy.lightview.engine.io.ReadAheadFile
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.work.Activity
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class PlayableOriginal(
    val name: String,
    val size: Long,
    val motionVideoLength: Long?,
    val open: () -> SourceFile,
)

/**
 * Opens originals for playback as descriptors over byte ranges: the whole file, or
 * the video embedded at the end of a motion photo (players honour the range, so the
 * clip is never copied).
 *
 * Players reopen their content URI on every seek, so the last [maxOpen] originals
 * stay open with their [ReadAheadFile] blocks until [idleMillis] after the last
 * reader closed them. Closing flushes the metered source's byte count.
 *
 * Each open original is a download in [activity], counting what it read against the
 * file's size, so the Activity page and the viewer show how much has come down.
 *
 * @param locate the original behind an asset ID; null when the asset is gone.
 */
internal class Playback(
    private val descriptors: SourceDescriptors,
    private val activity: Activity,
    private val locate: (assetId: String) -> PlayableOriginal?,
    private val maxOpen: Int = 2,
    private val idleMillis: Long = 15_000,
    private val readAheadBytes: Int = 8 shl 20,
) {
    private class Entry(val file: ReadAheadFile, val work: Activity.Work) {
        var readers = 0

        fun close() {
            file.close()
            work.finish(Activity.Outcome.Done)
        }
    }

    private val open = LinkedHashMap<String, Entry>()
    private val closer = Executors.newSingleThreadScheduledExecutor()

    /** @throws FileNotFoundException for every failure: the content-provider contract allows nothing else. */
    fun open(assetId: String, motionClip: Boolean): AssetFileDescriptor {
        val original = locate(assetId) ?: throw FileNotFoundException("No such item: $assetId")
        val (start, length) =
            if (motionClip) {
                val clip = original.motionVideoLength ?: throw FileNotFoundException("No motion clip: $assetId")
                original.size - clip to clip
            } else {
                0L to original.size
            }
        val entry = acquire(assetId, original)
        val descriptor =
            try {
                descriptors.open(entry.file) { release(assetId, entry) }
            } catch (e: Exception) {
                // Otherwise the entry keeps a reader forever and is never closed.
                release(assetId, entry)
                throw FileNotFoundException("Cannot serve $assetId: ${e.message}").apply { initCause(e) }
            }
        return AssetFileDescriptor(descriptor.fd, start, length)
    }

    private fun acquire(assetId: String, original: PlayableOriginal): Entry {
        synchronized(this) { open[assetId]?.let { return use(assetId, it) } }
        // Opening reaches the provider and may be slow; do it outside the lock, which
        // release() on the descriptors' threads also takes.
        val work = activity.start(Activity.Stage.Opening, assetId, original.name, totalBytes = original.size)
        val fresh =
            try {
                Entry(ReadAheadFile(original.open().counting(work), readAheadBytes), work)
            } catch (e: SourceException) {
                work.finish(Activity.Outcome.Failed, e.error.name)
                throw FileNotFoundException("Cannot open $assetId: ${e.error}").apply { initCause(e) }
            }
        synchronized(this) {
            val existing = open[assetId]
            if (existing != null) fresh.close() // another open won the race
            return use(assetId, existing ?: fresh)
        }
    }

    // Hold the lock.
    private fun use(assetId: String, entry: Entry): Entry {
        open.remove(assetId)
        open[assetId] = entry
        entry.readers++
        while (open.size > maxOpen) {
            val idle = open.entries.firstOrNull { it.value.readers == 0 } ?: break
            open.remove(idle.key)
            idle.value.close()
        }
        return entry
    }

    private fun release(assetId: String, entry: Entry) {
        synchronized(this) { entry.readers-- }
        closer.schedule({
            synchronized(this) {
                if (entry.readers == 0 && open[assetId] === entry) {
                    open.remove(assetId)
                    entry.close()
                }
            }
        }, idleMillis, TimeUnit.MILLISECONDS)
    }
}

private fun SourceFile.counting(work: Activity.Work): SourceFile {
    val file = this
    return object : SourceFile by file {
        override fun read(position: Long, dst: ByteBuffer): Int = file.read(position, dst).also(work::read)
    }
}
