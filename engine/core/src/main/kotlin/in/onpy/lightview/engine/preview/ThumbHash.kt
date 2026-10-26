// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * ThumbHash: a ~25-byte image placeholder the grid paints before a thumbnail file
 * loads. The app decodes it (a Dart port of the same algorithm).
 */
object ThumbHash {
    /** Largest input side; larger images give no better hash. */
    const val MAX_SIDE = 100

    /**
     * Encodes non-premultiplied RGBA pixels, row by row.
     *
     * @throws IllegalArgumentException when a side exceeds [MAX_SIDE] or [rgba] has
     *   the wrong length; callers scale first, so this is a bug.
     */
    fun encode(w: Int, h: Int, rgba: ByteArray): ByteArray {
        require(w in 1..MAX_SIDE && h in 1..MAX_SIDE && rgba.size == w * h * 4) { "Bad ThumbHash input ${w}x$h" }
        val n = w * h
        var avgR = 0f
        var avgG = 0f
        var avgB = 0f
        var avgA = 0f
        for (i in 0 until n) {
            val j = i * 4
            val alpha = (rgba[j + 3].toInt() and 255) / 255f
            avgR += alpha / 255f * (rgba[j].toInt() and 255)
            avgG += alpha / 255f * (rgba[j + 1].toInt() and 255)
            avgB += alpha / 255f * (rgba[j + 2].toInt() and 255)
            avgA += alpha
        }
        if (avgA > 0) {
            avgR /= avgA
            avgG /= avgA
            avgB /= avgA
        }

        val hasAlpha = avgA < n
        val lLimit = if (hasAlpha) 5 else 7
        val lx = max(1, (lLimit * w).toFloat().div(max(w, h)).roundToInt())
        val ly = max(1, (lLimit * h).toFloat().div(max(w, h)).roundToInt())
        val l = FloatArray(n)
        val p = FloatArray(n)
        val q = FloatArray(n)
        val a = FloatArray(n)
        // Composite atop the average colour and convert to luminance and two chroma axes.
        for (i in 0 until n) {
            val j = i * 4
            val alpha = (rgba[j + 3].toInt() and 255) / 255f
            val r = avgR * (1 - alpha) + alpha / 255f * (rgba[j].toInt() and 255)
            val g = avgG * (1 - alpha) + alpha / 255f * (rgba[j + 1].toInt() and 255)
            val b = avgB * (1 - alpha) + alpha / 255f * (rgba[j + 2].toInt() and 255)
            l[i] = (r + g + b) / 3f
            p[i] = (r + g) / 2f - b
            q[i] = r - g
            a[i] = alpha
        }

        val lChannel = Channel(max(3, lx), max(3, ly)).encode(w, h, l)
        val pChannel = Channel(3, 3).encode(w, h, p)
        val qChannel = Channel(3, 3).encode(w, h, q)
        val aChannel = if (hasAlpha) Channel(5, 5).encode(w, h, a) else null

        val isLandscape = w > h
        val header24 =
            (63f * lChannel.dc).roundToInt() or
                ((31.5f + 31.5f * pChannel.dc).roundToInt() shl 6) or
                ((31.5f + 31.5f * qChannel.dc).roundToInt() shl 12) or
                ((31f * lChannel.scale).roundToInt() shl 18) or
                (if (hasAlpha) 1 shl 23 else 0)
        val header16 =
            (if (isLandscape) ly else lx) or
                ((63f * pChannel.scale).roundToInt() shl 3) or
                ((63f * qChannel.scale).roundToInt() shl 9) or
                (if (isLandscape) 1 shl 15 else 0)
        val acStart = if (hasAlpha) 6 else 5
        val acCount = lChannel.ac.size + pChannel.ac.size + qChannel.ac.size + (aChannel?.ac?.size ?: 0)
        val hash = ByteArray(acStart + (acCount + 1) / 2)
        hash[0] = header24.toByte()
        hash[1] = (header24 shr 8).toByte()
        hash[2] = (header24 shr 16).toByte()
        hash[3] = header16.toByte()
        hash[4] = (header16 shr 8).toByte()
        if (aChannel != null) {
            hash[5] = ((15f * aChannel.dc).roundToInt() or ((15f * aChannel.scale).roundToInt() shl 4)).toByte()
        }
        var index = 0
        index = lChannel.writeTo(hash, acStart, index)
        index = pChannel.writeTo(hash, acStart, index)
        index = qChannel.writeTo(hash, acStart, index)
        aChannel?.writeTo(hash, acStart, index)
        return hash
    }

    private class Channel(val nx: Int, val ny: Int) {
        var dc = 0f
        var scale = 0f
        val ac: FloatArray

        init {
            var n = 0
            for (cy in 0 until ny) {
                var cx = if (cy > 0) 0 else 1
                while (cx * ny < nx * (ny - cy)) {
                    n++
                    cx++
                }
            }
            ac = FloatArray(n)
        }

        fun encode(w: Int, h: Int, channel: FloatArray): Channel {
            var n = 0
            val fx = FloatArray(w)
            for (cy in 0 until ny) {
                var cx = 0
                while (cx * ny < nx * (ny - cy)) {
                    var f = 0f
                    for (x in 0 until w) fx[x] = cos(PI / w * cx * (x + 0.5)).toFloat()
                    for (y in 0 until h) {
                        val fy = cos(PI / h * cy * (y + 0.5)).toFloat()
                        for (x in 0 until w) f += channel[x + y * w] * fx[x] * fy
                    }
                    f /= (w * h).toFloat()
                    if (cx > 0 || cy > 0) {
                        ac[n++] = f
                        scale = max(scale, abs(f))
                    } else {
                        dc = f
                    }
                    cx++
                }
            }
            if (scale > 0) for (i in ac.indices) ac[i] = 0.5f + 0.5f / scale * ac[i]
            return this
        }

        fun writeTo(hash: ByteArray, start: Int, index: Int): Int {
            var i = index
            for (v in ac) {
                val slot = start + (i shr 1)
                hash[slot] = (hash[slot].toInt() or ((15f * v).roundToInt() shl ((i and 1) shl 2))).toByte()
                i++
            }
            return i
        }
    }
}
