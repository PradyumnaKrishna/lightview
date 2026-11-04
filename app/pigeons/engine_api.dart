// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract between the Flutter UI and the Kotlin library engine.
// Regenerate after editing:  dart run pigeon --input pigeons/engine_api.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/engine/engine_api.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/EngineApi.g.kt',
    // `in` is a Kotlin keyword; Pigeon writes the package verbatim, so it is escaped here.
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview'),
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
  RcloneImportMessage({required this.outcome, required this.remotes, required this.clients, required this.reason});

  RcloneImportOutcome outcome;
  List<String> remotes;

  /// Once imported, which Google client each Drive remote uses, one line each, e.g.
  /// "gdrive: your own Google client …x7k2, with its secret"; never the secret.
  List<String> clients;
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

  /// Opening it needs a download, and mobile data is set to download nothing.
  waitingForWifi,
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

  /// Not a Light View export this version can read; [ImportMessage.reason] says why.
  invalid,
  unreadable,
}

/// What kind of item a search asks for; types overlap (a motion photo is also a photo).
/// Each is decided from the catalog alone:
/// - [motionPhoto]: a video embedded in the photo file;
/// - [livePhoto]: an iPhone still whose video is in the library;
/// - [raw]: a camera raw format (DNG, CR2, NEF, ARW…);
/// - [screenshot]: "screenshot" in the name, or a PNG with no camera;
/// - [panorama]: a still at least 2.5 times as long as it is wide.
enum MediaType { photo, video, motionPhoto, livePhoto, raw, screenshot, panorama }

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
    required this.originalBytes,
  });

  OpenOutcome outcome;
  String? masterPath;
  int? width;
  int? height;
  String? motionClipUri;
  String? videoUri;
  String? posterPath;
  String? reason;

  /// Bytes viewing the photo's original downloads (for a motion photo, its still only).
  int? originalBytes;
}

enum OriginalOutcome { ready, unavailable, undecodable, gone, waitingForWifi }

/// A photo's original, decoded to at most 4096 px for zooming past the master.
class OriginalMessage {
  OriginalMessage({
    required this.outcome,
    required this.path,
    required this.width,
    required this.height,
    required this.reason,
  });

  OriginalOutcome outcome;
  String? path;
  int? width;
  int? height;
  String? reason;
}

enum SaveOutcome { saved, unavailable, failed }

class SaveMessage {
  SaveMessage({required this.outcome, required this.where, required this.reason});

  SaveOutcome outcome;

  /// Where the file went, e.g. `Downloads/Light View/IMG_1.jpg`; for [EngineHostApi.shareOriginals], the file's path.
  String? where;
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
    required this.waitingForSource,
  });

  /// [ScanState.running] is a walk in progress, which resumes on the next pass.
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

  /// A walk in progress stopped because the cloud could not be reached; it resumes once it can.
  bool waitingForSource;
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
    required this.tilesWaitingForPreview,
    required this.needsRepick,
    required this.heldMissing,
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

  /// Items with no grid thumbnail until their preview is downloaded (no embedded thumbnail to make one from).
  int tilesWaitingForPreview;

  /// Access was revoked; picking the folder again restores it.
  bool needsRepick;

  /// Files the last complete walk did not find, more than are hidden without asking:
  /// they stay visible until [EngineHostApi.resolveHeldSweep]. 0 when nothing is held.
  int heldMissing;
  ScanMessage? lastScan;
}

/// Everything the status screen shows.
class StatusMessage {
  StatusMessage({
    required this.folders,
    required this.indexing,
    required this.nextDailyRunAtMillis,
    required this.dailyBudgetBytes,
    required this.mobileData,
    required this.previewScope,
    required this.pausedUntilMillis,
    required this.workInForeground,
    required this.groupByDate,
    required this.timelineColumns,
    required this.originalCacheBytes,
    required this.downloadedTodayBytes,
    required this.mastersWhileChargingOnly,
    required this.downloadsPaused,
    required this.downloadingPreviews,
    required this.keptMasterBytes,
    required this.appLock,
    required this.choicesGeneration,
    required this.problemFiles,
    required this.unlistedFolders,
    required this.storagePaused,
  });

  List<FolderMessage> folders;
  bool indexing;
  int? nextDailyRunAtMillis;
  int dailyBudgetBytes;
  MobileDataChoice mobileData;
  PreviewScopeChoice previewScope;

  /// When a timed pause ends by itself; null when not paused or paused until resumed.
  int? pausedUntilMillis;

