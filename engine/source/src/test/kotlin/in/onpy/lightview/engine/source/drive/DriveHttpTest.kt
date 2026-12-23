// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DriveHttpTest {
    private val tokens =
        object : TokenProvider {
            override fun token() = Token.Granted("token")

            override fun invalidate(token: String) = Unit
        }

    @Test
    fun `cancelling a stalled request aborts it promptly`() =
        runBlocking {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.executor = Executors.newCachedThreadPool { runnable -> Thread(runnable).apply { isDaemon = true } }
            server.createContext("/stall") { exchange ->
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                exchange.use {
                    val bytes = "ok".toByteArray()
                    it.sendResponseHeaders(200, bytes.size.toLong())
                    it.responseBody.write(bytes)
                }
            }
            server.start()
            try {
                val client = OkHttpClient.Builder().readTimeout(Duration.ofSeconds(30)).build()
                val drive = DriveHttp(tokens, DrivePacer(sleep = {}), client)
                val call =
                    async(Dispatchers.IO) {
                        drive
                            .execute(Request.Builder().url("http://127.0.0.1:${server.address.port}/stall"))
                            .use { it.body.string() }
                    }
                assertTrue(started.await(5, TimeUnit.SECONDS), "the request never reached the server")

                val elapsed =
                    measureTimeMillis {
                        call.cancel()
                        assertFailsWith<CancellationException> { call.await() }
                    }

                assertTrue(elapsed < 2_000, "cancellation took $elapsed ms")
            } finally {
                release.countDown()
                server.stop(0)
            }
        }
}
