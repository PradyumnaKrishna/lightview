// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/activity.dart';
import '../../domain/models/album.dart';
import '../../domain/models/background_run.dart';
import '../../domain/models/backup.dart';
import '../../domain/models/drive_folders.dart';
import '../../domain/models/folder_entry.dart';
import '../../domain/models/health.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';

/// Everything the UI asks of the engine. The real implementation speaks the Pigeon
/// contract; [FakeEngine] serves generated data until then, and in tests.
///
/// It grows one screen at a time, with only what a built screen needs, in the shape of
/// contract v2: queries, commands with typed outcomes,
/// change streams, and tickets for cancellable reads.
abstract interface class EngineClient {
  /// The library's state now, then each change.
  Stream<LibraryStatus> status();

  /// The settings now, then each change.
  Stream<AppSettings> settings();

  /// Changes one setting; the engine applies it and the stream echoes the result.
  Future<void> updateSettings(SettingChange change);

  /// Starts checking the folders for new photos now; fails signed out or offline.
  Future<Outcome<void>> checkNow();

  /// What each preview setting would cost.
  Future<List<PreviewEstimate>> previewEstimates();

  /// Downloads the pending previews now, ignoring the charging rule, within the limit.
  Future<Outcome<void>> downloadPreviewsNow();

  /// Space used on the phone, by part.
  Future<StorageUse> storage();

  /// Empties the original cache; returns the bytes freed.
  Future<int> clearOriginalCache();

  /// Recent background runs, newest first.
  Future<List<BackgroundRun>> runs();

  /// The app's version and build, as "1.0.0 (12)".
  Future<String> appVersion();

  /// A plain-text report for sharing, naming no file or folder.
  Future<String> diagnostics();

  /// The signed-in Google account, or null when signed out.
  Future<String?> account();

  /// Signs in with Google through the system account picker: read-only Drive access.
  Future<Outcome<String>> signIn();

  /// Signs out; the library stays on the phone.
  Future<void> signOut();

  /// The crypt remote kept from `rclone.conf`, or null when none is.
  Future<String?> cryptRemote();

  /// Lets the user pick `rclone.conf` and keeps its crypt section.
  Future<CryptImport> importCrypt();

  /// Where picking starts: My Drive, or the crypt remote's own folder.
  Future<Browse> browseTop(Encryption encryption);

  Future<Browse> browse(String id, Encryption encryption);

  /// Browses the folder a pasted Drive link names.
  Future<Browse> browseLink(String link, Encryption encryption);

  /// Adds a folder to the library after listing it once.
  Future<AddFolderResult> addFolder(PickableFolder folder, Encryption encryption);

  /// The library folders, as added.
  Future<List<LibraryFolder>> libraryFolders();

  /// Removes library folder [id]'s catalog entries from this phone; nothing in Drive
  /// changes, and favorites and albums come back if it is added again.
  Future<RemoveFolderResult> removeFolder(int id);

  /// Library health's top level: checks, held sweeps, unlisted folders, problem counts.
  Future<HealthReport> health();

  /// The visible files in [group], newest problem first.
  Future<List<ProblemFile>> problems(ProblemGroup group);

  /// Tries [group]'s files again, or only [ids] among them; gives how many will be
  /// tried (ignored files are left out).
  Future<Outcome<int>> retryProblems(ProblemGroup group, {Set<String>? ids});

  /// Silences [group]'s files, or only [ids]; with [ignored] false, alerts again.
  Future<void> ignoreProblems(ProblemGroup group, {Set<String>? ids, bool ignored = true});

  /// The user's answer to library folder [folderId]'s held sweep: hide the missing
  /// files, or keep them shown; gives how many were hidden.
  Future<int> resolveHeldSweep(int folderId, {required bool hide});

  /// Lists library folder [folderId] again, retrying the folders it couldn't list.
  Future<Outcome<void>> indexFolder(int folderId);

  /// Starts the engine's fix for [kind] (an Android settings page, a run now).
  Future<Outcome<void>> fixCheck(CheckKind kind);

  /// Silences a check, or with [ignored] false alerts again.
  Future<void> ignoreCheck(CheckKind kind, {required bool ignored});

  /// A plain-text report of the problems, hidden files left out.
  Future<String> healthReport();

  /// What work is doing now, while listened to.
  Stream<ActivitySnapshot> activity();

  /// Where backups are saved, as the user would recognise it.
  Future<String> backupFolder();

  /// Lets the user pick the backup folder; gives its name.
  Future<Outcome<String>> chooseBackupFolder();

  /// What each kind of backup would take, in bytes.
  Future<Map<BackupKind, int>> backupSizes();

  /// Saves a backup to the backup folder, never into the cloud; the last event says
  /// where it was saved or why it failed.
  Stream<BackupEvent> backUp(BackupKind kind);

  /// Lets the user pick a file to restore.
  Future<Outcome<PickedFile>> pickRestoreFile();

  /// Reads what [file] is, changing nothing.
  Future<RestoreFile> inspect(PickedFile file);

  /// Merges a choices file into the library.
  Future<Outcome<ChoicesReport>> importChoices(PickedFile file);

  /// Prepares a full backup to replace the library at the next start; on failure
  /// nothing changed.
  Future<Outcome<void>> stageRestore(PickedFile file);

  /// Restarts the app, finishing a staged restore.
  Future<void> restart();

  /// The repairs that apply to [target], each with its cost; empty when none does.
  Future<List<RepairOffer>> repairs(RepairTarget target);

  /// Runs the offers [ids] for [target] as one job, shown in Activity.
  Future<Outcome<void>> repair(RepairTarget target, Set<String> ids);

  /// Days that have items in [scope], newest first.
  Future<List<LibraryDay>> days(Scope scope);

  /// [scope]'s items captured on days from [from] (included) to [until] (excluded),
  /// newest first. Days are wall-clock dates in UTC fields.
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until);

  /// Albums, most recently changed first.
  Future<List<AlbumSummary>> albums();

  /// Towns with visible items, most items first, at most 200: search's Place filter.
  Future<List<Facet>> places();

  /// Cameras with visible items, most items first: search's Camera filter.
  Future<List<Facet>> cameras();

  /// Years with visible items, newest first: search's "In 2024" dates.
  Future<List<int>> years();

  /// The folders directly inside [path] ("" for the library folder), by name.
  Future<List<FolderEntry>> folders(String path);

  /// Creates an empty album named [name] (1–100 characters); returns its ID.
  Future<String> createAlbum(String name);

  Future<void> renameAlbum(String id, String name);

  /// Deletes the album; its photos stay in the library.
  Future<void> deleteAlbum(String id);

  /// Shows [itemId] on the album's cover, or with null its newest item again.
  Future<void> setAlbumCover(String id, String? itemId);

  /// Asks for the device credential (biometrics or the screen lock), explaining [reason].
  Future<AuthOutcome> authenticate(String reason);

  /// Blocks screenshots and the recent-apps preview while [on].
  Future<void> setSecureScreen({required bool on});

  /// What the items [ids] hold, for the selection sheet; null for none.
  Future<SelectionSummary?> summary(Set<String> ids);
}

/// What asking for the device credential gave.
enum AuthOutcome { passed, failed, unavailable }
