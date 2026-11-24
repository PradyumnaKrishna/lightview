// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.ModelFetcher
import `in`.onpy.lightview.engine.ml.SmartFeatures
import `in`.onpy.lightview.host.analysis.AnalysisApi
import `in`.onpy.lightview.host.analysis.ComponentMessage
import `in`.onpy.lightview.host.analysis.DownloadFailureMessage
import `in`.onpy.lightview.host.analysis.FeatureMessage
import `in`.onpy.lightview.host.analysis.FeatureStateMessage
import `in`.onpy.lightview.host.analysis.FeaturesMessage
import `in`.onpy.lightview.host.analysis.PigeonEventSink
import `in`.onpy.lightview.host.analysis.SmartFeaturesStreamHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Smart features over contract v2: each feature's state with
 * the licence consent given on this phone, pushed as they change, and the user's
 * download, cancel and remove.
 */
internal class AnalysisHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    SmartFeaturesStreamHandler(),
    AnalysisApi {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<FeaturesMessage>) =
        streaming.start({
            val engine = engine()
            combine(
                engine.smartFeatures.features,
                engine.settingsChanges().map { it.licencesAccepted },
            ) { features, accepted ->
                FeaturesMessage(features.map { it.toMessage(it.component.id in accepted) })
            }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun acceptLicence(component: ComponentMessage) = engine().acceptLicence(component.toEngine())

    // How it went shows in the stream: the feature on, or its last failure.
    override suspend fun download(component: ComponentMessage) {
        engine().modelDownloads.download(component.toEngine())
    }

    override fun cancelDownload(component: ComponentMessage) = engine().modelDownloads.cancel(component.toEngine())

    override suspend fun remove(component: ComponentMessage): Boolean = engine().removeModel(component.toEngine())

    override suspend fun analyseAgain(component: ComponentMessage): Boolean =
        io { engine().smartFeatures.analyseAgain(component.toEngine()) }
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

private fun SmartFeatures.Feature.toMessage(consented: Boolean): FeatureMessage {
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
        downloadBytes = pack.downloadBytes,
        installedBytes = pack.installedBytes,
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
