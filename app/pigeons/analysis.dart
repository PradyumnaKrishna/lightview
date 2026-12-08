// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/analysis.dart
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

class LicenceMessage {
  LicenceMessage({required this.name, required this.text});
  String name;
  String text;
}

/// [licences]: those of the feature's packs, each once. [missingBytes]/[missingFiles]: optional add-on files not fetched yet (0 otherwise). [left] of [total]
/// count the current pass. [accurateSeconds]: Most accurate's estimated first run in busy seconds, 0 where not offered.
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
    required this.licences,
    required this.needsConsent,
    required this.consented,
    required this.offered,
    required this.accurateBytes,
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
  List<LicenceMessage> licences;
  bool needsConsent;
  bool consented;
  DownloadFailureMessage? lastFailure;
  PeopleModeMessage? mode;
  bool offered;
  int accurateBytes;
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
