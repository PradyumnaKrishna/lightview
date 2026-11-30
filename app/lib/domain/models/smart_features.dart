// SPDX-License-Identifier: GPL-3.0-or-later

enum Feature { people, photoSearch }

/// What a feature is on this phone now.
sealed class FeatureState {
  const FeatureState();
}

/// Not on this phone: nothing downloaded.
final class FeatureOff extends FeatureState {
  const FeatureOff();
}

/// Its models are downloading: [done] of [total] bytes.
final class FeatureDownloading extends FeatureState {
  const FeatureDownloading(this.done, this.total);
  final int done;
  final int total;

  /// How far it is, 0–1.
  double get fraction => total > 0 ? (done / total).clamp(0.0, 1.0) : 0;
}

final class FeatureOn extends FeatureState {
  const FeatureOn();
}

/// Installed, but its files changed on the phone ([reason]); downloading again replaces them.
final class FeatureCantLoad extends FeatureState {
  const FeatureCantLoad(this.reason);
  final String reason;
}

/// Why a download failed.
enum DownloadFailure {
  /// Not enough space for the download.
  noSpace,

  /// Nothing was installed.
  mismatch,

  /// The host didn't answer, or answered with an error.
  unreachable,

  hostRefused,
}

/// How accurately People finds and tells faces apart on this phone.
enum PeopleMode { standard, mostAccurate }

/// People's mode on its way to [to].
sealed class ModeChange {
  const ModeChange(this.to);
  final PeopleMode to;
}

/// Fetching what [to] needs: [done] of [total] bytes. It is committed once every file is in.
final class ModeDownloading extends ModeChange {
  const ModeDownloading(super.to, this.done, this.total);
  final int done;
  final int total;

  /// How far it is, 0–1.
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

/// One feature: its state, what it downloads (every file it needs) and takes on the phone,
/// its licence, and whether the user accepted that licence on this phone. [missingBytes] is
/// what the add-on files it works without take to download, while it is on, 0 otherwise, and
/// [missingFiles] how many they are.
/// [left] is the photos left of the pass its analysis is on (the first alone while it runs,
/// then the deeper ones) and [total] what that pass covers, done and left; [firstPassDone] says
/// its first pass has nothing left, only deeper ones. [lastFailure] is the last download's,
/// until the next one starts.
///
/// People only: [mode] is the committed one (null for other features); [offered] whether Most
/// accurate is offered on this phone; [accurateBytes] what Most accurate's own files download,
/// and [accurateInstalledBytes] what those installed take on the phone (0 when none are);
/// [accurateSeconds] the engine's estimate of its first full run on this library, as busy
/// seconds (0 when unknown); [modeChange] a change under way or the last one that failed.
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
  String licenceName,
  String licenceText,
  bool needsConsent,
  bool consented,
  DownloadFailure? lastFailure,
  PeopleMode? mode,
  bool offered,
  int accurateBytes,
  int accurateInstalledBytes,
  int accurateSeconds,
  ModeChange? modeChange,
});

extension AnalysisProgress on SmartFeature {
  double? get firstPassFraction => !firstPassDone && total > 0 ? ((total - left) / total).clamp(0.0, 1.0) : null;
}
