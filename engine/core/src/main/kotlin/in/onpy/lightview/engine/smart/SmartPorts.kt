// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.models.ModelJobs
import `in`.onpy.lightview.engine.models.ModelRuntimes
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad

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
