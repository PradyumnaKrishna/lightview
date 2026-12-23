// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.EngineInternal
import `in`.onpy.lightview.engine.common.diskFullIn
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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException

/** Lets a fetched change take effect only while its download is still wanted. */
@EngineInternal
fun interface CommitGate {
    /** Runs [commit], or throws [CancellationException] when the download was cancelled first. */
    suspend fun enter(commit: suspend () -> Unit)

    companion object {
        val Open = CommitGate { commit -> commit() }
    }
}

/**
 * The one place Light View fetches model files.
 * - Pinned hosts only: every request and redirect must go to a host in [hosts] over [schemes], or it is
 *   refused before it is sent. Only GET is ever sent.
 * - Nothing unchecked is used: each file is hashed once complete, and checked again on install.
 * - What arrived stays in the pack's staging folder until the pack installs, so a fetch resumes from
 *   it by range, in this process or a later one. A break, a full phone or a cancellation keeps it;
 *   bytes that fail their pin, or a host that refuses or answers unusably, discard it.
 * - A pack is installed only through the caller's [CommitGate], so a cancelled download installs nothing.
 * - Breaks resume from the bytes received; three fruitless in a row, or twenty in all, fail.
 * - Not counted against the daily limit: the user starts it, seeing its size.
 * - Only the engine's own modules can build one: [Models] is engine-internal.
 */
