// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.smart.ModelDownloads
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.PassCount
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.host.analysis.AnalysisApi
import `in`.onpy.lightview.host.analysis.ComponentMessage
import `in`.onpy.lightview.host.analysis.DownloadFailureMessage
import `in`.onpy.lightview.host.analysis.FeatureMessage
import `in`.onpy.lightview.host.analysis.FeatureStateMessage
import `in`.onpy.lightview.host.analysis.FeaturesMessage
import `in`.onpy.lightview.host.analysis.FlutterError
import `in`.onpy.lightview.host.analysis.LicenceMessage
import `in`.onpy.lightview.host.analysis.ModeChangeMessage
import `in`.onpy.lightview.host.analysis.ModeOutcomeMessage
import `in`.onpy.lightview.host.analysis.PeopleModeMessage
import `in`.onpy.lightview.host.analysis.PigeonEventSink
import `in`.onpy.lightview.host.analysis.SmartFeaturesStreamHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class AnalysisHost(private val scope: CoroutineScope, private val engine: EngineCalls) :
    SmartFeaturesStreamHandler(),
    AnalysisApi {
    private val streaming = Streaming(scope)

    override fun onListen(p0: Any?, sink: PigeonEventSink<FeaturesMessage>) =
        streaming.start({
            engine {
                combine(
                    smartFeatures.features.features,
                    settings.flow.map { it.smart.licencesAccepted },
                    smartFeatures.counts,
                ) { features, accepted, counts ->
                    val accurateSeconds = if (features.any { it.offered }) smartFeatures.accurateSeconds(counts) else 0
                    FeaturesMessage(features.map { it.toMessage(it.component.id in accepted, counts, accurateSeconds) })
                }
            }
        }, sink::success, sink::error)

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun acceptLicence(component: ComponentMessage) =
        engine { smartFeatures.acceptLicence(component.toEngine()) }

    // A fetch shows how it went in the stream (the feature on, or its last failure); a download
    // that never started has no place there, so the call fails with why.
    override suspend fun download(component: ComponentMessage) {
        val outcome = engine { smartFeatures.downloads.download(component.toEngine()) }
        when ((outcome as? ModelDownloads.Outcome.Ended)?.value) {
            SmartFeatures.Download.NeedsConsent -> throw FlutterError(
                "needsConsent",
                "The licence isn't accepted on this phone",
            )

            SmartFeatures.Download.Busy -> throw FlutterError("busy", "A download or removal is under way")

            else -> if (outcome is ModelDownloads.Outcome.Failed) throw FlutterError("failed", "The download failed")
        }
    }

    override fun cancelDownload(component: ComponentMessage) {
        scope.launch { engine { smartFeatures.downloads.cancel(component.toEngine()) } }
    }

    override suspend fun remove(component: ComponentMessage): Boolean =
        engine { smartFeatures.remove(component.toEngine()) }

    override suspend fun setMode(mode: PeopleModeMessage): ModeOutcomeMessage =
        when (val outcome = engine { smartFeatures.downloads.setMode(mode.toEngine()) }) {
            ModelDownloads.Outcome.Cancelled -> {
                ModeOutcomeMessage.CANCELLED
            }

            is ModelDownloads.Outcome.Failed -> {
                ModeOutcomeMessage.FAILED
            }

            is ModelDownloads.Outcome.Ended -> {
                when (outcome.value) {
                    SmartFeatures.ModeChange.Done -> ModeOutcomeMessage.DONE
                    SmartFeatures.ModeChange.NeedsConsent -> ModeOutcomeMessage.NEEDS_CONSENT
                    SmartFeatures.ModeChange.Busy -> ModeOutcomeMessage.BUSY
                    SmartFeatures.ModeChange.NotOffered -> ModeOutcomeMessage.NOT_OFFERED
                    SmartFeatures.ModeChange.NotOn -> ModeOutcomeMessage.NOT_ON
                    is SmartFeatures.ModeChange.Failed -> ModeOutcomeMessage.FAILED
                }
            }
        }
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

private fun PeopleModeMessage.toEngine() =
    when (this) {
        PeopleModeMessage.STANDARD -> PeopleMode.Standard
        PeopleModeMessage.MOST_ACCURATE -> PeopleMode.MostAccurate
    }

private fun PeopleMode.toMessage() =
    when (this) {
        PeopleMode.Standard -> PeopleModeMessage.STANDARD
        PeopleMode.MostAccurate -> PeopleModeMessage.MOST_ACCURATE
    }

private fun SmartFeatures.Changing.toMessage() =
    when (this) {
        is SmartFeatures.Changing.Downloading -> {
            ModeChangeMessage(to.toMessage(), downloadedBytes = progress.done, downloadBytes = progress.total)
        }

        is SmartFeatures.Changing.Switching -> {
            ModeChangeMessage(
                to.toMessage(),
                facesLeft = facesLeft.toLong(),
                faces = faces.toLong(),
                updating = updating,
            )
        }

        is SmartFeatures.Changing.Failed -> {
            ModeChangeMessage(to.toMessage(), failure = failure.toMessage())
        }
    }

private fun SmartFeatures.Feature.toMessage(
    consented: Boolean,
    counts: Map<PassId, PassCount>,
    accurateSeconds: Long,
): FeatureMessage {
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
        needsConsent = packs.any { it.licence.needsConsent },
        consented = consented,
        lastFailure = lastFailure?.failure?.toMessage(),
        mode = mode?.toMessage(),
        offered = offered,
        accurateBytes = accurateBytes,
        accurateSeconds = if (offered) accurateSeconds else 0,
        modeChange = modeChange?.toMessage(),
    )
}

private fun ModelFetcher.Outcome.Failure.toMessage() =
    when (this) {
        is ModelFetcher.Outcome.NoSpace -> DownloadFailureMessage.NO_SPACE
        ModelFetcher.Outcome.HashMismatch -> DownloadFailureMessage.MISMATCH
        is ModelFetcher.Outcome.Unreachable -> DownloadFailureMessage.UNREACHABLE
        is ModelFetcher.Outcome.HostRefused -> DownloadFailureMessage.HOST_REFUSED
    }