  /// Background passes may run as a foreground service, with a notification, when the
  /// app is exempt from battery optimisation.
  bool workInForeground;

  /// The timeline groups photos under day and month headings; off, one unbroken grid.
  bool groupByDate;

  /// The timeline's columns as last pinched; null for the default at the screen's width.
  int? timelineColumns;

  /// Space for originals viewed; 0 keeps only the one being viewed.
  int originalCacheBytes;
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

  /// Files that need attention (see [ProblemMessage]), ignored ones left out.
  int problemFiles;

  /// Folders the latest listing could not read (see [UnlistedFolderMessage]).
  int unlistedFolders;

  /// Background work is paused because the phone is low on storage; it resumes once space is free.
  bool storagePaused;
}

/// The kind of work one [WorkItemMessage] is.
enum WorkStage {
  /// Listing a folder of the library.
  listing,

  /// Reading a file's details (dates, camera, place).
  details,

  /// Downloading a file to make its preview.
  preview,

  /// Downloading a file the user opened.
  opening,
}

/// How a finished [WorkItemMessage] ended.
enum WorkOutcome { done, failed, stopped }

/// One unit of work: in flight, or recently finished.
class WorkItemMessage {
  WorkItemMessage({
    required this.stage,
    required this.id,
    required this.name,
    required this.bytesRead,
    required this.totalBytes,
    required this.startedAtMillis,
    required this.finishedAtMillis,
    required this.outcome,
    required this.detail,
  });

  WorkStage stage;

  /// The item's ID, as in [ItemMessage.id]; null while listing a folder.
  String? id;

  /// File name, or the folder's path while listing.
  String name;
  int bytesRead;

  /// Bytes the work will read, when known (a whole photo); null otherwise.
  int? totalBytes;
  int startedAtMillis;

  /// Null while in flight.
  int? finishedAtMillis;

  /// Null while in flight.
  WorkOutcome? outcome;

  /// Why it failed or stopped, or what it found (a folder's file count).
  String? detail;
}

/// What the engine is doing now and has just done, newest first.
class ActivityMessage {
  ActivityMessage({required this.inFlight, required this.recent});

  List<WorkItemMessage> inFlight;
  List<WorkItemMessage> recent;
}

/// What may download over mobile data.
enum MobileDataChoice {
  /// Nothing; opening an item that needs a download waits for Wi-Fi.
  never,

  /// Only items the user opens.
  openedOnly,

  /// Everything, within the daily limit.
  everything,
}

/// Which items get a preview without being opened.
enum PreviewScopeChoice {
  all,

  /// Items captured in the last 12 months.
  lastYear,

  /// Only items the user opens.
  opened,
}

/// What fetching previews for one scope would take from now.
class PreviewEstimateMessage {
  PreviewEstimateMessage({
    required this.scope,
    required this.items,
    required this.downloadBytes,
    required this.storageBytes,
  });

  PreviewScopeChoice scope;
  int items;

  /// Bytes to download once: photos whole, videos one frame each.
  int downloadBytes;

  /// Space the previews take on the phone.
  int storageBytes;
}

/// What one health check looks at; see [HealthCheckMessage].
enum HealthKind {
  /// Every folder had a complete listing (needed to notice deletions) within 48 hours.
  listing,

  /// No file has waited more than a day for its details.
  details,

  /// A background run finished within 36 hours.
  lastRun,
  batteryExempt,

  /// Android's standby bucket; rare and restricted allow little background work.
  standbyBucket,
  powerSave,
  backgroundRestricted,

  /// Samsung puts unused apps to sleep; the app cannot tell, so the user checks.
  samsungSleeping,
  storage,

  /// A Drive remote uses rclone's shared Google client, which Google throttles hard.
  driveClient,
}

class HealthCheckMessage {
  HealthCheckMessage({required this.kind, required this.ok, required this.detail, required this.ignored});

  HealthKind kind;

  /// Null when the app cannot tell.
  bool? ok;
  String detail;

  /// The user chose not to be alerted about this check ([EngineHostApi.setHealthIgnored]).
  bool ignored;
}

/// One background run, or how the app's process ended ([work] `exit`).
class RunMessage {
  RunMessage({
    required this.work,
    required this.trigger,
    required this.startedAtMillis,
    required this.finishedAtMillis,
    required this.outcome,
    required this.detail,
    required this.standbyBucket,
    required this.batteryExempt,
    required this.charging,
    required this.foreground,
  });

  /// `index`, `previews` or `exit`.
  String work;

