// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.diagnostics.Logger
import `in`.onpy.lightview.engine.work.Placement
import java.io.File
import java.io.IOException

/**
 * XNNPACK goes to r50 only, and r50 is held while memory keeps ending the processes it ran in. Each r50
 * session leaves a marker from open to close saying whether it runs under XNNPACK, so the next process
 * can tell what the last one died with. Memory exits count for this app [version] only, so an update
 * releases a hold.
 */
class Device(
    private val markers: File,
    private val phone: PhoneLoad,
    private val version: Long,
    private val capable: () -> Boolean,
    private val log: Logger = Logger.None,
) : PhoneLoad by phone,
    Acceleration {
    @Volatile
    private var started = false

    enum class Exit { NativeCrash, Memory, Other }

    /**
     * A native crash or memory exit with r50 under XNNPACK sends r50 to the CPU for good; a memory exit
     * on the CPU counts towards holding it. Until this runs, r50 is held.
     */
    fun started(exit: Exit) {
        val memory = exit == Exit.Memory
        markers.listFiles { file -> file.name.endsWith(OPEN) }?.forEach { open ->
            val key = open.name.removeSuffix(OPEN)
            if (read(open) == XNNPACK) {
                if (memory || exit == Exit.NativeCrash) write(cpu(key), "")
            } else if (memory) {
                write(held(key), "${memoryExits(key) + 1} $version")
            }
            open.delete()
        }
        started = true
    }

    override fun threading(model: Model): Threading {
        val placement = Placement.current()
        return Threading.at(placement).also {
            log.debug(
                "analysis: ${model.name} opens with ${it.threads} threads, spin ${it.spin.name.lowercase()}: $placement",
            )
        }
    }

    override fun holds(model: Model) = model.name == R50 && (!started || memoryExits(model.key.value) >= HOLD)

    override fun opening(model: Model): Boolean {
        if (model.name != R50) return false
        val key = model.key.value
        val headroom = phone.memory().headroomBytes
        val capable = capable()
        val memoryExits = memoryExits(key)
        val sentToCpu = cpu(key).exists()
        val xnnpack =
            started &&
                capable &&
                headroom >= model.sessionBytes + XNNPACK_EXTRA + Analysis.MEMORY_MARGIN &&
                memoryExits == 0 &&
                !sentToCpu
        val accelerated = write(open(key), if (xnnpack) XNNPACK else CPU) && xnnpack
        log.debug(
            "analysis: ${model.name} opens on ${if (accelerated) "XNNPACK" else "the CPU"}: " +
                "headroom ${headroom shr 20} MB, capable $capable, memory exits $memoryExits, sent to CPU $sentToCpu",
        )
        return accelerated
    }

    override fun refused(model: Model, why: String) {
        log.warn("analysis: XNNPACK refused ${model.name}, which runs on the CPU from now on: $why")
        write(cpu(model.key.value), "")
        write(open(model.key.value), CPU)
    }

    override fun closed(model: Model) {
        if (model.name != R50) return
        open(model.key.value).delete()
        held(model.key.value).delete()
    }

    private fun memoryExits(key: String): Int {
        val held = read(held(key))?.split(' ')
        return if (held?.getOrNull(1) == "$version") held[0].toIntOrNull() ?: 0 else 0
    }

    private fun read(file: File): String? =
        try {
            file.takeIf { it.isFile }?.readText()
        } catch (e: IOException) {
            null
        }

    private fun write(file: File, text: String): Boolean =
        try {
            markers.mkdirs()
            file.writeText(text)
            true
        } catch (e: IOException) {
            log.warn("analysis: could not write ${file.name}: $e")
            false
        }

    private fun open(key: String) = File(markers, key + OPEN)

    private fun cpu(key: String) = File(markers, "$key.$CPU")

    private fun held(key: String) = File(markers, "$key.held")

    companion object {
        private const val R50 = "arcface-r50"
        private const val OPEN = ".open"
        private const val XNNPACK = "xnnpack"
        private const val CPU = "cpu"

        /** What XNNPACK adds to r50's session. */
        private const val XNNPACK_EXTRA = 230L shl 20

        /**
         * Memory exits in a row with r50 on the CPU that hold r50; a session that closes, or another app
         * version, clears them.
         */
        private const val HOLD = 2
    }
}
