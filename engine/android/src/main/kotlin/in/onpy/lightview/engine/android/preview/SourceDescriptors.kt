// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.preview

import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer

// Each descriptor gets its own handler thread: the platform delivers reads on it, and it must
// never be the thread consuming the descriptor.
internal class SourceDescriptors(private val storage: StorageManager) {
    fun open(file: SourceFile, released: () -> Unit = {}): SourceDescriptor {
        val thread = HandlerThread("lightview-fd").apply { start() }
        val descriptor = SourceDescriptor()
        val callback =
            object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = file.size

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                    val buffer = ByteBuffer.wrap(data, 0, size)
                    try {
                        while (buffer.hasRemaining() && file.read(offset + buffer.position(), buffer) > 0) Unit
                    } catch (e: SourceException) {
                        // The reader only sees EIO; keep the classified failure for the caller.
                        descriptor.sourceFailure = e
                        throw ErrnoException("read", OsConstants.EIO)
                    }
                    return buffer.position()
                }

                override fun onRelease() {
                    released()
                    thread.quitSafely()
                }
            }
        descriptor.fd =
            try {
                storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
            } catch (e: Exception) {
                // No descriptor means onRelease never runs; stop the thread here instead.
                thread.quitSafely()
                throw e
            }
        return descriptor
    }
}

internal class SourceDescriptor {
    lateinit var fd: ParcelFileDescriptor
        internal set

    @Volatile var sourceFailure: SourceException? = null
        internal set
}
