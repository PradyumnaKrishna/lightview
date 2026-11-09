// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: the phone and the app's own state. Regenerate: dart run pigeon --input pigeons/device.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/device.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/device/Device.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.device'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum CauseMessage { offline, signedOut, noPermission, noSpace, unreadable, unknown }

/// [failed] includes cancelled; [unavailable]: the phone has no screen lock.
enum AuthMessage { passed, failed, unavailable }

class StorageMessage {
  StorageMessage({
    required this.previews,
    required this.thumbnails,
    required this.details,
    required this.catalog,
    required this.originalCache,
    required this.other,
  });
  int previews;
  int thumbnails;
  int details;
  int catalog;
  int originalCache;
  int other;
}

enum PreviewScopeMessage { all, lastYear, openedOnly }

/// [days] at the daily download limit, as the engine reckons them.
class PreviewEstimateMessage {
  PreviewEstimateMessage({
    required this.scope,
    required this.items,
    required this.downloadBytes,
    required this.storageBytes,
    required this.days,
  });
  PreviewScopeMessage scope;
  int items;
  int downloadBytes;
  int storageBytes;
  int days;
}

enum RunWorkMessage { indexing, previews }

enum RunOutcomeMessage { finished, timeUp, offline, stopped, failed, running }

/// A background run, newest first; alike runs in a row collapsed into [times]. Epoch ms.
class RunMessage {
  RunMessage({
    required this.work,
    required this.trigger,
    required this.outcome,
    required this.started,
    required this.tookMs,
    required this.times,
  });
  RunWorkMessage work;
  String trigger;
  RunOutcomeMessage outcome;
  int started;
  int tookMs;
  int times;
}

enum WorkStageMessage { listing, readingDetails, downloadingPreview, opening }

enum WorkResultMessage { done, failed, stopped }

class WorkNowMessage {
  WorkNowMessage({required this.stage, required this.name, required this.bytes, required this.elapsedMs});
  WorkStageMessage stage;
  String name;
  int bytes;
  int? total;
  int elapsedMs;
}

class WorkDoneMessage {
  WorkDoneMessage({required this.name, required this.result, required this.at});
  String name;
  WorkResultMessage result;
  int at;
  String? detail;
}

class ActivityMessage {
  ActivityMessage({required this.now, required this.recent});
  List<WorkNowMessage> now;
  List<WorkDoneMessage> recent;
}

/// Where a notification's tap asks the app to go.
enum DestinationMessage { activity, health }

/// Places the app is asked to open, from notification taps: one listener, the router.
@EventChannelApi()
abstract class DeviceEvents {
  DestinationMessage navigation();
}

@HostApi()
abstract class DeviceApi {
  @async
  AuthMessage authenticate(String reason);

  void setSecureScreen(bool on);

  /// Marked sensitive, so clipboard previews hide it; cleared after a minute.
  void copySecret(String text);

  String appVersion();

  @async
  String diagnostics();

  /// Opens Android's share sheet with [text] as plain text; returns once it shows.
  void shareText(String text);

  @async
  StorageMessage storage();

  @async
  int clearOriginalCache();

  @async
  List<PreviewEstimateMessage> previewEstimates();

  /// Downloads every preview in the user's scope now; why not, when it can't start.
  @async
  CauseMessage? downloadPreviewsNow();

  @async
  List<RunMessage> runs();

  /// What the engine is doing now and finished lately, newest first.
  ActivityMessage activity();
}
