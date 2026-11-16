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

/// What a run did: the pipeline; indexing, previews and sync are runs of builds before it.
enum RunWorkMessage { indexing, previews, sync, pipeline }

/// What started a run: a periodic request, the one that waits for the charger, the user's
/// run now, work asked for, a follow-up, a data transfer job, or another build's.
enum RunTriggerMessage { periodic, charger, now, asked, followUp, job, other }

/// How a run ended; [paused] when the user paused background work, never a failure.
enum RunOutcomeMessage { finished, timeUp, offline, stopped, failed, running, paused }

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
  RunTriggerMessage trigger;
  RunOutcomeMessage outcome;
  int started;
  int tookMs;
  int times;
}

enum WorkStageMessage { listing, readingDetails, downloadingPreview, opening }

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
}
