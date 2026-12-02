// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

/** How long each named step of one piece of work took, in order, as one timing line ([toString]). */
class Laps {
    private val steps = StringBuilder()

    fun <T> lap(step: String, block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            if (steps.isNotEmpty()) steps.append(' ')
            steps.append(step).append(' ').append((System.nanoTime() - started) / 1_000_000)
        }
    }

    override fun toString() = steps.toString()
}