  /// What started it (`daily`, `charger`, `now`, `job` ...), or why the process ended.
  String trigger;
  int startedAtMillis;
  int? finishedAtMillis;

  /// `done`, `more`, `waiting`, `stopped`, `failed`; null while running, or when the process was killed.
  String? outcome;
  String? detail;
  int? standbyBucket;
  bool? batteryExempt;
  bool? charging;
  bool? foreground;
}

class ReliabilityMessage {
  ReliabilityMessage({required this.checks, required this.runs});

  List<HealthCheckMessage> checks;
  List<RunMessage> runs;
}

/// System settings the Reliability page links to.
enum SystemSettingsPage {
  /// Samsung's "Never sleeping apps" list, or the nearest battery page that exists.
  neverSleeping,

  /// This app's details, where battery use and background restriction are set.
  appDetails,
}

/// Space the app takes on the phone, by kind.
class StorageMessage {
  StorageMessage({
    required this.previewBytes,
    required this.thumbnailBytes,
    required this.detailBytes,
    required this.catalogBytes,
    required this.otherBytes,
    required this.originalCacheBytes,
  });

  /// Master previews: full-screen images downloaded once and kept on the phone.
  int previewBytes;

  /// Grid thumbnails, made on the phone from previews and embedded images.
  int thumbnailBytes;

  /// Photo details downloaded from the cloud (header blocks, tag dumps), kept.
  int detailBytes;

  /// The catalog: the index of files and their details, rebuilt with no downloads.
  int catalogBytes;

  /// Everything else: albums and choices, settings.
  int otherBytes;

  /// Originals viewed or zoomed into; clearing them costs only downloading again when viewed.
  int originalCacheBytes;
}

/// Why a file is in the problem list.
enum ProblemKind {
  /// Failed, and is tried again after a wait ([ProblemMessage.nextAttemptAtMillis]).
  waiting,

  /// Failed every attempt; tried again only when retried or when the file changes.
  setAside,

  /// Its details cannot be read, so it shows by its file date.
  unreadable,

  /// This phone cannot decode it, so it has no preview.
  undecodable,
}

/// The work that failed.
enum ProblemStage {
  /// Reading the file's details (dates, camera, place).
  details,

  /// Making its preview.
  preview,
}

/// What a retrying file's last attempt hit.
enum ProblemCause {
  /// Gone since it was listed; the next complete check hides it.
  notFound,

  /// It changed while it was read.
  changed,

  /// Reading it failed while the cloud otherwise worked.
  readFailed,

  /// The app was closed or ran out of memory while working on it.
  interrupted,
  other,
}

/// One file in the problem list.
class ProblemMessage {
  ProblemMessage({
    required this.id,
    required this.kind,
    required this.stage,
    required this.name,
    required this.folder,
    required this.size,
    required this.isVideo,
    required this.thumbnailPath,
    required this.thumbHash,
    required this.attempts,
    required this.maxAttempts,
    required this.cause,
    required this.detail,
    required this.lastAttemptAtMillis,
    required this.nextAttemptAtMillis,
    required this.ignored,
    required this.hidden,
  });

  /// The item's ID, as in [ItemMessage.id].
  String id;
  ProblemKind kind;
  ProblemStage stage;
  String name;

  /// Relative to its library folder; empty for the root.
  String folder;
  int size;
  bool isVideo;
  String? thumbnailPath;
  Uint8List? thumbHash;

  /// Attempts so far; null for unreadable and undecodable files, which are not retried.
  int? attempts;
  int maxAttempts;

  /// Null for unreadable and undecodable files; their reason is [detail].
  ProblemCause? cause;

  /// The technical message, shown on request.
  String? detail;
  int? lastAttemptAtMillis;

  /// When it is tried again; null when it is not.
  int? nextAttemptAtMillis;
  bool ignored;

  /// Hidden by the user; shown only behind the device credential.
  bool hidden;
}

/// What listing a folder hit.
enum ListingCause {
  /// The folder is gone since its parent was listed.
  notFound,

  /// The cloud refused access to it.
  noAccess,

  /// The cloud could not be reached, or asked to slow down.
  unreachable,

  /// Any other error, including a listing cut short.
  other,
}

/// A folder inside a library folder that the latest listing could not read: deletions
/// in it go unnoticed, and new files in it unfound, until a listing reads it.
class UnlistedFolderMessage {
  UnlistedFolderMessage({
    required this.folderId,
    required this.folderName,
    required this.path,
    required this.cause,
    required this.atMillis,
  });

  /// The library folder, as in [FolderMessage.id].
  int folderId;
  String folderName;

