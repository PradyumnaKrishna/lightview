// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Ends reads that stall. A file from [watch] whose `read` waits longer than [limit]
 * is closed from a watchdog thread. Closing ends a read blocked on the network (RSAF's
 * pipe, rclone's context), so the read fails, and [stalled] tells the caller why.
 *
 * Only one `read` call blocked for the whole limit counts. A slow download that keeps
 * receiving is not a stall, and neither is decoding between reads.
 */
internal class StallWatch(private val limit: Duration) {
    /** True once a watched file was closed for stalling; its reads then fail. */
    @Volatile
    var stalled = false
        private set

    fun watch(file: SourceFile): SourceFile =
        object : SourceFile by file {
            override fun read(position: Long, dst: ByteBuffer): Int {
                val check =
                    WATCHDOG.schedule({
                        stalled = true
                        runCatching { file.close() }
                    }, limit.toNanos(), TimeUnit.NANOSECONDS)
                try {
                    return file.read(position, dst)
                } finally {
                    check.cancel(false)
                }
            }
        }

    private companion object {
        /** One daemon thread for the process; a cancelled check is removed at once. */
        val WATCHDOG =
            ScheduledThreadPoolExecutor(1) { Thread(it, "lightview-stall-watch").apply { isDaemon = true } }
                .apply { removeOnCancelPolicy = true }
    }
}
