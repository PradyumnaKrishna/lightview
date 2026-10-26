// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract between the Flutter UI and the Kotlin library engine.
// Regenerate after editing:  dart run pigeon --input pigeons/engine_api.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/engine/engine_api.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/EngineApi.g.kt',
    kotlinOptions: KotlinOptions(package: 'in.onpy.lightview'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum AddFolderOutcome {
  added,

  /// The folder was already in the library; access is re-granted and it is indexed again.
  alreadyAdded,
  cancelled,

  /// The picker returned no persistable read grant.
  permissionRejected,
}

enum RemoveFolderOutcome { removed, notFound }

enum SetBudgetOutcome { updated, invalidBudget }

enum ScanState { running, complete, incomplete, failed, interrupted }

/// The latest scan of one folder.
class ScanMessage {
  ScanMessage({
    required this.status,
    required this.startedAtMillis,
    required this.finishedAtMillis,
    required this.seen,
    required this.added,
    required this.changed,
    required this.moved,
    required this.missing,
    required this.reappeared,
    required this.ignored,
    required this.error,
  });

  ScanState status;
  int startedAtMillis;
  int? finishedAtMillis;
  int seen;
  int added;
  int changed;
  int moved;
  int missing;
  int reappeared;
  int ignored;
  String? error;
}

/// A library folder with its file counts.
class FolderMessage {
  FolderMessage({
    required this.id,
    required this.displayName,
    required this.presentFiles,
    required this.missingFiles,
    required this.pendingMetadata,
    required this.unreadableFiles,
    required this.needsRepick,
    required this.lastScan,
  });

  int id;
  String displayName;
  int presentFiles;
  int missingFiles;

  /// Files whose metadata is not read yet (new, changed, or awaiting budget).
  int pendingMetadata;

  /// Files the extractor could not parse; shown by their file date.
  int unreadableFiles;

  /// Access was revoked; picking the folder again restores it.
  bool needsRepick;
  ScanMessage? lastScan;
}

/// Everything the status screen shows.
class StatusMessage {
  StatusMessage({
    required this.folders,
    required this.indexing,
    required this.nextDailyRunAtMillis,
    required this.dailyBudgetBytes,
    required this.wifiOnly,
    required this.downloadedTodayBytes,
  });

  List<FolderMessage> folders;
  bool indexing;
  int? nextDailyRunAtMillis;
  int dailyBudgetBytes;
  bool wifiOnly;
  int downloadedTodayBytes;
}

/// A month that contains media.
class MonthMessage {
  MonthMessage({required this.year, required this.month, required this.count});

  int year;
  int month;
  int count;
}

/// A folder inside a library folder that directly contains media.
class FolderEntryMessage {
  FolderEntryMessage({required this.folderId, required this.path, required this.count});

  int folderId;

  /// Relative to the library folder; empty for its root.
  String path;
  int count;
}

/// One tile. Capture time is wall clock, sent as epoch millis read as UTC.
class ItemMessage {
  ItemMessage({
    required this.id,
    required this.isVideo,
    required this.localDateTimeMillis,
    required this.name,
    required this.durationMs,
    required this.width,
    required this.height,
    required this.orientation,
    required this.isMotionPhoto,
    required this.isLivePhoto,
  });

  String id;
  bool isVideo;
  int localDateTimeMillis;
  String name;
  int? durationMs;
  int? width;
  int? height;

  /// EXIF orientation 1–8; 5–8 mean width and height display swapped.
  int? orientation;
  bool isMotionPhoto;
  bool isLivePhoto;
}

/// Everything known about one item.
class ItemDetailsMessage {
  ItemDetailsMessage({
    required this.item,
    required this.folderPath,
    required this.sizeBytes,
    required this.fileModifiedAtMillis,
    required this.capturedAtMillis,
    required this.utcOffsetMinutes,
    required this.dateSource,
    required this.make,
    required this.model,
    required this.lens,
    required this.iso,
    required this.fNumber,
    required this.exposureTime,
    required this.focalLength,
    required this.latitude,
    required this.longitude,
    required this.rating,
    required this.description,
    required this.burstId,
    required this.mimeType,
    required this.unreadableReason,
  });

  ItemMessage item;
  String folderPath;
  int sizeBytes;
  int fileModifiedAtMillis;
  int? capturedAtMillis;
  int? utcOffsetMinutes;

  /// Rule that set the date, e.g. `SubSecDateTimeOriginal`; `FileModified` when none was found.
  String? dateSource;
  String? make;
  String? model;
  String? lens;
  int? iso;
  double? fNumber;
  String? exposureTime;
  double? focalLength;
  double? latitude;
  double? longitude;
  int? rating;
  String? description;
  String? burstId;
  String? mimeType;
  String? unreadableReason;
}

/// Commands the UI sends to the engine.
@HostApi()
abstract class EngineHostApi {
  /// Opens the system folder picker and adds the chosen folder.
  @async
  AddFolderOutcome addFolder();

  @async
  RemoveFolderOutcome removeFolder(int folderId);

  @async
  void indexNow();

  @async
  SetBudgetOutcome setDailyBudget(int bytes);

  @async
  void setWifiOnly(bool wifiOnly);

  /// Months with media, newest first; [folderId] null means all folders.
  @async
  List<MonthMessage> timelineMonths(int? folderId);

  @async
  List<ItemMessage> timelineMonth(int year, int month, int? folderId);

  @async
  List<FolderEntryMessage> folderEntries();

  @async
  List<ItemMessage> folderItems(int folderId, String path);

  @async
  ItemDetailsMessage? itemDetails(String id);
}

/// Live status pushed from the engine.
@EventChannelApi()
abstract class EngineEvents {
  StatusMessage status();
}
