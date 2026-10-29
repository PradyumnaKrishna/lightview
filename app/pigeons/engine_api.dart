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

  /// The rclone remote is not a usable remote of the imported config, or none is imported.
  remoteUnusable,

  /// The rclone folder could not be listed: it does not exist, or the remote is unreachable.
  folderUnreadable,
}

enum RcloneImportOutcome {
  /// Kept, encrypted; [RcloneImportMessage.remotes] are the usable crypt remotes.
  imported,
  cancelled,

  /// Not usable; [RcloneImportMessage.reason] says why and what to do.
  invalid,
  unreadable,
}

class RcloneImportMessage {
  RcloneImportMessage({required this.outcome, required this.remotes, required this.reason});

  RcloneImportOutcome outcome;
  List<String> remotes;
  String? reason;
}

enum RemoveFolderOutcome { removed, notFound }

/// Whether Android lets index and preview passes run while the app is closed.
enum BackgroundWorkState {
  /// The app is exempt from battery optimisation: passes run whenever their conditions hold.
  allowed,

  /// Battery optimisation applies: Android may hold passes back for hours, give them
  /// little time a day, and stop the app between them when memory is low.
  limited,

  /// Power saving is on or the app is restricted in the background: no pass runs
  /// until the app is opened.
  blocked,
}

enum SetBudgetOutcome { updated, invalidBudget }

enum ScanState { running, complete, incomplete, failed, interrupted }

/// What opening an item in the viewer gave.
enum OpenOutcome {
  /// [OpenItemMessage.masterPath] is the photo's master; [OpenItemMessage.motionClipUri] its motion clip, if any.
  photo,

  /// [OpenItemMessage.videoUri] plays the video; [OpenItemMessage.posterPath] is its frame, once fetched.
  video,

  /// This device cannot decode the original; [OpenItemMessage.reason] says why.
  undecodable,

  /// The original could not be read now (offline, access revoked, deleted).
  unavailable,

  /// The item is no longer in the library.
  gone,
}

/// A choice the user can make about items.
enum MarkKind {
  favorite,

  /// Out of the timeline; still in folders, albums and search.
  archived,

  /// Only on the Hidden page, behind the device credential.
  hidden,
}

enum AlbumOutcome {
  done,
  notFound,

  /// Blank, or longer than 100 characters.
  invalidName,

  /// The chosen cover has no metadata yet.
  notReady,
}

/// What asking for the device credential gave.
enum AuthOutcome {
  passed,

  /// Cancelled, or the credential was not given.
  failed,

  /// The device has no screen lock, so there is nothing to ask for.
  unavailable,
}

enum ExportOutcome { saved, failed }

enum ImportOutcome {
  imported,
  cancelled,

  /// Not a Light View export this version can read; [ImportMessage.reason] says why.
  invalid,
  unreadable,
}

enum MediaFilter { any, photos, videos }

/// Result of [EngineHostApi.openItem]; fields beyond [outcome] are set as documented on [OpenOutcome].
class OpenItemMessage {
  OpenItemMessage({
    required this.outcome,
    required this.masterPath,
    required this.width,
    required this.height,
    required this.motionClipUri,
    required this.videoUri,
    required this.posterPath,
    required this.reason,
  });

  OpenOutcome outcome;
  String? masterPath;
  int? width;
  int? height;
  String? motionClipUri;
  String? videoUri;
  String? posterPath;
  String? reason;
}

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
    required this.pendingThumbnails,
    required this.pendingMasters,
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

  /// Items without a current grid thumbnail.
  int pendingThumbnails;

  /// Items whose master preview was never downloaded.
  int pendingMasters;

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
    required this.mastersWhileChargingOnly,
    required this.downloadsPaused,
    required this.downloadingPreviews,
    required this.keptMasterBytes,
    required this.appLock,
    required this.choicesGeneration,
  });

  List<FolderMessage> folders;
  bool indexing;
  int? nextDailyRunAtMillis;
  int dailyBudgetBytes;
  bool wifiOnly;
  int downloadedTodayBytes;

  /// Background preview downloads run only while charging.
  bool mastersWhileChargingOnly;

  /// Background downloads (metadata and previews) are paused until resumed; opening an item still reads it.
  bool downloadsPaused;

  /// A background preview pass is running.
  bool downloadingPreviews;

  /// Space taken by master previews on the phone.
  int keptMasterBytes;

  /// The app asks for the device credential when opened and after a while in the background.
  bool appLock;

  /// Changes whenever marks or albums change, so pages showing them reload.
  int choicesGeneration;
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
    required this.thumbnailPath,
    required this.thumbHash,
    required this.isFavorite,
    required this.markable,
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

  /// Grid thumbnail file, once one exists.
  String? thumbnailPath;

  /// ~25-byte ThumbHash placeholder painted before the thumbnail loads.
  Uint8List? thumbHash;
  bool isFavorite;

  /// The item can be marked and added to albums: its metadata has been read.
  bool markable;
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
    required this.isArchived,
    required this.isHidden,
    required this.place,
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
  bool isArchived;
  bool isHidden;

  /// Where it was taken, named offline from its position: "Panaji, Goa, India".
  String? place;
}

/// How many items a change applied to; [notReady] items have no metadata yet and were left out.
class ItemsChangeMessage {
  ItemsChangeMessage({required this.changed, required this.notReady});

  int changed;
  List<String> notReady;
}

