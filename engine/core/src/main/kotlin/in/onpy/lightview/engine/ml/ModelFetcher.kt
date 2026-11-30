// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.toHex
import `in`.onpy.lightview.engine.source.DriveSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * The one place Light View fetches model files.
 * - Pinned hosts only: every request and redirect must go to a host in [hosts] over [schemes], or it is
 *   refused before it is sent. Only GET is ever sent.
 * - Nothing unchecked is used: bytes are hashed as they arrive, and checked again on install.
 * - A large zip's one entry is read by ranges, never the whole archive: no 206 is a failure. Breaks
 *   resume from the bytes received; three fruitless in a row, or twenty in all, fail.
 * - Not counted against the daily limit: the user starts it, seeing its size.
 */
class ModelFetcher(
    private val models: Models,
    private val freeBytes: () -> Long,
    client: OkHttpClient = DriveSource.SHARED,
    private val hosts: Set<String> = ModelCatalog.HOSTS,
    private val schemes: Set<String> = setOf("https"),
    private val floorBytes: Long = LocalStorage.FLOOR_BYTES,
) {
    /** How a [fetch] ended. */
    sealed interface Outcome {
        data object Installed : Outcome

        sealed interface Failure : Outcome

        data class NoSpace(val neededBytes: Long) : Failure

        data object HashMismatch : Failure

        data class Unreachable(val detail: String) : Failure

        data class HostRefused(val host: String) : Failure
    }

    /** Bytes fetched so far of [total], for the dialog and the notification. */
    data class Progress(val done: Long, val total: Long) {
        /** How far it is, as a whole percent. */
        val percent: Int get() = if (total > 0) (done * 100 / total).toInt() else 0
    }

    private val client =
        client
            .newBuilder()
            // Large files over slow links: a stall fails, a long download does not.
            .readTimeout(Duration.ofSeconds(60))
            .addNetworkInterceptor(::pinned)
            .build()

    private class Refused(val host: String) : IOException("Refused host $host")

    private fun pinned(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        val allowed = url.scheme in schemes && hosts.any { url.host == it || url.host.endsWith(".$it") }
        if (!allowed || chain.request().method != "GET") throw Refused(url.host)
        return chain.proceed(chain.request())
    }

    suspend fun fetch(pack: ModelPack, progress: (Progress) -> Unit = {}): Outcome {
        // Staging holds the zips and files downloaded whole, and the inflated entries.
        val needed =
            pack.downloads.sumOf { if (it is ModelPack.Download.ZipEntry) 0 else it.bytes } + pack.installedBytes
        if (freeBytes() - needed < floorBytes) return Outcome.NoSpace(needed)
        val staged = models.staging(pack)
        var installed = false
        try {
            var done = 0L
            for ((i, download) in pack.downloads.withIndex()) {
                val onRead = { n: Long -> progress(Progress(done + n, pack.downloadBytes)) }
                when (download) {
                    is ModelPack.Download.File -> {
                        getChecked(download, File(staged, download.file), onRead)?.let { return it }
                    }

                    is ModelPack.Download.Zip -> {
                        val target = File(staged, "$DOWNLOAD$i")
                        getChecked(download, target, onRead)?.let { return it }
                        unzip(target, staged, download.holds)
                        target.delete()
                    }

                    is ModelPack.Download.ZipEntry -> {
                        fetchEntry(download, File(staged, download.file), onRead)?.let { return it }
                    }
                }
                done += download.bytes
            }
            return when (models.install(pack, staged)) {
                Models.Install.Installed -> Outcome.Installed.also { installed = true }
                is Models.Install.HashMismatch, is Models.Install.Missing -> Outcome.HashMismatch
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            return Outcome.HostRefused(e.host)
        } catch (e: Unusable) {
            return Outcome.Unreachable(e.detail)
        } catch (e: IOException) {
            // A call cancelled with the caller is the caller's cancellation, not the host's failure.
            currentCoroutineContext().ensureActive()
            LocalStorage.fullIn(e)?.let { return Outcome.NoSpace(needed) }
            return Outcome.Unreachable(e.javaClass.simpleName)
        } finally {
            if (!installed) staged.deleteRecursively()
        }
    }

    private suspend fun getChecked(download: ModelPack.Download, target: File, read: (Long) -> Unit): Outcome.Failure? {
        val got = execute(request(download.url.toHttpUrl())) { receive(it, target, read) }
        return when {
            got is Got.Failed -> got.outcome
            got is Got.Hashed && got.sha256 != download.sha256 -> Outcome.HashMismatch
            else -> null
        }
    }

    private sealed interface Got {
        data class Hashed(val sha256: String) : Got

        data class Failed(val outcome: Outcome.Failure) : Got
    }

    private suspend fun <T> execute(request: Request, handle: suspend (Response) -> T): T {
        val call = client.newCall(request)
        return coroutineScope {
            // A read blocked on the network ends at once when the caller is cancelled: the
            // watcher, cancelled with it, cancels the call. Its caller runs on an IO thread.
            val watcher =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            try {
                call.execute().use { handle(it) }
            } finally {
                watcher.cancel()
            }
        }
    }

    private suspend fun receive(response: Response, target: File, read: (Long) -> Unit): Got {
        if (!response.isSuccessful) return Got.Failed(Outcome.Unreachable("HTTP ${response.code}"))
        val digest = MessageDigest.getInstance("SHA-256")
        response.body.byteStream().use { input ->
            target.outputStream().use { out -> copy(input, out, digest, read) }
        }
        return Got.Hashed(digest.digest().toHex())
    }

    /** Copies [input] to [out], hashing it; [read] hears the bytes so far. */
    private suspend fun copy(input: InputStream, out: OutputStream, digest: MessageDigest, read: (Long) -> Unit) {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            out.write(buffer, 0, n)
            total += n
            read(total)
        }
    }

    private class Unusable(val detail: String, val transient: Boolean = false) : IOException(detail)

    /** Writing what arrived failed: the phone's fault, never retried as a network break. */
    private class LocalWrite(cause: IOException) : IOException(cause)

    /**
     * In four requests when the central directory is in the zip's last 64 KB: a probe resolving the
     * redirect and size, that tail, the entry's local header, and its bytes.
     */
    private suspend fun fetchEntry(
        download: ModelPack.Download.ZipEntry,
        target: File,
        read: (Long) -> Unit,
    ): Outcome.Failure? {
        val zip = Ranged(download.url.toHttpUrl()).apply { resolve() }
        val tailStart = maxOf(0L, zip.total - TAIL)
        val tail = zip.bytes(tailStart, zip.total - tailStart, "tail")
        val located = locate(zip, tail, tailStart, download.entry)
        val header = zip.bytes(located.offset, LOCAL_HEADER, "local header").le()
        if (header.getInt(0) != LOCAL_SIGNATURE) throw Unusable("damaged local header")
        if (located.compressed != download.compressed) {
            throw Unusable("${download.entry}: ${located.compressed} bytes stored")
        }
        if (located.method != STORED && located.method != DEFLATED) {
            throw Unusable("compression method ${located.method}")
        }
        val data = located.offset + LOCAL_HEADER + u16(header, 26) + u16(header, 28)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        var received = 0L
        val sink = Inflating(located.method == DEFLATED, target.outputStream(), digest, download.bytes)
        sink.use {
            var fruitless = 0
            var breaks = 0
            while (received < located.compressed && sink.intact) {
                val before = received
                try {
                    zip.read(data + received, located.compressed - received, "entry") { r ->
                        val input = r.body.byteStream()
                        while (received < located.compressed && sink.intact) {
                            currentCoroutineContext().ensureActive()
                            val n =
                                input.read(
                                    buffer,
                                    0,
                                    minOf(buffer.size.toLong(), located.compressed - received).toInt(),
                                )
                            if (n < 0) throw EOFException("entry ended at $received")
                            try {
                                sink.take(buffer, n)
                            } catch (e: IOException) {
                                throw LocalWrite(e)
                            }
                            received += n
                            read(received)
                        }
                    }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (e is Refused || e is LocalWrite || (e is Unusable && !e.transient)) throw e
                    fruitless = if (received > before) 0 else fruitless + 1
                    if (fruitless >= MAX_FRUITLESS || ++breaks >= MAX_BREAKS) throw e
                    delay(RESUME_PAUSE_MS * fruitless)
                }
            }
            sink.finish()
        }
        return if (sink.intact && sink.written == download.bytes && digest.digest().toHex() == download.sha256) {
            null
        } else {
            Outcome.HashMismatch
        }
    }

    /**
     * A signed redirect URL is resolved again when it answers 403 after serving a range (it expired),
     * only if the archive keeps its size and ETag.
     */
    private inner class Ranged(private val release: HttpUrl) {
        private lateinit var url: HttpUrl
        private var etag: String? = null
        private var served = false

        var total = 0L
            private set

        suspend fun resolve() {
            execute(request(release, 0, 1)) { r ->
                checkRange(r, 0, 1, "probe")
                val size =
                    r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                        ?: throw Unusable("probe: no size")
                // A weak ETag can't guard a range (If-Range needs a strong one).
                val tag = r.header("ETag")?.takeUnless { it.startsWith("W/") }
                if (total > 0 && (size != total || (etag != null && tag != etag))) throw Unusable("the archive changed")
                url = r.request.url
                total = size
                etag = tag
            }
            served = false
        }

        suspend fun <T : Any> read(start: Long, length: Long, what: String, handle: suspend (Response) -> T): T {
            while (true) {
                val got =
                    execute(request(url, start, length, etag)) { r ->
                        if (r.code == FORBIDDEN && served) {
                            null
                        } else {
                            checkRange(r, start, length, what)
                            served = true
                            handle(r)
                        }
                    }
                if (got != null) return got
                resolve()
            }
        }

        suspend fun bytes(start: Long, length: Long, what: String): ByteArray =
            read(start, length, what) { r ->
                val bytes = r.body.bytes()
                if (bytes.size.toLong() != length) throw Unusable("$what: ${bytes.size} of $length bytes")
                bytes
            }
    }

    /** Stops taking once more than [cap] bytes came out or the stream is damaged. */
    private class Inflating(
        deflated: Boolean,
        private val out: OutputStream,
        private val digest: MessageDigest,
        private val cap: Long,
    ) : AutoCloseable {
        private val inflater = if (deflated) Inflater(true) else null
        private val buffer = ByteArray(1 shl 16)
        private var damaged = false

        var written = 0L
            private set

        val intact: Boolean get() = !damaged && written <= cap

        fun take(bytes: ByteArray, n: Int) {
            if (inflater == null) emit(bytes, n) else drain(inflater.apply { setInput(bytes, 0, n) })
        }

        /** A raw deflate stream can need one byte more than it has to finish. */
        fun finish() {
            if (inflater != null && !inflater.finished() && intact) drain(inflater.apply { setInput(ByteArray(1)) })
        }

        private fun drain(inflater: Inflater) {
            while (!inflater.finished() && intact) {
                val n =
                    try {
                        inflater.inflate(buffer)
                    } catch (e: DataFormatException) {
                        damaged = true
                        return
                    }
                if (n == 0) {
                    damaged = inflater.needsDictionary()
                    return
                }
                emit(buffer, n)
            }
        }

        private fun emit(bytes: ByteArray, n: Int) {
            written += n
            if (written > cap) return
            digest.update(bytes, 0, n)
            out.write(bytes, 0, n)
        }

        override fun close() {
            inflater?.end()
            out.close()
        }
    }

    private class Located(val method: Int, val compressed: Long, val offset: Long)

    private suspend fun locate(zip: Ranged, tail: ByteArray, tailStart: Long, entry: String): Located {
        try {
            val end = tail.le()
            val record =
                (tail.size - END_RECORD downTo 0).firstOrNull { end.getInt(it) == END_SIGNATURE }
                    ?: throw Unusable("no end of central directory")
            val count = u16(end, record + 10)
            val size = u32(end, record + 12)
            val start = u32(end, record + 16)
            if (count == 0xFFFF || size == UNSET || start == UNSET) throw Unusable("zip64 archive")
            if (size > MAX_DIRECTORY) throw Unusable("central directory of $size bytes")
            val directory =
                if (start >= tailStart) {
                    tail.copyOfRange((start - tailStart).toInt(), (start - tailStart + size).toInt())
                } else {
                    zip.bytes(start, size, "directory")
                }.le()
            var at = 0
            repeat(count) {
                if (directory.getInt(at) != ENTRY_SIGNATURE) throw Unusable("damaged central directory")
                val name = u16(directory, at + 28)
                val extra = u16(directory, at + 30)
                val comment = u16(directory, at + 32)
                val bytes = ByteArray(name).also { directory.get(at + 46, it) }
                if (String(bytes, Charsets.UTF_8) == entry) {
                    val compressed = u32(directory, at + 20)
                    if (compressed == UNSET || compressed == 0L) throw Unusable("$entry: unusable size")
                    return Located(u16(directory, at + 10), compressed, u32(directory, at + 42))
                }
                at += 46 + name + extra + comment
            }
            throw Unusable("$entry is not in the archive")
        } catch (e: IndexOutOfBoundsException) {
            throw Unusable("damaged zip")
        }
    }

    /** With [ifRange], a changed file answers 200 instead of the range. */
    private fun request(url: HttpUrl, start: Long = 0, length: Long = 0, ifRange: String? = null): Request =
        Request
            .Builder()
            .url(url)
            .get()
            .apply { if (length > 0) header("Range", "bytes=$start-${start + length - 1}") }
            .apply { if (ifRange != null) header("If-Range", ifRange) }
            .build()

    /** A 200 with the whole archive is not a ranged read. */
    private fun checkRange(r: Response, start: Long, length: Long, what: String) {
        if (r.code >= 500 || r.code == TOO_MANY) throw Unusable("$what: HTTP ${r.code}", transient = true)
        if (r.code != 206 || r.header("Content-Range")?.startsWith("bytes $start-${start + length - 1}/") != true) {
            throw Unusable("$what: HTTP ${r.code}, not the range asked")
        }
    }

    private fun ByteArray.le(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

    private fun u16(b: ByteBuffer, at: Int): Int = b.getShort(at).toInt() and 0xFFFF

    private fun u32(b: ByteBuffer, at: Int): Long = b.getInt(at).toLong() and UNSET

    /** A path in the zip never chooses where a file goes. */
    private suspend fun unzip(zip: File, dir: File, holds: List<String>) {
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || name !in holds) continue
                currentCoroutineContext().ensureActive()
                File(dir, name).outputStream().use { input.copyTo(it) }
            }
        }
    }

    private companion object {
        /** Never a model file's name. */
        const val DOWNLOAD = ".download-"

        const val END_RECORD = 22

        /** The archive's last bytes: the end record (22) and the longest zip comment (65,535) fit in them. */
        const val TAIL = END_RECORD + 0xFFFFL
        const val MAX_DIRECTORY = 16L shl 20
        const val UNSET = 0xFFFFFFFFL
        const val END_SIGNATURE = 0x06054b50
        const val ENTRY_SIGNATURE = 0x02014b50
        const val LOCAL_SIGNATURE = 0x04034b50
        const val LOCAL_HEADER = 30L
        const val STORED = 0
        const val DEFLATED = 8
        const val FORBIDDEN = 403
        const val TOO_MANY = 429
        const val MAX_FRUITLESS = 3
        const val MAX_BREAKS = 20
        const val RESUME_PAUSE_MS = 1_000L
    }
}
