// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive
import okhttp3.Interceptor
import okhttp3.Response
import java.io.InterruptedIOException
import java.time.Duration
import kotlin.random.Random

/**
 * As rclone's Drive pacer: after a brief refusal every request waits, doubling per refusal and
 * halving per answer. [PER_REQUEST] stays well below a read's stall limit, so slowing down is
 * never taken for a stalled file.
 */
class DrivePacer(private val sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) }) : Interceptor {
    private var wait = Duration.ZERO

    override fun intercept(chain: Interceptor.Chain): Response {
        var waited = Duration.ZERO
        while (true) {
            val now = synchronized(this) { wait }
            if (!now.isZero) {
                pause(now)
                waited += now
            }
            val response = chain.proceed(chain.request())
            if (!refusedForNow(response)) {
                synchronized(this) { wait = if (wait <= MIN) Duration.ZERO else wait.dividedBy(2) }
                return response
            }
            val asked = response.header("Retry-After")?.toLongOrNull()?.let(Duration::ofSeconds) ?: Duration.ZERO
            val next =
                synchronized(this) {
                    wait = maxOf(MIN, wait.multipliedBy(2), asked).coerceAtMost(MAX)
                    wait
                }
            if (waited + next > PER_REQUEST) return response
            response.close()
        }
    }

    /** Jittered, so requests waiting together do not return together. */
    private fun pause(duration: Duration) {
        try {
            sleep(duration.plusMillis(Random.nextLong(duration.toMillis() / 4 + 1)))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Stopped while waiting for Drive").apply { initCause(e) }
        }
    }

    companion object {
        val MIN: Duration = Duration.ofSeconds(1)
        val MAX: Duration = Duration.ofSeconds(8)
        val PER_REQUEST: Duration = Duration.ofSeconds(20)

        /** Drive's reasons for a 403 that passes within seconds; daily quotas do not. */
        private val BRIEF_REASONS = listOf("rateLimitExceeded", "userRateLimitExceeded")

        /** One pacer for the process: Drive limits requests per project too, and every account signs in through one. */
        val DRIVE = DrivePacer()

        fun refusedForNow(response: Response): Boolean =
            response.code == 429 ||
                response.code in 500..599 ||
                (
                    response.code == 403 &&
                        BRIEF_REASONS.any { it in response.peekBody(REASON_BYTES).string() }
                )
    }
}