class AlbumMessage {
  AlbumMessage({required this.id, required this.name, required this.count, required this.cover});

  String id;
  String name;

  /// Present, non-hidden items.
  int count;
  ItemMessage? cover;
}

class CreateAlbumMessage {
  CreateAlbumMessage({required this.outcome, required this.albumId});

  /// [AlbumOutcome.done] or [AlbumOutcome.invalidName].
  AlbumOutcome outcome;
  String? albumId;
}

class AlbumItemsMessage {
  AlbumItemsMessage({required this.outcome, required this.notReady});

  AlbumOutcome outcome;
  List<String> notReady;
}

class ExportMessage {
  ExportMessage({
    required this.outcome,
    required this.path,
    required this.marks,
    required this.albums,
    required this.reason,
  });

  ExportOutcome outcome;

  /// Where the file was saved, e.g. `Downloads/Light View/lightview-choices-….json`.
  String? path;
  int marks;
  int albums;
  String? reason;
}

class ImportMessage {
  ImportMessage({
    required this.outcome,
    required this.marksAdded,
    required this.albumsAdded,
    required this.albumItemsAdded,
    required this.matched,
    required this.waiting,
    required this.skipped,
    required this.reason,
  });

  ImportOutcome outcome;
  int marksAdded;
  int albumsAdded;
  int albumItemsAdded;

  /// Files in the export that are in the library now.
  int matched;

  /// Files not indexed yet; their choices attach as indexing finds them.
  int waiting;

  /// Malformed entries left out.
  int skipped;
  String? reason;
}

/// A town, as the location filter lists and sends it, with how many items were taken there.
class PlaceMessage {
  PlaceMessage({required this.city, required this.region, required this.country, required this.count});

  String city;
  String? region;
  String? country;
  int count;
}

/// A search: every word of [text] and every filter given must hold.
class SearchMessage {
  SearchMessage({
    required this.text,
    required this.fromDate,
    required this.toDate,
    required this.media,
    required this.camera,
    required this.place,
  });

  String text;

  /// Inclusive local dates, `yyyy-MM-dd`.
  String? fromDate;
  String? toDate;
  MediaFilter media;

  /// As [EngineHostApi.cameras] lists it.
  String? camera;

  /// As [EngineHostApi.places] lists it; its count is ignored.
  PlaceMessage? place;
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

  /// Opens an item in the viewer. A photo without a master is downloaded now (counted, never blocked by the budget).
  @async
  OpenItemMessage openItem(String id);

  /// The items on screen; those still shown half a second later get their previews first.
  void requestVisible(List<String> ids);

  @async
  void setMastersWhileChargingOnly(bool chargingOnly);

  /// Pauses or resumes background downloads; resuming continues indexing and previews.
  @async
  void setDownloadsPaused(bool paused);

  /// Sets or clears [kind] on the items.
  @async
  ItemsChangeMessage setMark(List<String> ids, MarkKind kind, bool on);

  /// Favorites, archived or hidden items, newest first.
  @async
  List<ItemMessage> markedItems(MarkKind kind);

  @async
  List<AlbumMessage> albums();

  @async
  List<ItemMessage> albumItems(String albumId);

  @async
  CreateAlbumMessage createAlbum(String name);

  @async
  AlbumOutcome renameAlbum(String albumId, String name);

  @async
  AlbumOutcome deleteAlbum(String albumId);

  @async
  AlbumItemsMessage addToAlbum(String albumId, List<String> ids);

  @async
  AlbumItemsMessage removeFromAlbum(String albumId, List<String> ids);

  /// Makes the item the album's cover; null goes back to the newest item.
  @async
  AlbumOutcome setAlbumCover(String albumId, String? itemId);

  /// Matching items, newest first, at most 500.
  @async
  List<ItemMessage> search(SearchMessage query);

  /// Cameras that took visible items, for the search filter.
  @async
  List<String> cameras();

  /// Towns where visible items were taken, most photographed first (at most 200).
  @async
  List<PlaceMessage> places();

  /// Asks for the device's fingerprint, face, PIN, pattern or password.
  @async
  AuthOutcome authenticate(String title);

  /// Keeps the screen out of screenshots and the recent-apps preview while set.
  void setSecureScreen(bool secure);

  @async
  void setAppLock(bool enabled);

  /// Saves everything chosen to the phone's Downloads/Light View folder.
  @async
  ExportMessage exportChoices();

  /// Opens the system file picker and merges the chosen export into what is already chosen.
  @async
  ImportMessage importChoices();

  /// Opens the system file picker for an rclone.conf, and keeps it (encrypted) if usable.
  @async
  RcloneImportMessage importRcloneConfig();

  /// The usable crypt remotes of the imported rclone config; empty when there is none.
  @async
  List<String> rcloneRemotes();

  /// Adds [path] inside [remote] as a library folder read through the built-in rclone.
  @async
  AddFolderOutcome addRcloneFolder(String remote, String path);

  /// Whether passes can run in the background now; changes outside the app, so ask on resume.
  @async
  BackgroundWorkState backgroundWork();

  /// Shows Android's prompt to exempt the app from battery optimisation, unless it is
  /// already, and answers the state once the prompt closes.
  @async
  BackgroundWorkState allowBackgroundWork();
}

/// Live status pushed from the engine.
@EventChannelApi()
abstract class EngineEvents {
  StatusMessage status();
}
