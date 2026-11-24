// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.toHex
import `in`.onpy.lightview.engine.source.DriveSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * Downloads a [ModelPack] and installs it through [Models]: the one place Light View fetches
 * model files.
 *
 * Contract:
 * - **Pinned hosts only:** every request, and every redirect it follows, must be [schemes]
 *   to a host in [hosts] (or a subdomain of one); anything else is refused before it is
 *   sent ([Outcome.HostRefused]). It only ever sends GET, and writes nothing anywhere but
 *   the phone.
 * - **Nothing unchecked is used:** each download's bytes are hashed as they arrive and must
 *   match the pin; a zip's model entries are taken by base name only, then every model
 *   file is checked again as [Models.install] moves it into place. Any failure leaves the
 *   component as it was.
 * - **Space first:** refused with [Outcome.NoSpace] when the download and the installed
 *   files would leave less than [LocalStorage.floorBytes] free; a disk that fills anyway
 *   ends the same way.
 * - **Cancelling** the calling coroutine stops within one buffer and deletes what was
 *   fetched; the call then throws [CancellationException] as usual.
 *
 * Not counted against the daily limit, and asks nothing about mobile data: the user
 * starts it, seeing its size.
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
        val needed = pack.downloadBytes + pack.installedBytes
        if (freeBytes() - needed < floorBytes) return Outcome.NoSpace(needed)
        val staged = models.staging(pack)
        var installed = false
        try {
            var done = 0L
            for (download in pack.downloads) {
                val target = File(staged, "$DOWNLOAD${pack.downloads.indexOf(download)}")
                val hash =
                    when (
                        val got =
                            get(
                                download.url,
                                target,
                            ) { n -> progress(Progress(done + n, pack.downloadBytes)) }
                    ) {
                        is Got.Failed -> return got.outcome
                        is Got.Hashed -> got.sha256
                    }
                if (hash != download.sha256) return Outcome.HashMismatch
                done += download.bytes
                when (download) {
                    is ModelPack.Download.File -> {
                        check(target.renameTo(File(staged, download.file))) { "Cannot name ${download.file}" }
                    }

                    is ModelPack.Download.Zip -> {
                        unzip(target, staged, download.holds)
                        target.delete()
                    }
                }
            }
            return when (models.install(pack, staged)) {
                Models.Install.Installed -> Outcome.Installed.also { installed = true }
                is Models.Install.HashMismatch, is Models.Install.Missing -> Outcome.HashMismatch
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            return Outcome.HostRefused(e.host)
        } catch (e: IOException) {
            // A call cancelled with the caller is the caller's cancellation, not the host's failure.
            currentCoroutineContext().ensureActive()
            LocalStorage.fullIn(e)?.let { return Outcome.NoSpace(needed) }
            return Outcome.Unreachable(e.javaClass.simpleName)
        } finally {
            if (!installed) staged.deleteRecursively()
        }
    }

    private sealed interface Got {
        data class Hashed(val sha256: String) : Got

        data class Failed(val outcome: Outcome) : Got
    }

    /** GETs [url] into [target], hashing it as it arrives; [read] hears the bytes so far. */
    private suspend fun get(url: String, target: File, read: (Long) -> Unit): Got {
        val call =
            client.newCall(
                Request
                    .Builder()
                    .url(url)
                    .get()
                    .build(),
            )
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
                receive(call, target, read)
            } finally {
                watcher.cancel()
            }
        }
    }

    private suspend fun receive(call: Call, target: File, read: (Long) -> Unit): Got {
        call.execute().use { response ->
            if (!response.isSuccessful) return Got.Failed(Outcome.Unreachable("HTTP ${response.code}"))
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1 shl 16)
            var total = 0L
            response.body.byteStream().use { input ->
                target.outputStream().use { out ->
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
            }
            return Got.Hashed(digest.digest().toHex())
        }
    }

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
    }
}
