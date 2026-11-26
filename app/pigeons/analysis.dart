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

/// One smart feature on this phone: its state ([downloadedBytes] of [downloadBytes] while
/// downloading, [cantLoadReason] while it can't load), what it takes (every file it needs, one
/// download), its licence, and whether the user accepted that licence here. [missingBytes]:
/// what an add-on file still to fetch takes while the feature is on and works without it, else
/// 0; downloading again fetches it alone. [left]: photos left over every pass of its analysis,
/// and [firstPassDone]: its first pass has nothing left, only deeper ones. [lastFailure]: the
/// last download's, until the next one starts.
class FeatureMessage {
  FeatureMessage({
    required this.component,
    required this.state,
    required this.downloadedBytes,
    required this.downloadBytes,
    required this.installedBytes,
    required this.missingBytes,
    required this.left,
    required this.firstPassDone,
    required this.licenceName,
    required this.licenceText,
    required this.needsConsent,
    required this.consented,
  });
  ComponentMessage component;
  FeatureStateMessage state;
  int downloadedBytes;
  int downloadBytes;
  int installedBytes;
  int missingBytes;
  int left;
  bool firstPassDone;
  String? cantLoadReason;
  String licenceName;
  String licenceText;
  bool needsConsent;
  bool consented;
  DownloadFailureMessage? lastFailure;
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

  /// Cancels [component]'s download, if one runs; a pack already installed stays, the one being fetched is not kept.
  void cancelDownload(ComponentMessage component);

  /// Removes [component]'s models and what they found; false while it downloads.
  @async
  bool remove(ComponentMessage component);

  /// Forgets what [component] found and finds it again from the previews on the phone, with
  /// no downloads; the user's choices stay. False while it downloads or isn't on.
  @async
  bool analyseAgain(ComponentMessage component);
}
