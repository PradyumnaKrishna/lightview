// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.ModelDownloads
import `in`.onpy.lightview.engine.ml.Analysis
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.PassId
import `in`.onpy.lightview.engine.ml.SmartFeatures
import `in`.onpy.lightview.host.analysis.AnalysisApi
import `in`.onpy.lightview.host.analysis.ComponentMessage
import `in`.onpy.lightview.host.analysis.DownloadFailureMessage
import `in`.onpy.lightview.host.analysis.FeatureMessage
import `in`.onpy.lightview.host.analysis.FeatureStateMessage
import `in`.onpy.lightview.host.analysis.FeaturesMessage
import `in`.onpy.lightview.host.analysis.FlutterError
import `in`.onpy.lightview.host.analysis.PigeonEventSink
import `in`.onpy.lightview.host.analysis.SmartFeaturesStreamHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Smart features over contract v2: each feature's state with
 * the licence consent given on this phone, pushed as they change, and the user's
 * download, cancel and remove.
 */
internal class AnalysisHost(private val scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    SmartFeaturesStreamHandler(),
    AnalysisApi {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<FeaturesMessage>) =
        streaming.start({
            val engine = engine()
            combine(
                engine.smartFeatures.features.features,
                engine.settingsChanges().map { it.licencesAccepted },
                engine.smartFeatures.left,
            ) { features, accepted, left ->
                FeaturesMessage(features.map { it.toMessage(it.component.id in accepted, left) })
            }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun acceptLicence(component: ComponentMessage) =
        io { engine().smartFeatures.acceptLicence(component.toEngine()) }

    // A fetch shows how it went in the stream (the feature on, or its last failure); a download
    // that never started has no place there, so the call fails with why.
    override suspend fun download(component: ComponentMessage) {
        val outcome = io { engine().smartFeatures.downloads.download(component.toEngine()) }
        when ((outcome as? ModelDownloads.Outcome.Ended)?.download) {
            SmartFeatures.Download.NeedsConsent -> throw FlutterError(
                "needsConsent",
                "The licence isn't accepted on this phone",
            )

            SmartFeatures.Download.Busy -> throw FlutterError("busy", "A download or removal is under way")

            else -> Unit
        }
    }

    // A synchronous call on the main thread, where the engine must not be opened.
    override fun cancelDownload(component: ComponentMessage) {
        scope.launch(Dispatchers.IO) { engine().smartFeatures.downloads.cancel(component.toEngine()) }
    }

    override suspend fun remove(component: ComponentMessage): Boolean =
        io { engine().smartFeatures.remove(component.toEngine()) }

    override suspend fun analyseAgain(component: ComponentMessage): Boolean =
        io { engine().smartFeatures.features.analyseAgain(component.toEngine()) }
}

// Translations only: Pigeon files can't share the engine's types.
private fun ComponentMessage.toEngine() =
    when (this) {
        ComponentMessage.PEOPLE -> Component.People
        ComponentMessage.PHOTO_SEARCH -> Component.PhotoSearch
    }

private fun Component.toMessage() =
    when (this) {
        Component.People -> ComponentMessage.PEOPLE
        Component.PhotoSearch -> ComponentMessage.PHOTO_SEARCH
    }

private fun SmartFeatures.Feature.toMessage(consented: Boolean, left: Map<PassId, Int>): FeatureMessage {
    val progress = Analysis.progress(left, kind)
    val (shown, done, reason) =
        when (val s = state) {
            SmartFeatures.State.Off -> Triple(FeatureStateMessage.OFF, 0L, null)
            is SmartFeatures.State.Downloading -> Triple(FeatureStateMessage.DOWNLOADING, s.progress.done, null)
            SmartFeatures.State.On -> Triple(FeatureStateMessage.ON, 0L, null)
            is SmartFeatures.State.Broken -> Triple(FeatureStateMessage.CANT_LOAD, 0L, s.reason)
        }
    return FeatureMessage(
        component = component.toMessage(),
        state = shown,
        downloadedBytes = done,
        downloadBytes = (state as? SmartFeatures.State.Downloading)?.progress?.total ?: downloadBytes,
        installedBytes = installedBytes,
        missingBytes = if (state == SmartFeatures.State.On) missing.sumOf { it.downloadBytes } else 0L,
        left =
            left
                .filterKeys { it.kind == kind }
                .values
                .sum()
                .toLong(),
        firstPassDone = PassId.entries.first { it.kind == kind } !in left,
        cantLoadReason = reason,
        licenceName = pack.licence.name,
        licenceText = pack.licence.text,
        needsConsent = pack.licence.needsConsent,
        consented = consented,
        lastFailure = lastFailure?.failure?.toMessage(),
    )
}

private fun ModelFetcher.Outcome.Failure.toMessage() =
    when (this) {
        is ModelFetcher.Outcome.NoSpace -> DownloadFailureMessage.NO_SPACE
        ModelFetcher.Outcome.HashMismatch -> DownloadFailureMessage.MISMATCH
        is ModelFetcher.Outcome.Unreachable -> DownloadFailureMessage.UNREACHABLE
        is ModelFetcher.Outcome.HostRefused -> DownloadFailureMessage.HOST_REFUSED
    }
