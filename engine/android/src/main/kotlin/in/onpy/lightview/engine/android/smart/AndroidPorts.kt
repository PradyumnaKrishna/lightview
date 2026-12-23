// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.content.Context
import android.os.Build
import `in`.onpy.lightview.engine.android.phone.AndroidPhoneLoad
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.android.phone.Upright
import `in`.onpy.lightview.engine.android.phone.capable
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.ml.litert.LiteRtRuntime
import `in`.onpy.lightview.engine.ml.onnx.OnnxRuntime
import `in`.onpy.lightview.engine.models.ModelRuntimes
import `in`.onpy.lightview.engine.smart.ModelJobs
import `in`.onpy.lightview.engine.smart.SmartPorts
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import java.io.File

/** What instrumented tests put in place of the phone's own smart-feature ports; null keeps the phone's. */
internal class SmartOverrides(
    val runtimes: ModelRuntimes? = null,
    val load: PhoneLoad? = null,
    val jobs: ModelJobs? = null,
)

internal fun androidSmart(
    context: Context,
    phoneMedia: PhoneMediaStore,
    files: LocalFiles,
    schedule: Schedule,
    overrides: SmartOverrides,
): SmartPorts {
    val enough = lazy { capable(context) }
    return SmartPorts(
        runtimes =
            overrides.runtimes
                ?: ModelRuntimes {
                    OnnxRuntime() +
                        LiteRtRuntime(
                            acceleration = it,
                            gpuCacheDir = File(context.codeCacheDir, "litert-gpu"),
                            cacheKeySalt = Build.FINGERPRINT,
                        )
                },
        pixels = AndroidPixels,
        phoneLoad = overrides.load ?: AndroidPhoneLoad(context),
        phoneOriginals = phoneMedia.originals,
        faceImages =
            FaceCrops(File(context.cacheDir, "faces"), files.previews) { id, side ->
                (phoneMedia.upright(id, side) as? Upright.Decoded)?.bitmap
            },
        capable = { enough.value },
        jobs = overrides.jobs ?: ModelJobs(schedule::modelDownloads),
    )
}
