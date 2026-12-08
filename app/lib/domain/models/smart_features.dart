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

enum PeopleMode { standard, mostAccurate }

sealed class ModeChange {
  const ModeChange(this.to);
  final PeopleMode to;
}

/// The mode is committed once every file is in.
final class ModeDownloading extends ModeChange {
  const ModeDownloading(super.to, this.done, this.total);
  final int done;
  final int total;

  double get fraction => total > 0 ? (done / total).clamp(0.0, 1.0) : 0;
}

/// The counts grow while new photos arrive. [updating]: only [to]'s model file changes, not the mode.
final class ModeSwitching extends ModeChange {
  const ModeSwitching(super.to, this.facesLeft, this.faces, {this.updating = false});
  final int facesLeft;
  final int faces;
  final bool updating;
}

/// Stays until the next change or the app restarts.
final class ModeFailed extends ModeChange {
  const ModeFailed(super.to, this.failure);
  final DownloadFailure failure;
}

enum ModeOutcome { done, needsConsent, busy, notOffered, notOn, failed, cancelled }

typedef Licence = ({String name, String text});

/// [licences] are those of its model files, each once. [missingBytes] and [missingFiles] are the
/// optional add-on files, 0 while off. [left] and [total] count the pass under way;
/// [accurateSeconds] is 0 when unknown.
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
  bool needsConsent,
  bool consented,
  DownloadFailure? lastFailure,
  PeopleMode? mode,
  bool offered,
  int accurateBytes,
  int accurateSeconds,
  ModeChange? modeChange,
});

extension AnalysisProgress on SmartFeature {
  double? get firstPassFraction => !firstPassDone && total > 0 ? ((total - left) / total).clamp(0.0, 1.0) : null;
}
