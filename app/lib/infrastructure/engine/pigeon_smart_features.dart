// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import 'clients.dart';
import 'pigeon/analysis.g.dart' as pigeon;

class PigeonSmartFeatures implements SmartFeaturesClient {
  PigeonSmartFeatures([pigeon.AnalysisApi? api]) : _api = api ?? pigeon.AnalysisApi();

  final pigeon.AnalysisApi _api;

  @override
  Stream<List<SmartFeature>> features() => pigeon.smartFeatures().map((m) => [for (final f in m.features) _feature(f)]);

  @override
  Future<void> acceptLicence(Feature feature) => _api.acceptLicence(_component(feature));

  @override
  Future<void> download(Feature feature) => _api.download(_component(feature));

  @override
  Future<void> cancelDownload(Feature feature) => _api.cancelDownload(_component(feature));

  @override
  Future<ModeOutcome> setMode(PeopleMode mode) async => switch (await _api.setMode(_mode(mode))) {
    pigeon.ModeOutcomeMessage.done => ModeOutcome.done,
    pigeon.ModeOutcomeMessage.needsConsent => ModeOutcome.needsConsent,
    pigeon.ModeOutcomeMessage.busy => ModeOutcome.busy,
    pigeon.ModeOutcomeMessage.notOffered => ModeOutcome.notOffered,
    pigeon.ModeOutcomeMessage.notOn => ModeOutcome.notOn,
    pigeon.ModeOutcomeMessage.failed => ModeOutcome.failed,
    pigeon.ModeOutcomeMessage.cancelled => ModeOutcome.cancelled,
  };

  @override
  Future<bool> remove(Feature feature) => _api.remove(_component(feature));
}

pigeon.ComponentMessage _component(Feature f) => switch (f) {
  Feature.people => pigeon.ComponentMessage.people,
  Feature.photoSearch => pigeon.ComponentMessage.photoSearch,
};

pigeon.PeopleModeMessage _mode(PeopleMode m) => switch (m) {
  PeopleMode.standard => pigeon.PeopleModeMessage.standard,
  PeopleMode.mostAccurate => pigeon.PeopleModeMessage.mostAccurate,
};

PeopleMode _peopleMode(pigeon.PeopleModeMessage m) => switch (m) {
  pigeon.PeopleModeMessage.standard => PeopleMode.standard,
  pigeon.PeopleModeMessage.mostAccurate => PeopleMode.mostAccurate,
};

// Downloading, else switching, else failed: the host sets the fields of the one it is.
ModeChange _modeChange(pigeon.ModeChangeMessage m) {
  final to = _peopleMode(m.to);
  if (m.downloadBytes case final total?) return ModeDownloading(to, m.downloadedBytes ?? 0, total);
  if (m.facesLeft case final left?) return ModeSwitching(to, left, m.faces ?? left, updating: m.updating ?? false);
  return ModeFailed(to, _failure(m.failure!));
}

SmartFeature _feature(pigeon.FeatureMessage m) => (
  feature: switch (m.component) {
    pigeon.ComponentMessage.people => Feature.people,
    pigeon.ComponentMessage.photoSearch => Feature.photoSearch,
  },
  state: switch (m.state) {
    pigeon.FeatureStateMessage.off => const FeatureOff(),
    pigeon.FeatureStateMessage.downloading => FeatureDownloading(m.downloadedBytes, m.downloadBytes),
    pigeon.FeatureStateMessage.on => const FeatureOn(),
    pigeon.FeatureStateMessage.cantLoad => const FeatureCantLoad(),
  },
  downloadBytes: m.downloadBytes,
  installedBytes: m.installedBytes,
  missingBytes: m.missingBytes,
  missingFiles: m.missingFiles,
  left: m.left,
  total: m.total,
  firstPassDone: m.firstPassDone,
  licences: [for (final l in m.licences) (name: l.name, text: l.text)],
  needsConsent: m.needsConsent,
  consented: m.consented,
  lastFailure: switch (m.lastFailure) {
    final f? => _failure(f),
    null => null,
  },
  mode: switch (m.mode) {
    final mode? => _peopleMode(mode),
    null => null,
  },
  offered: m.offered,
  accurateBytes: m.accurateBytes,
  accurateSeconds: m.accurateSeconds,
  modeChange: switch (m.modeChange) {
    final change? => _modeChange(change),
    null => null,
  },
);

DownloadFailure _failure(pigeon.DownloadFailureMessage m) => switch (m) {
  pigeon.DownloadFailureMessage.noSpace => DownloadFailure.noSpace,
  pigeon.DownloadFailureMessage.mismatch => DownloadFailure.mismatch,
  pigeon.DownloadFailureMessage.unreachable => DownloadFailure.unreachable,
  pigeon.DownloadFailureMessage.hostRefused => DownloadFailure.hostRefused,
};
