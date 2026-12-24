// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.space

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.drive.DrivePacer
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import org.junit.jupiter.api.AfterEach
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A resumable upload against a server that is busy for as long as [busy] says. */
class DriveUploadTest {
    private var busy: (request: Int) -> Boolean = { false }
    private var held = ByteArray(0)
    private var requests = 0
    private val bytes = ByteArray(AppData.CHUNK + 1000) { (it % 251).toByte() }

    private val server: HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext(
                "/upload/drive/v3/files",
            ) { it.answer(200) { responseHeaders.add("Location", "$root/session") } }
            createContext("/session", ::session)
            start()
        }

    private val root get() = "http://127.0.0.1:${server.address.port}"

    private val data =
        DriveAppData(
            object : TokenProvider {
                override fun token() = Token.Granted("token")

                override fun invalidate(token: String) = Unit
            },
            api = "$root/drive/v3",
            pacer = DrivePacer(sleep = {}),
            pause = {},
        )

    @AfterEach
    fun stop() = server.stop(0)

    // Takes a chunk's bytes even when it then answers busy, as a connection cut late does.
    private fun session(exchange: HttpExchange) {
        val part = exchange.requestBody.readBytes()
        val range = exchange.requestHeaders.getFirst("Content-Range").removePrefix("bytes ")
        if (!range.startsWith("*")) {
            val from = range.substringBefore('-').toInt()
            assertTrue(from <= held.size, "a gap at $from, $held.size held")
            held = held.copyOf(from) + part
        }
        when {
            busy(requests++) -> exchange.answer(503)
            held.size == bytes.size -> exchange.answer(200, """{"id":"f1","md5Checksum":"sum"}""")
            else -> exchange.answer(308) { responseHeaders.add("Range", "bytes=0-${held.size - 1}") }
        }
    }

    private fun HttpExchange.answer(code: Int, body: String = "", headers: HttpExchange.() -> Unit = {}) {
        headers()
        sendResponseHeaders(code, body.length.toLong().takeIf { it > 0 } ?: -1)
        responseBody.use { it.write(body.toByteArray()) }
    }

    @Test
    fun `an upload goes on from what Drive holds once Drive is no longer busy`() {
        // Longer than the pacer waits one request out, so the upload itself has to come back.
        busy = { it in 1..PACED * 2 }

        val file =
            java.io.File
                .createTempFile("pack", null)
                .apply { writeBytes(bytes) }
        val uploaded = data.create("pack", file)

        assertEquals(Uploaded("f1", "sum"), uploaded)
        assertContentEquals(bytes, held)
    }

    @Test
    fun `an upload Drive never takes ends with Drive's error`() {
        busy = { it > 0 }

        assertEquals(SourceError.Unavailable, assertFailsWith<SourceException> { data.create("pack", bytes) }.error)
    }

    private companion object {
        /** About as many requests as the pacer spends on one before giving it up. */
        const val PACED = 5
    }
}
