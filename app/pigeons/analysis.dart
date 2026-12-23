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

/// [mismatch]: not the pinned file; [hostRefused]: a redirect to an unpinned host.
enum DownloadFailureMessage { noSpace, mismatch, unreachable, hostRefused }

class LicenceMessage {
  LicenceMessage({required this.name, required this.text});
  String name;
  String text;
}

/// [licences]: those of the feature's packs, each once. [missingBytes]/[missingFiles]: optional add-on files not fetched yet (0 otherwise). [left] of [total]
/// count the current pass.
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
  /// Runs as user-started work that goes on after the app leaves; returns when it ends, joining one under way.
  @async
  void download(ComponentMessage component);

  void cancelDownload(ComponentMessage component);

  /// False while it downloads.
  @async
  bool remove(ComponentMessage component);
}
