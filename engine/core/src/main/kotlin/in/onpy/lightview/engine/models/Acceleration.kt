// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

/** Whether a model opens on its [Model.accelerator]. */
interface Acceleration {
    /** Asked once as [model] opens. */
    fun accelerates(model: Model): Boolean

    /** The accelerated session failed: [model] runs without it for the rest of the session, or for good. */
    fun refused(model: Model, why: String)

    /** Wraps each call into an accelerator's native code, so a crash inside it is told from one elsewhere. */
    fun <T> inAccelerator(model: Model, call: () -> T): T = call()

    fun closed(model: Model)
}

/**
 * Every model session's threads, never spinning, whether the app is open or not, so analysis keeps one
 * gentle pace and no session reopens as the app comes and goes. Two fit the smallest background cpuset
 * and leave most of an eight-core phone to the UI; with spinning off, an idle pool costs nothing.
 */
const val SESSION_THREADS = 2