  /// Relative to the library folder; empty for the library folder itself.
  String path;
  ListingCause cause;

  /// When the listing that failed ended.
  int? atMillis;
}

/// A day that contains media: its wall-clock capture date and how many items it holds.
class DayMessage {
  DayMessage({required this.epochDay, required this.count});

  /// Days since 1970-01-01.
  int epochDay;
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

  /// A Live Photo's still whose video is in the library, so the pair can play; a
  /// still whose video was never added is a plain photo.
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

class BackupMessage {
  BackupMessage({required this.outcome, required this.path, required this.reason});

  ExportOutcome outcome;

  /// Where the file was saved, e.g. `Downloads/Light View/lightview-backup-….zip`.
  String? path;
  String? reason;
}

/// Bytes of the library copied into the backup so far, of [total]; [total] is 0
/// while the databases are still being copied.
class BackupProgressMessage {
  BackupProgressMessage({required this.written, required this.total});

  int written;
  int total;
}

/// What a full backup holds, as its manifest says.
class BackupSummaryMessage {
  BackupSummaryMessage({
    required this.createdAtMillis,
    required this.includesPreviews,
    required this.thumbnails,
    required this.previews,
    required this.bytes,
  });

  int createdAtMillis;
  bool includesPreviews;
  int thumbnails;
  int previews;

  /// Everything it restores, uncompressed: about the space it takes on the phone.
  int bytes;
}

enum RestoreOutcome {
  cancelled,

  /// A choices export, already merged; [RestoreMessage.choices] reports it.
  choices,

  /// A full backup this app can restore; [RestoreMessage.backup] describes it. Nothing changed yet.
  fullBackup,

  /// A zip that is not a backup this app can restore; [RestoreMessage.reason] says why.
  invalid,
  unreadable,
}

class RestoreMessage {
  RestoreMessage({required this.outcome, required this.choices, required this.backup, required this.reason});

  RestoreOutcome outcome;
  ImportMessage? choices;
  BackupSummaryMessage? backup;
  String? reason;
}

enum RestoreStageOutcome {
  /// Applied when the app next starts.
  staged,

  /// No full backup was picked.
  nothingPicked,
  invalid,

  /// The file could not be read, or the phone has no room to extract it.
  failed,
}

class RestoreStageMessage {
  RestoreStageMessage({required this.outcome, required this.reason});

  RestoreStageOutcome outcome;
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
    required this.mediaTypes,
    required this.camera,
    required this.place,
  });

  String text;

  /// Inclusive local dates, `yyyy-MM-dd`.
  String? fromDate;
  String? toDate;

  /// An item of any of these types matches; empty for every item.
  List<MediaType> mediaTypes;

  /// As [EngineHostApi.cameras] lists it.
  String? camera;

  /// As [EngineHostApi.places] lists it; its count is ignored.
  PlaceMessage? place;
}

/// Commands the UI sends to the engine.
@HostApi()
abstract class EngineHostApi {
  /// Whether a notification tap asked for the Activity page since last asked; true once.
  bool takeActivityRequest();

  /// Opens the system folder picker and adds the chosen folder.
  @async
  AddFolderOutcome addFolder();

  @async
  RemoveFolderOutcome removeFolder(int folderId);

  /// Answers a folder's held sweep: [hide] hides the files its walk did not find (never
  /// deleting them); otherwise they stay visible. Returns the number of files hidden.
  @async
  int resolveHeldSweep(int folderId, bool hide);

  /// The photo's original for zooming: downloaded once (counted, never limited), then cached.
  @async
  OriginalMessage viewOriginal(String id);

  /// Saves the whole original to the phone's Downloads/Light View.
  @async
  SaveMessage saveOriginal(String id);

  /// Reads the details of files already listed, without listing folders again.
  @async
  void readDetailsNow();

  /// The preview (master) path of each photo already on the phone, in order; null for
  /// a photo without one yet, or a video. Downloads nothing.
  @async
  List<String?> keptPreviews(List<String> ids);

  /// The whole originals as files under their own names, for the share sheet; one
  /// result per id, in order.
  @async
  List<SaveMessage> shareOriginals(List<String> ids);

  @async
  void setOriginalCacheBytes(int bytes);

  @async
  StorageMessage storage();

  /// Empties the original cache; returns the bytes freed.
  @async
  int clearOriginalCache();

  /// Indexes until done, as a user-initiated job on Android 14+.
  @async
  void indexNow();

  /// Downloads every preview in scope now, whatever the charging setting, within the daily limit.
  @async
  void downloadPreviewsNow();

