// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.diagnostics.Logger
import `in`.onpy.lightview.engine.work.Placement
import java.io.File
import java.io.IOException

/**
 * Decides whether a model with an [Model.accelerator] runs on it. Such models are held while memory
 * keeps ending the processes they ran in. Each of their sessions leaves a marker from open to close
 * saying how it runs (a GPU model's says GPU only during a GPU call), so the next process can tell
 * what the last one died with. Memory exits count for this app [version] only, so an update releases a hold; GPU refusals
 * count for this OS [build] only, as GPU drivers come with OS updates.
 */
class Device(
    private val markers: File,
    private val phone: PhoneLoad,
    private val version: Long,
    private val build: String,
    private val capable: () -> Boolean,
    private val log: Logger = Logger.None,
) : PhoneLoad by phone,
    Acceleration {
    @Volatile
    private var started = false

    enum class Exit { NativeCrash, Memory, Other }

    /**
     * How the last process ended: a native crash under XNNPACK or inside a GPU call, or a memory exit
     * under XNNPACK, sends the model to the CPU for good; any other memory exit with a session open
     * counts towards holding it. Until this runs, every such model is held and nothing is accelerated.
     */
    fun lastExit(exit: Exit) {
        val memory = exit == Exit.Memory
        markers.listFiles { file -> file.name.endsWith(OPEN) }?.forEach { open ->
            val key = open.name.removeSuffix(OPEN)
            val how = read(open)
            when {
                how == State.Xnnpack.text && (memory || exit == Exit.NativeCrash) -> write(cpu(key), build)
                how == State.Gpu.text && exit == Exit.NativeCrash -> write(cpu(key), build)
                memory -> write(held(key), Stamped(memoryExits(key) + 1, "$version").text)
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

    override fun holds(model: Model) = model.accelerator != null && (!started || memoryExits(model.key.value) >= HOLD)

    // Not before started: an early marker would overwrite the one the last process left.
    override fun accelerates(model: Model): Boolean =
        when {
            !started -> false
            model.accelerator == Accelerator.Gpu -> gpu(model)
            model.accelerator == Accelerator.Xnnpack -> xnnpack(model)
            else -> false
        }

    private fun gpu(model: Model): Boolean {
        val key = model.key.value
        val sentToCpu = read(cpu(key)) == build
        val gpu = write(open(key), State.Idle.text) && !sentToCpu
        log.debug("analysis: ${model.name} opens on ${if (gpu) "the GPU" else "the CPU"}: sent to CPU $sentToCpu")
        return gpu
    }

    private fun xnnpack(model: Model): Boolean {
        val key = model.key.value
        val headroom = phone.memory().headroomBytes
        val capable = capable()
        val memoryExits = memoryExits(key)
        val sentToCpu = cpu(key).exists()
        val xnnpack =
            capable &&
                headroom >= model.sessionBytes + XNNPACK_EXTRA + Analysis.MEMORY_MARGIN &&
                memoryExits == 0 &&
                !sentToCpu
        val accelerated = write(open(key), (if (xnnpack) State.Xnnpack else State.Cpu).text) && xnnpack
        log.debug(
            "analysis: ${model.name} opens on ${if (accelerated) "XNNPACK" else "the CPU"}: " +
                "headroom ${headroom shr 20} MB, capable $capable, memory exits $memoryExits, sent to CPU $sentToCpu",
        )
        return accelerated
    }

    override fun <T> inAccelerator(model: Model, call: () -> T): T {
        val open = open(model.key.value)
        write(open, State.Gpu.text)
        try {
            return call()
        } finally {
            write(open, State.Idle.text)
        }
    }

    /** The encoder's GPU goes for good at its [STRIKES]th refusal under this [build]; XNNPACK at its first. */
    override fun refused(model: Model, why: String) {
        val key = model.key.value
        if (model.accelerator == Accelerator.Gpu) {
            val count = Stamped.count(read(strikes(key)), build) + 1
            log.warn("analysis: the GPU refused ${model.name} ($count of $STRIKES): $why")
            if (count >= STRIKES) write(cpu(key), build) else write(strikes(key), Stamped(count, build).text)
            return
        }
        log.warn("analysis: XNNPACK refused ${model.name}, which runs on the CPU from now on: $why")
        write(cpu(key), build)
        write(open(key), State.Cpu.text)
    }

    override fun closed(model: Model) {
        if (model.accelerator == null) return
        open(model.key.value).delete()
        held(model.key.value).delete()
    }

    private fun memoryExits(key: String): Int = Stamped.count(read(held(key)), "$version")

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

    private fun cpu(key: String) = File(markers, "$key.${State.Cpu.text}")

    private fun held(key: String) = File(markers, "$key.held")

    private fun strikes(key: String) = File(markers, "$key.strikes")

    /** How a session runs, in its marker: the GPU state only during a GPU call. */
    private enum class State(val text: String) {
        Xnnpack("xnnpack"),
        Gpu("gpu"),
        Idle("idle"),
        Cpu("cpu"),
    }

    /** A count that holds only under [stamp]: an app version or an OS build. */
    private class Stamped(val count: Int, val stamp: String) {
        val text get() = "$count $stamp"

        companion object {
            fun count(text: String?, stamp: String): Int {
                val parts = text?.split(' ', limit = 2) ?: return 0
                return if (parts.getOrNull(1) == stamp) parts[0].toIntOrNull() ?: 0 else 0
            }
        }
    }

    companion object {
        private const val OPEN = ".open"

        /** What XNNPACK adds to r50's session. */
        private const val XNNPACK_EXTRA = 230L shl 20

        /**
         * Memory exits in a row with a session open that hold its model; a session that closes, or another
         * app version, clears them.
         */
        private const val HOLD = 2

        /** GPU refusals (a failed compile, a failed run, values that aren't numbers) that end its use. */
        private const val STRIKES = 3
    }
}
