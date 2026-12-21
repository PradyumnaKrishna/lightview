// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.models.ModelRuntimes
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import java.io.File

/** @property jobs where a model download runs: a job of the platform's, so it outlives the app. */
class SmartPorts(
    val runtimes: ModelRuntimes,
    val pixels: PixelDecoder,
    val phoneLoad: PhoneLoad,
    val phoneOriginals: PhoneOriginals,
    val faceImages: FaceImages,
    val capable: Capable,
    val jobs: ModelJobs,
)

/** Faces cut from their photos, kept as files the app shows. */
interface FaceImages {
    /** The crop already made from the kept preview, or from the phone's photo when none is kept. */
    fun cached(face: FaceKey, contentKey: String): File?

    /**
     * Cut from the kept preview, or from the phone's own photo [phoneId] when there is none.
     * Null when the photo is neither kept nor readable on the phone.
     */
    fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File?

    /** Keeps the newest crop of each face among [faces] and drops the rest. */
    fun prune(faces: Collection<String>)
}

/** Whether the phone has enough memory for the smart features. */
fun interface Capable {
    fun capable(): Boolean
}