class ModelFetcher(
    @EngineInternal val models: Models,
    private val freeBytes: () -> Long,
    private val hosts: Set<String> = ModelCatalog.HOSTS,
    private val schemes: Set<String> = setOf("https"),
    private val floorBytes: Long,
    private val registryUrl: String? = ModelCatalog.REGISTRY_URL,
) {
    sealed interface Outcome {
        data object Installed : Outcome

        sealed interface Failure : Outcome

        data class NoSpace(val neededBytes: Long) : Failure

        data object HashMismatch : Failure

        /** [resumable]: a break, after which what arrived is kept and the next fetch resumes from it. */
        data class Unreachable(val detail: String, val resumable: Boolean) : Failure

        data class HostRefused(val host: String) : Failure
    }

    data class Progress(val done: Long, val total: Long) {
        val percent: Int get() = if (total > 0) (done * 100 / total).toInt() else 0
    }

    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(CONNECT_TIMEOUT)
            // Large files over slow links: a stall fails, a long download does not.
            .readTimeout(STALL_LIMIT)
            .addNetworkInterceptor(::pinned)
            .build()

    private class Refused(val host: String) : IOException("Refused host $host")

    private fun pinned(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        val allowed = url.scheme in schemes && hosts.any { url.host == it || url.host.endsWith(".$it") }
        if (!allowed || chain.request().method != "GET") throw Refused(url.host)
        return chain.proceed(chain.request())
    }

    @EngineInternal
    suspend fun fetch(
        pack: ModelPack,
        gate: CommitGate = CommitGate.Open,
        progress: (Progress) -> Unit = {},
    ): Outcome {
        val staged = models.staging(pack)
        val needed = pack.downloadBytes - staged.walk().filter { it.isFile }.sumOf { it.length() }
        if (freeBytes() - needed < floorBytes) return Outcome.NoSpace(needed)
        try {
            var done = 0L
            for (download in pack.downloads) {
                val failure =
                    getWhole(download, File(staged, download.file)) {
                        progress(Progress(done + it, pack.downloadBytes))
                    }
                if (failure != null) return discarded(pack, failure)
                done += download.bytes
                progress(Progress(done, pack.downloadBytes))
            }
            var installed: Models.Install = Models.Install.Missing("")
            gate.enter { installed = models.install(pack, staged) }
            return when (val outcome = installed) {
                Models.Install.Installed -> Outcome.Installed

                is Models.Install.HashMismatch, is Models.Install.Missing -> Outcome.HashMismatch

                // The packs' own volume refused a rename: a bug, which drops the want.
                is Models.Install.NotMoved -> error("Cannot move ${outcome.file} into place")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            return discarded(pack, Outcome.HostRefused(e.host))
        } catch (e: Unusable) {
            return if (e.transient) {
                Outcome.Unreachable(e.detail, resumable = true)
            } else {
                discarded(pack, Outcome.Unreachable(e.detail, resumable = false))
            }
        } catch (e: IOException) {
            // A call cancelled with the caller is the caller's cancellation, not the host's failure.
            currentCoroutineContext().ensureActive()
            diskFullIn(e)?.let { return Outcome.NoSpace(needed) }
            return Outcome.Unreachable(e.javaClass.simpleName, resumable = true)
        }
    }

    private fun discarded(pack: ModelPack, failure: Outcome.Failure): Outcome.Failure =
        failure.also { models.discard(pack) }

    /**
     * A whole file by GET, resumed from what [target] holds. Tries [download]'s bundled URLs in order;
     * if every bundled URL fails, fetches [registryUrl] (still pinned to [hosts] and [schemes]) for
     * fallback mirror URLs keyed by [download]'s SHA-256. Bytes are always checked against [download]'s pin.
     */
    private suspend fun getWhole(
        download: ModelPack.Download,
        target: File,
        onDisk: (Long) -> Unit,
    ): Outcome.Failure? {
        val tried = LinkedHashSet<String>()
        var lastError: IOException? = null
        var lastFailure: Outcome.Failure? = null

        suspend fun tryUrls(urls: List<String>): Boolean {
            for (raw in urls) {
                if (!tried.add(raw)) continue
                val url =
                    try {
                        raw.toHttpUrl()
                    } catch (_: IllegalArgumentException) {
                        continue
                    }
                try {
                    downloadFrom(url, download.bytes, target, onDisk)
                    if (Models.sha256(target) == download.sha256) return true
                    // Complete bytes that fail the pin must not be resumed from.
                    target.delete()
                    lastFailure = Outcome.HashMismatch
                    lastError = null
                } catch (e: LocalWrite) {
                    throw e
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    lastError = e
                    lastFailure = null
                }
            }
            return false
        }

        if (tryUrls(download.urls)) return null
        val fallback = fetchFallback(download.sha256)
        if (fallback != null && tryUrls(fallback)) return null
        lastError?.let { throw it }
        return lastFailure ?: Outcome.HashMismatch
    }

    private suspend fun downloadFrom(url: HttpUrl, bytes: Long, target: File, onDisk: (Long) -> Unit) {
        resume(target, bytes, onDisk) { from, take ->
            execute(request(url, from)) { r ->
                when {
                    from > 0 && r.code == PARTIAL && r.header("Content-Range")?.startsWith("bytes $from-") == true -> {
                        take(r.body.byteStream(), from)
                    }

                    r.code == OK -> {
                        take(r.body.byteStream(), 0)
                    }

                    r.code >= 500 || r.code == TOO_MANY -> {
                        throw Unusable("HTTP ${r.code}", transient = true)
                    }

                    else -> {
                        throw Unusable("HTTP ${r.code}")
                    }
                }
            }
        }
    }

    private suspend fun fetchFallback(sha256: String): List<String>? {
        val url = registryUrl?.let { runCatching { it.toHttpUrl() }.getOrNull() } ?: return null
        val body =
            try {
                execute(request(url, from = 0)) { r ->
                    if (r.code == OK) r.body.string() else null
                }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                null
            } ?: return null
        return ModelRegistry.mirrors(body, sha256)
    }

    /**
     * Appends to [target] until it holds [length] bytes, or the host's file ends short of them (a
     * break throws instead). [open] asks for the bytes from an offset and hands its callback the
     * stream with the offset it starts at: 0 when the host sent the whole file.
     */
    private suspend fun resume(
        target: File,
        length: Long,
        onDisk: (Long) -> Unit,
        open: suspend (from: Long, take: suspend (InputStream, Long) -> Unit) -> Unit,
    ) {
        if (target.length() > length) target.delete()
        val buffer = ByteArray(1 shl 16)
        var fruitless = 0
        var breaks = 0
        var ended = false
        while (!ended && target.length() < length) {
            val before = target.length()
            // Counted here, not from the file's length: a host that sent the whole file again truncated it.
            var received = 0L
            onDisk(before)
            try {
                open(before) { input, from ->
                    var held = from
                    val out =
                        try {
                            FileOutputStream(target, from > 0)
                        } catch (e: IOException) {
                            throw LocalWrite(e)
                        }
                    out.use {
                        while (held < length) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), length - held).toInt())
                            if (n < 0) {
                                ended = true
                                break
                            }
                            try {
                                out.write(buffer, 0, n)
                            } catch (e: IOException) {
                                throw LocalWrite(e)
                            }
                            held += n
                            received += n
                            onDisk(held)
                        }
                    }
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is Refused || e is LocalWrite || (e is Unusable && !e.transient)) throw e
                fruitless = if (received > 0) 0 else fruitless + 1
                if (fruitless >= MAX_FRUITLESS || ++breaks >= MAX_BREAKS) throw e
                delay(RESUME_PAUSE_MS * fruitless)
            }
        }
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

    private class Unusable(val detail: String, val transient: Boolean = false) : IOException(detail)

    /** Writing what arrived failed: the phone's fault, never retried as a network break. */
    private class LocalWrite(cause: IOException) : IOException(cause)

    private fun request(url: HttpUrl, from: Long): Request =
        Request
            .Builder()
            .url(url)
            .get()
            .apply { if (from > 0) header("Range", "bytes=$from-") }
            .build()

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(30)
        val STALL_LIMIT: Duration = Duration.ofSeconds(60)

        const val OK = 200
        const val PARTIAL = 206
        const val TOO_MANY = 429
        const val MAX_FRUITLESS = 3
        const val MAX_BREAKS = 20
        const val RESUME_PAUSE_MS = 1_000L
    }
}
