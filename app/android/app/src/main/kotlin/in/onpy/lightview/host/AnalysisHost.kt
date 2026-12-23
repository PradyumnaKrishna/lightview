// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.smart.ModelDownloads
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.host.analysis.AnalysisApi
import `in`.onpy.lightview.host.analysis.ComponentMessage
import `in`.onpy.lightview.host.analysis.DownloadFailureMessage
import `in`.onpy.lightview.host.analysis.FeatureMessage
import `in`.onpy.lightview.host.analysis.FeatureStateMessage
import `in`.onpy.lightview.host.analysis.FeaturesMessage
import `in`.onpy.lightview.host.analysis.FlutterError
import `in`.onpy.lightview.host.analysis.LicenceMessage
import `in`.onpy.lightview.host.analysis.PigeonEventSink
import `in`.onpy.lightview.host.analysis.SmartFeaturesStreamHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal class AnalysisHost(private val scope: CoroutineScope, private val engine: EngineCalls) :
    SmartFeaturesStreamHandler(),
    AnalysisApi {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<FeaturesMessage>) =
        streaming.start({
            engine {
                combine(smartFeatures.features.features, smartFeatures.counts) { features, counts ->
                    FeaturesMessage(features.map { it.toMessage(counts) })
                }
            }
        }, sink::success, sink::error)

    override fun onCancel(p0: Any?) = streaming.stop()

    // The stream shows how a download goes: one under way, the feature on or its last failure.
    // Only a failure the engine calls a bug is thrown.
    override suspend fun download(component: ComponentMessage) {
        val outcome = engine { smartFeatures.downloads.download(component.toEngine()) }
        if (outcome is ModelDownloads.Outcome.Failed) throw FlutterError("failed", "The download failed")
    }

    override fun cancelDownload(component: ComponentMessage) {
        scope.launch { engine { smartFeatures.downloads.cancel(component.toEngine()) } }
    }

    override suspend fun remove(component: ComponentMessage): Boolean =
        engine { smartFeatures.remove(component.toEngine()) }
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

private fun SmartFeatures.Feature.toMessage(counts: Map<PassId, PassCount>): FeatureMessage {
    val progress = Analysis.progress(counts, kind)
    val (shown, done) =
        when (val s = state) {
            SmartFeatures.State.Off -> FeatureStateMessage.OFF to 0L
            is SmartFeatures.State.Downloading -> FeatureStateMessage.DOWNLOADING to s.progress.done
            SmartFeatures.State.On -> FeatureStateMessage.ON to 0L
            is SmartFeatures.State.Broken -> FeatureStateMessage.CANT_LOAD to 0L
        }
    return FeatureMessage(
        component = component.toMessage(),
        state = shown,
        downloadedBytes = done,
        downloadBytes = (state as? SmartFeatures.State.Downloading)?.progress?.total ?: downloadBytes,
        installedBytes = installedBytes,
        missingBytes = if (state == SmartFeatures.State.On) missing.sumOf { it.downloadBytes } else 0L,
        missingFiles = if (state == SmartFeatures.State.On) missing.sumOf { it.models.size }.toLong() else 0L,
        left = progress.left.toLong(),
        total = progress.total.toLong(),
        firstPassDone = progress.firstPassDone,
        licences = packs.map { it.licence }.distinct().map { LicenceMessage(it.name, it.text) },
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
