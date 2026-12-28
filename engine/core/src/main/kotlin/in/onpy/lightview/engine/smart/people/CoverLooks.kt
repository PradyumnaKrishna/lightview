// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.FaceDetector
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.iou
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.FaceLook
import `in`.onpy.lightview.engine.smart.analysis.Faces
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.PhotoPixels
import `in`.onpy.lightview.engine.smart.analysis.edges
import `in`.onpy.lightview.engine.smart.derived.FaceLooks

/**
 * Looks closer at the faces that may become covers: finds them again in their photo with People's own finder and
 * measures them ([FaceLook]). Reads kept previews and the phone's own photos, never downloads. A phone hot or short of
 * memory is left alone. Blocks; not for two threads at once.
 */
internal class CoverLooks(
    private val looks: FaceLooks,
    private val plans: AnalysisPlans,
    private val models: Models,
    private val runtime: ModelRuntime,
    private val pixels: PhotoPixels,
    private val phone: PhoneLoad,
) {
    /** Photos that couldn't be read now: tried again by the next process. */
    private val unread = HashSet<String>()

    /** Looks at the first of [faces] while [goOn]. @return whether any was, so there may be more to do. */
    fun look(faces: List<People.Face>, goOn: () -> Boolean): Boolean {
        val photos =
            faces
                .filter { it.content !in unread }
                .groupBy { it.content }
                .entries
                .take(PHOTOS)
        val model =
            plans
                .plan(Component.People)
                .passes
                .filterIsInstance<Pass.Find>()
                .first()
                .finder
        if (photos.isEmpty() || strained(model)) return false
        val finder = open(model) ?: return false
        val found = HashMap<Long, FaceLook?>()
        finder.use {
            for ((content, theirs) in photos) {
                if (!goOn() || strained(null)) break
                when (val photo = pixels.decode(content, FaceLook.SIDE)) {
                    is PhotoPixels.Photo.Decoded -> found += looksAt(photo.pixels, theirs, finder) ?: break
                    PhotoPixels.Photo.Unreadable -> theirs.forEach { found[it.id] = null }
                    PhotoPixels.Photo.Missing, PhotoPixels.Photo.Unavailable -> unread += content
                }
            }
        }
        looks.keep(found)
        return found.isNotEmpty()
    }

    /** Null when the finder won't run. */
    private fun looksAt(photo: Pixels, theirs: List<People.Face>, finder: FaceDetector): Map<Long, FaceLook?>? {
        val seen =
            when (val done = finder.detect(photo.scaledTo(finder.model.image.width))) {
                is Inferred.Done -> done.value.faces
                is Inferred.InputRejected -> emptyList()
                is Inferred.ModelBroken -> return null
            }
        return theirs.associate { face ->
            val box = face.key.box.edges
            val at = seen.indices.maxByOrNull { iou(box, seen[it].thousandths) }
            face.id to
                at?.takeIf { iou(box, seen[it].thousandths) >= Faces.SAME_FACE }?.let { FaceLook.of(photo, seen, it) }
        }
    }

    private fun open(model: Model): FaceDetector? {
        val installed = models.state(plans.catalog.packOf(model)) as? Models.State.On ?: return null
        return (runtime.faceDetector(model, installed.files.getValue(model.role)) as? Inferred.Done)?.value
    }

    /** [toOpen] is still to take its memory. */
    private fun strained(toOpen: Model?): Boolean {
        val memory = phone.memory()
        return memory.low || memory.headroomBytes < Analysis.MEMORY_MARGIN + (toOpen?.sessionBytes ?: 0) || phone.hot()
    }

    private val DetectedFace.thousandths
        get() = floatArrayOf(left, top, right, bottom).also { for (i in it.indices) it[i] *= FaceBox.SCALE }

    private companion object {
        /** A few seconds' work, after which covers are chosen again. */
        const val PHOTOS = 24
    }
}
