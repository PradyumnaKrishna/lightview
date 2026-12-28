// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.derived.db.DerivedQueries
import `in`.onpy.lightview.engine.smart.analysis.FaceLook

/** Closer looks at faces, by face. They go with their face, and when its photo is analysed again. */
internal class FaceLooks(private val q: DerivedQueries, private val lock: Any) {
    /** Null for a face the finder didn't see again. */
    fun all(): Map<Long, FaceLook?> =
        q.faceLooks(FaceLook.VERSION).executeAsList().associate {
            it.face_id to
                if (it.seen == 0L) {
                    null
                } else {
                    FaceLook(
                        eyes = it.eyes.toFloat(),
                        light = it.light.toFloat(),
                        sides = it.sides.toFloat(),
                        blown = it.blown.toFloat(),
                        grain = it.grain.toFloat(),
                        mouth = it.mouth.toFloat(),
                        nod = it.nod.toFloat(),
                        roll = it.roll.toFloat(),
                        off = it.off_centre.toFloat(),
                        beside = it.beside.toFloat(),
                    )
                }
        }

    /** Leaves out faces gone meanwhile. */
    fun keep(looks: Map<Long, FaceLook?>) =
        synchronized(lock) {
            q.transaction {
                looks.forEach { (face, look) ->
                    val l = look ?: NOTHING
                    q.putFaceLook(
                        version = FaceLook.VERSION,
                        seen = if (look == null) 0 else 1,
                        eyes = l.eyes.toDouble(),
                        light = l.light.toDouble(),
                        sides = l.sides.toDouble(),
                        blown = l.blown.toDouble(),
                        grain = l.grain.toDouble(),
                        mouth = l.mouth.toDouble(),
                        nod = l.nod.toDouble(),
                        roll = l.roll.toDouble(),
                        off = l.off.toDouble(),
                        beside = l.beside.toDouble(),
                        face = face,
                    )
                }
            }
        }

    private companion object {
        val NOTHING = FaceLook(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    }
}
