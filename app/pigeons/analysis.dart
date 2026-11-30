// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: smart features. Regenerate: dart run pigeon --input pigeons/analysis.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/analysis.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/analysis/Analysis.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.analysis'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum ComponentMessage { people, photoSearch }

enum FeatureStateMessage { off, downloading, on, cantLoad }

/// [mismatch]: not the pinned file, or missing from the zip; [hostRefused]: a redirect to an unpinned host.
enum DownloadFailureMessage { noSpace, mismatch, unreachable, hostRefused }

enum PeopleModeMessage { standard, mostAccurate }

/// [failed]: the cause is in [ModeChangeMessage.failure].
enum ModeOutcomeMessage { done, needsConsent, busy, notOffered, notOn, failed, cancelled }

/// Byte counts while downloading, face counts while switching (they grow as new photos arrive).
/// [updating] when People regroups with an older file of [to]'s own model rather than the other mode's.
class ModeChangeMessage {
  ModeChangeMessage({required this.to});
  PeopleModeMessage to;
  int? downloadedBytes;
  int? downloadBytes;
  int? facesLeft;
  int? faces;
  bool? updating;
  DownloadFailureMessage? failure;
}

/// One smart feature on this phone: its state ([downloadedBytes] of [downloadBytes] while
/// downloading, [cantLoadReason] while it can't load), what it takes (every file it needs, one
/// download), its licence, and whether the user accepted that licence here. [missingBytes]: what
/// the add-on files still to fetch take while the feature is on and works without them, else 0, and
/// [missingFiles] how many they are; downloading again fetches them alone. [left]: photos left of
/// the pass its analysis is on (the first alone while it runs, then the deeper ones), [total]: what
/// that pass covers, done and left, and [firstPassDone]: its first pass has nothing left, only
/// deeper ones. [lastFailure]: the last download's, until the next one starts. People only: [mode],
/// the committed one; [offered], whether Most accurate is offered on this phone; [accurateBytes],
/// what Most accurate's own files download, and [accurateInstalledBytes], what those installed take
/// on disk (going back to Standard removes them); [accurateSeconds], its first full run on this
/// library as busy seconds, an estimate (0 where it isn't offered); [modeChange], a change under
/// way or the last one that failed.
class FeatureMessage {
  FeatureMessage({
    required this.component,
    required this.state,
    required this.downloadedBytes,
    required this.downloadBytes,
    required this.installedBytes,
    required this.missingBytes,
    required this.missingFiles,
    required this.left,
    required this.total,
    required this.firstPassDone,
    required this.licenceName,
    required this.licenceText,
    required this.needsConsent,
    required this.consented,
    required this.offered,
    required this.accurateBytes,
    required this.accurateInstalledBytes,
    required this.accurateSeconds,
  });
  ComponentMessage component;
  FeatureStateMessage state;
  int downloadedBytes;
  int downloadBytes;
  int installedBytes;
  int missingBytes;
  int missingFiles;
  int left;
  int total;
  bool firstPassDone;
  String? cantLoadReason;
  String licenceName;
  String licenceText;
  bool needsConsent;
  bool consented;
  DownloadFailureMessage? lastFailure;
  PeopleModeMessage? mode;
  bool offered;
  int accurateBytes;
  int accurateInstalledBytes;
  int accurateSeconds;
  ModeChangeMessage? modeChange;
}

class FeaturesMessage {
  FeaturesMessage({required this.features});
  List<FeatureMessage> features;
}

@EventChannelApi()
abstract class AnalysisEvents {
  FeaturesMessage smartFeatures();
}

@HostApi()
abstract class AnalysisApi {
  @async
  void acceptLicence(ComponentMessage component);

  /// Runs as user-started work that goes on after the app leaves; returns when it ends, joining one under way.
  @async
  void download(ComponentMessage component);

  void cancelDownload(ComponentMessage component);

  /// Most accurate is committed only once its files are in; Standard at once.
  @async
  ModeOutcomeMessage setMode(PeopleModeMessage mode);

  /// False while it downloads or changes mode. For People it also resets the mode to Standard.
  @async
  bool remove(ComponentMessage component);
}
