// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

internal enum class Step { Decode, Input, Detect, Chips, Embed, Encode }

/**
 * What one pass did in one slice, as the single timing line [line] gives: photos done, failed
 * and kept; milliseconds per photo by step; how long each model took to open, or that they were
 * kept open from the slice before; why it stopped.
 */
internal class PassReport(private val pass: Pass, private val reused: Boolean) {
    /** Why a pass ended its part of the slice. */
    enum class Stop(val label: String) {
        Done("nothing left"),
        KeepGoing("asked to stop"),
        Memory("low memory"),
        Heat("hot"),
        Unloadable("a model won't load"),
        NothingKept("the store kept nothing"),
    }

    var done = 0
    var failed = 0
    var kept = 0
    var stop = Stop.Done
    private val nanos = LongArray(Step.entries.size)

    fun <T> time(step: Step, block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            nanos[step.ordinal] += System.nanoTime() - started
        }
    }

    fun line(ports: PassPorts): String {
        val photos = maxOf(done + failed, 1)
        val steps =
            Step.entries
                .filter { nanos[it.ordinal] > 0 }
                .joinToString(" ") { "${it.name.lowercase()} ${nanos[it.ordinal] / 1_000_000 / photos}" }
        val opened =
            ports
                .takeOpenMillis()
                .entries
                .joinToString(" ") { "${it.key} ${it.value}" }
                .ifEmpty { if (reused) "kept open" else "none" }
        return "pass ${pass.id.value} (rank ${pass.rank}): $done done, $failed failed, $kept kept; " +
            "ms per photo: $steps; open ms: $opened; stopped: ${stop.label}"
    }
}
