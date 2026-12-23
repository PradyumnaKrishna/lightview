// SPDX-License-Identifier: GPL-3.0-or-later

enum Feature { people, photoSearch }

sealed class FeatureState {
  const FeatureState();
}

final class FeatureOff extends FeatureState {
  const FeatureOff();
}

final class FeatureDownloading extends FeatureState {
  const FeatureDownloading(this.done, this.total);
  final int done;
  final int total;

  double get fraction => total > 0 ? (done / total).clamp(0.0, 1.0) : 0;
}

final class FeatureOn extends FeatureState {
  const FeatureOn();
}

/// Its files changed on the phone; downloading again replaces them.
final class FeatureCantLoad extends FeatureState {
  const FeatureCantLoad();
}

enum DownloadFailure {
  noSpace,

  /// Nothing was installed.
  mismatch,

  unreachable,

  hostRefused,
}

typedef Licence = ({String name, String text});

/// [licences] are those of its model files, each once. [missingBytes] and [missingFiles] are the
/// optional add-on files, 0 while off. [left] and [total] count the pass under way.
typedef SmartFeature = ({
  Feature feature,
  FeatureState state,
  int downloadBytes,
  int installedBytes,
  int missingBytes,
  int missingFiles,
  int left,
  int total,
  bool firstPassDone,
  List<Licence> licences,
  DownloadFailure? lastFailure,
});

extension AnalysisProgress on SmartFeature {
  double? get firstPassFraction => !firstPassDone && total > 0 ? ((total - left) / total).clamp(0.0, 1.0) : null;
}
