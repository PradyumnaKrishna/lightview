// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/device.dart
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
    required this.catalog,
    required this.originalCache,
    required this.models,
    required this.analysis,
    required this.other,
  });
  int previews;
  int thumbnails;
  int catalog;
  int originalCache;
  int models;
  int analysis;
  int other;
}

enum PreviewScopeMessage { all, lastYear, openedOnly }

/// Null when no limit is set.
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
  int? days;
}

enum WorkStageMessage { listing, readingDetails, downloadingPreview, opening, analysing }

enum WorkResultMessage { done, failed, stopped }

/// [startedMs] in epoch ms, so the app counts its time without asking again.
class WorkNowMessage {
  WorkNowMessage({required this.stage, required this.name, required this.bytes, required this.startedMs});
  WorkStageMessage stage;
  String? itemId;
  String name;
  int bytes;
  int? total;
  int startedMs;
}

enum WorkWhyMessage {
  offline,
  signedOut,
  noPermission,
  noSpace,
  unreadable,
  unknown,
  dailyLimit,
  detailsUnreadable,
  undecodable,
}

class WorkDoneMessage {
  WorkDoneMessage({required this.name, required this.result, required this.at});
  String name;
  WorkResultMessage result;
  int at;
  WorkWhyMessage? why;
}

class ActivityMessage {
  ActivityMessage({required this.now, required this.recent});
  List<WorkNowMessage> now;
  List<WorkDoneMessage> recent;
}

enum DestinationMessage { activity, health, backup }

@EventChannelApi()
abstract class DeviceEvents {
  /// One listener only: a tap that started the app is delivered once.
  DestinationMessage navigation();

  /// At most four times a second. One listener only.
  ActivityMessage activity();
}

@HostApi()
abstract class DeviceApi {
  @async
  AuthMessage authenticate(String reason);

  void setSecureScreen(bool on);

  /// Marked sensitive, so clipboard previews hide it; cleared after a minute.
  void copySecret(String text);

  String appVersion();

  /// Opens [url] in a Custom Tab; false when no browser can.
  bool openWebPage(String url);

  /// None of the report names a file, folder or device. Returns once the sheet shows.
  @async
  void shareDiagnostics(String preface);

  @async
  StorageMessage storage();

  @async
  int clearOriginalCache();

  @async
  List<PreviewEstimateMessage> previewEstimates();

  /// [onMobileData]: the user allowed mobile data for this run only (`SettingsApi.mobileConsentNeeded`).
  @async
  CauseMessage? downloadPreviewsNow(bool onMobileData);
}
