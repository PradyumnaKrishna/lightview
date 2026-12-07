// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.work.Placement

/** Whether a model opens on its [Model.accelerator]. */
interface Acceleration {
    fun threading(model: Model): Threading = Threading.Default

    /** Asked once as [model] opens. */
    fun accelerates(model: Model): Boolean

    /** The accelerated session failed: [model] runs without it for the rest of the session, or for good. */
    fun refused(model: Model, why: String)

    /** Wraps each call into an accelerator's native code, so a crash inside it is told from one elsewhere. */
    fun <T> inAccelerator(model: Model, call: () -> T): T = call()

    fun closed(model: Model)
}

data class Threading(val threads: Int, val spin: Spin) {
    /**
     * Measured on a mid-range phone: in a background job held to four little cores, [Off] was fastest and
     * cheapest (spinning without limit was 35–50 % slower); in front, [Short] kept spinning's speed for
     * 10–25 % less CPU, while [Off] was 40 % slower with det_500m.
     */
    enum class Spin {
        /** At most 1 ms, backing off: ONNX Runtime's best in its own benchmark. */
        Short,
        Off,
    }

    companion object {
        /** The big and middle cores: measured fastest on mid-range phones in front. */
        val Default = Threading(4, Spin.Short)

        fun at(placement: Placement) =
            Threading(
                placement.threads(Default.threads),
                if (placement.inFront) Spin.Short else Spin.Off,
            )
    }
}