  @async
  void setWorkInForeground(bool on);

  /// Groups the timeline under day and month headings, or shows one unbroken grid.
  @async
  void setGroupByDate(bool on);

  /// Keeps the timeline's column count, as pinched, for the next time it opens.
  @async
  void setTimelineColumns(int columns);

  /// Stops or resumes alerting about [kind]; the Background page lists it either way.
  @async
  void setHealthIgnored(HealthKind kind, bool ignored);

  @async
  SetBudgetOutcome setDailyBudget(int bytes);

  @async
  void setMobileData(MobileDataChoice choice);

  @async
  void setPreviewScope(PreviewScopeChoice scope);

  /// Items, bytes to download and space on the phone for each preview scope.
  @async
  List<PreviewEstimateMessage> previewEstimates();

  /// Pauses background downloads until [untilMillis], when they resume by themselves.
  @async
  void pauseDownloadsUntil(int untilMillis);

  /// Days with media, newest first; [folderId] null means all folders.
  @async
  List<DayMessage> timelineDays(int? folderId);

  /// Items captured on the days from [fromEpochDay] up to but not including [untilEpochDay], newest first.
  @async
  List<ItemMessage> timelineItems(int fromEpochDay, int untilEpochDay, int? folderId);

  @async
  List<FolderEntryMessage> folderEntries();

  @async
  List<ItemMessage> folderItems(int folderId, String path);

  @async
  ItemDetailsMessage? itemDetails(String id);

  /// Opens an item in the viewer. A photo without a master is downloaded now (counted, never blocked by the budget);
  /// [keptPreviews] gives masters without downloading.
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

  /// Writes a full backup to the phone's Downloads/Light View folder: the library's
  /// databases and thumbnails, and every kept preview when [includePreviews].
  @async
  BackupMessage exportFullBackup(bool includePreviews);

  /// How far the backup being written is; null when none is. Cheap, so a dialog polls it.
  @async
  BackupProgressMessage? backupProgress();

  /// Opens the system file picker for a file to restore from. A choices export is
  /// merged right away; a full backup is only checked and described, for [stageRestore].
  @async
  RestoreMessage pickRestore();

  /// Prepares the full backup last picked with [pickRestore] to replace the library on
  /// this phone at the next start; call [restartApp] after it is staged.
  @async
  RestoreStageMessage stageRestore();

  /// Closes the app and opens it again, so a staged restore is applied.
  void restartApp();

  /// Opens the system file picker for an rclone.conf, and keeps it (encrypted) if usable.
  @async
  RcloneImportMessage importRcloneConfig();

  /// The usable crypt remotes of the imported rclone config; empty when there is none.
  @async
  List<String> rcloneRemotes();

  /// Which Google client each Drive remote of the imported config uses, one line each
  /// as in [RcloneImportMessage.clients]; never the secret.
  @async
  List<String> rcloneClients();

  /// Adds [path] inside [remote] as a library folder read through the built-in rclone.
  @async
  AddFolderOutcome addRcloneFolder(String remote, String path);

  /// The work in flight, file by file, and what just finished; cheap, so the Activity page polls it.
  @async
  ActivityMessage activity();

  /// Files that are retrying, set aside, unreadable or undecodable, ignored ones included.
  @async
  List<ProblemMessage> problems();

  /// Folders the latest listing of each library folder could not read; [indexNow] retries them.
  @async
  List<UnlistedFolderMessage> unlistedFolders();

  /// Reads the given files again from the cloud as if new (details, then preview), for
  /// any file whatever its problem but an ignored one; work starts at once. Returns how
  /// many are synced again; the rest are ignored in Sync issues.
  @async
  int syncAgain(List<String> ids);

  /// Syncs every file with a problem the user does not ignore again ([syncAgain]).
  @async
  void retryAllProblems();

  /// Stops counting the files as needing attention, and stops retrying them.
  @async
  void ignoreProblems(List<String> ids);

  /// Counts the files as needing attention again.
  @async
  void unignoreProblems(List<String> ids);

  /// A plain-text report to share when asking for help: app and device, settings,
  /// counts by pipeline state, problem files by class, sizes, health checks and recent
  /// runs. It names no file and no folder.
  @async
  String diagnosticsReport();

  /// Health checks and recent background runs; changes outside the app, so ask on resume.
  @async
  ReliabilityMessage reliability();

  /// Opens a system settings page; false when none could be opened.
  bool openSystemSettings(SystemSettingsPage page);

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
