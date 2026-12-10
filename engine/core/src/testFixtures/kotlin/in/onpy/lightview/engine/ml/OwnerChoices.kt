// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.user.DisplayName
import `in`.onpy.lightview.engine.user.FaceBox
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.PersonChoices

fun choiceFaces(): List<FaceKey> =
    (0 until 12).map { FaceKey(Fingerprint(it.toString(16).padStart(64, '0')), FaceBox(200, 200, 400, 460)) }

/** Uses the first ten of [faces]. */
fun PersonChoices.makeEveryChoice(faces: List<FaceKey>) {
    val asha = create(faces.slice(0..2), DisplayName.parse("Asha"))
    setCover(asha, faces[0])
    val ravi = create(faces.slice(3..4), DisplayName.parse("Ravi"))
    setHidden(ravi, true)
    decide(asha, listOf(faces[5]), confirmed = false)
    decide(ravi, listOf(faces[6]), confirmed = false)
    val cleo = create(faces.slice(7..8))
    merge(asha, listOf(cleo))
    ignore(faces[9], ignored = true)
}

internal data class ChoiceCheck(val found: Int, val broken: List<FaceKey> = emptyList())

/** A choice about a face not found yet waits, and is not counted. */
internal fun People.State.checkChoices(): ChoiceCheck {
    val found = mutableSetOf<Long>()
    val broken = mutableListOf<FaceKey>()
    for ((id, decided) in chosen.faces) {
        val person = chosen.resolve(id) ?: continue
        for ((key, decision) in decided) {
            val face = decisions.find(key) ?: continue
            found += face.id
            if ((byKey.getValue(face.key).who?.id == person) != decision.confirmed) broken += key
        }
    }
    for (key in chosen.ignored) {
        val box = key.box.edges
        if (placed.any {
                it.face.key.fingerprint == key.fingerprint &&
                    Faces.iou(it.face.key.box.edges, box) >= Faces.SAME_FACE
            }
        ) {
            broken += key
        }
    }
    return ChoiceCheck(found.size, broken)
}
