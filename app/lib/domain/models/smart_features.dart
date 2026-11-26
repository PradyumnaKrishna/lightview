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

/// One feature: its state, what it downloads (every file it needs) and takes on the phone,
/// its licence, and whether the user accepted that licence on this phone. [missingBytes] is
/// what an add-on file it works without takes to download, while it is on; 0 otherwise.
/// [left] is the photos left over every pass of its analysis, and [firstPassDone] that its
/// first pass has nothing left, only deeper ones. [lastFailure] is the last download's, until
/// the next one starts.
typedef SmartFeature = ({
  Feature feature,
  FeatureState state,
  int downloadBytes,
  int installedBytes,
  int missingBytes,
  int left,
  bool firstPassDone,
  String licenceName,
  String licenceText,
  bool needsConsent,
  bool consented,
  DownloadFailure? lastFailure,
});
