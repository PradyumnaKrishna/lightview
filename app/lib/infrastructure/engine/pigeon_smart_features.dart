// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import 'clients.dart';
import 'pigeon/analysis.g.dart' as pigeon;

/// Smart features over contract v2: the only code that imports the analysis Pigeon file.
class PigeonSmartFeatures implements SmartFeaturesClient {
  /// [api] is the generated one.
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
  Future<bool> remove(Feature feature) => _api.remove(_component(feature));

  @override
  Future<bool> analyseAgain(Feature feature) => _api.analyseAgain(_component(feature));
}

pigeon.ComponentMessage _component(Feature f) => switch (f) {
  Feature.people => pigeon.ComponentMessage.people,
  Feature.photoSearch => pigeon.ComponentMessage.photoSearch,
};

SmartFeature _feature(pigeon.FeatureMessage m) => (
  feature: switch (m.component) {
    pigeon.ComponentMessage.people => Feature.people,
    pigeon.ComponentMessage.photoSearch => Feature.photoSearch,
  },
  state: switch (m.state) {
    pigeon.FeatureStateMessage.off => const FeatureOff(),
    pigeon.FeatureStateMessage.downloading => FeatureDownloading(m.downloadedBytes, m.downloadBytes),
    pigeon.FeatureStateMessage.on => const FeatureOn(),
    // The host sends a reason with every feature that can't load.
    pigeon.FeatureStateMessage.cantLoad => FeatureCantLoad(m.cantLoadReason!),
  },
  downloadBytes: m.downloadBytes,
  installedBytes: m.installedBytes,
  missingBytes: m.missingBytes,
  left: m.left,
  firstPassDone: m.firstPassDone,
  licenceName: m.licenceName,
  licenceText: m.licenceText,
  needsConsent: m.needsConsent,
  consented: m.consented,
  lastFailure: switch (m.lastFailure) {
    final f? => _failure(f),
    null => null,
  },
);

DownloadFailure _failure(pigeon.DownloadFailureMessage m) => switch (m) {
  pigeon.DownloadFailureMessage.noSpace => DownloadFailure.noSpace,
  pigeon.DownloadFailureMessage.mismatch => DownloadFailure.mismatch,
  pigeon.DownloadFailureMessage.unreachable => DownloadFailure.unreachable,
  pigeon.DownloadFailureMessage.hostRefused => DownloadFailure.hostRefused,
};
