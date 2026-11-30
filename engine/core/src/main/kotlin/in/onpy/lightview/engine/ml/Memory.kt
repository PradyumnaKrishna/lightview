// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

/**
 * [headroomBytes] is available memory above the level where Android starts killing (`availMem −
 * threshold`), not free memory, which is low on any busy phone.
 */
data class Memory(val low: Boolean, val headroomBytes: Long)

interface PhoneLoad {
    fun memory(): Memory

    /** Whether the phone is hot enough that heavy work should stop (thermal status severe or worse). */
    fun hot(): Boolean

    fun holds(model: Model): Boolean = false

    companion object {
        val Idle =
            object : PhoneLoad {
                override fun memory() = Memory(low = false, headroomBytes = Long.MAX_VALUE)

                override fun hot() = false
            }
    }
}
