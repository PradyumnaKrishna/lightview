// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/activity.dart';
import '../../domain/models/album.dart';
import '../../domain/models/background_run.dart';
import '../../domain/models/backup.dart';
import '../../domain/models/drive_folders.dart';
import '../../domain/models/export.dart';
import '../../domain/models/health.dart';
import '../../domain/models/item_details.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../domain/models/sync.dart';

// What the UI asks of the engine, one interface per concern, as the Pigeon files split it:
// queries, commands with typed outcomes and
// change streams. The Pigeon* classes speak to the engine; [FakeEngine] serves tests.

/// The library as the timeline, grids, albums, folders and search read it, and its state.
abstract interface class LibraryClient {
  Stream<LibraryStatus> status();

  Future<List<LibraryDay>> days(Scope scope);

  /// [from] is included and [until] excluded; days are wall-clock dates in UTC fields.
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until);

  Future<List<AlbumSummary>> albums();

  /// At most 200.
  Future<List<Facet>> places();

  Future<List<Facet>> cameras();

  Future<List<int>> years();

  /// Null for no items.
  Future<SelectionSummary?> summary(Set<String> ids);
}

/// Opening items in the viewer, their originals, saving and sharing: the user's reads.
abstract interface class ViewerClient {
  /// Downloads the original when it isn't cached.
  Future<Opened> viewOriginal(String itemId);

  Future<ExportOutcome> save(Set<String> ids);

  Future<ExportOutcome> share(Set<String> ids, {required bool originals});

  /// Stops the share or save under way, if any.
  Future<void> cancelExport();

  Stream<ExportProgress> exportProgress();

  /// Opens [itemId] in the viewer, downloading its preview when none is kept: the user's read.
  Future<Opened> open(String itemId);

  /// What is known about [itemId], from the phone alone; null once it is gone.
  Future<ItemDetails?> details(String itemId);
}

/// The user's marks and albums.
abstract interface class ChoicesClient {
  /// [changed] is exactly what Undo must reverse; [notReady] items have no details yet and stayed
  /// as they were.
  Future<({Set<String> changed, Set<String> notReady})> setMark(Set<String> ids, Mark mark, {required bool on});

  /// [notReady] items have no details yet and were left out.
  Future<({AlbumChange change, Set<String> notReady})> addToAlbum(String albumId, Set<String> ids);

  Future<AlbumChange> removeFromAlbum(String albumId, Set<String> ids);

  /// Null when the engine refused the name (1–100 characters once trimmed).
  Future<String?> createAlbum(String name);

  Future<AlbumChange> renameAlbum(String id, String name);

  Future<AlbumChange> deleteAlbum(String id);

  /// A null [itemId] goes back to the newest item.
  Future<AlbumChange> setAlbumCover(String id, String? itemId);
}

/// The engine's settings.
abstract interface class SettingsClient {
  Stream<AppSettings> settings();

  Future<void> updateSettings(SettingChange change);
}

/// Drive sign-in and the library's folders.
abstract interface class SourcesClient {
  /// Starts checking the folders for new photos now; fails signed out or offline.
  Future<Outcome<void>> checkNow();

  /// The signed-in Google account, or null when signed out.
  Future<String?> account();

  Future<SignIn> signIn();

  Future<void> signOut();

  Future<String?> cryptRemote();

  Future<CryptImport> importCrypt();

  Future<Browse> browseTop(Encryption encryption);

  Future<Browse> browse(String id, Encryption encryption);

  /// Browses the folder a pasted Drive link names.
  Future<Browse> browseLink(String link, Encryption encryption);

  Future<AddFolderResult> addFolder(PickableFolder folder, Encryption encryption);

  /// Points library folder [sourceId] at Drive [folder]: for a folder that moved, or one
  /// restored from the app's earlier versions. Its photos stay; the next walk matches them at the new place.
  Future<AddFolderResult> reconnectFolder(int sourceId, PickableFolder folder, Encryption encryption);

  /// The library folders, as added.
  Future<List<LibraryFolder>> libraryFolders();

  /// Names library folder [id] [name] on every device; the folder in Drive keeps its name.
  /// False when no such folder is in the library.
  Future<bool> renameFolder(int id, String name);

  Future<List<LibraryOnlyFolder>> notShownFolders();

  Future<ShowFolderResult> showFolder(String key);

  /// [path] is "" for the library folder itself.
  Future<List<Subfolder>> subfolders(int folderId, String path);

  /// Shows folder [path] of library folder [folderId], here and everywhere it was hidden,
  /// or hides it on this phone, or with [everywhere] on every device ([Subfolder.byId]):
  /// the files directly in it leave the library and are read no further until shown again,
  /// and the folders inside keep their own choice. Nothing is deleted or marked missing.
  Future<void> showSubfolder(int folderId, String path, {required bool shown, bool everywhere = false});

  /// With [fromLibrary], removes it on every device. Nothing in Drive changes.
  Future<RemoveFolderResult> removeFolder(int id, {required bool fromLibrary});

  Future<int> resolveHeldSweep(int folderId, {required bool hide});

  /// Lists library folder [folderId] again, retrying the folders it couldn't list.
  Future<Outcome<void>> indexFolder(int folderId);
}

/// Library health and repairs.
abstract interface class HealthClient {
  /// Library health's top level: checks, held sweeps, unlisted folders, problem counts.
  Future<HealthReport> health();

  Future<List<ProblemFile>> problems(ProblemGroup group);

  /// The user's hidden files are only counted, in `hidden`.
  Future<({List<GoneFile> files, int hidden})> gone({int? folderId});

  /// Never touches Drive or the user's choices.
  Future<GoneDeletion> deleteGone(Set<int> ids);

  /// Tries [group]'s files again, or only [ids] among them; gives how many will be
  /// tried (ignored files are left out).
  Future<Outcome<int>> retryProblems(ProblemGroup group, {Set<String>? ids});

  Future<void> ignoreProblems(ProblemGroup group, {Set<String>? ids, bool ignored = true});

  /// Starts the engine's fix for [kind] (an Android settings page, a run now).
  Future<Outcome<void>> fixCheck(CheckKind kind);

  /// Silences a check, or with [ignored] false alerts again.
  Future<void> ignoreCheck(CheckKind kind, {required bool ignored});

  Future<List<RepairOffer>> repairs(RepairTarget target);

  /// Runs the offers [ids] for [target] as one job, shown in Activity.
  Future<Outcome<void>> repair(RepairTarget target, Set<String> ids);
}

/// The phone and the app's own state: the screen lock, storage, background runs, activity.
abstract interface class DeviceClient {
  /// Each destination arrives once.
  Stream<Destination> navigation();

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

  Future<String> appVersion();

  /// A plain-text report for sharing, naming no file or folder.
  Future<String> diagnostics();

  /// Opens Android's share sheet with [text] as plain text.
  Future<void> shareText(String text);

  /// What work is doing now, then each change, pushed while listened to. One listener at
  /// a time (the engine's channel has one): `activityProvider` shares it.
  Stream<ActivitySnapshot> activity();

  Future<AuthOutcome> authenticate(String reason);

  /// Copies [text] marked sensitive, cleared from the clipboard after a minute.
  Future<void> copySecret(String text);

  Future<void> setSecureScreen({required bool on});
}

/// Backups and restoring them.
abstract interface class BackupClient {
  /// Where backups are saved, as the user would recognise it.
  Future<String> backupFolder();

  /// Whether the backup passphrase is set: encrypted backups need it.
  Future<bool> hasPassphrase();

  /// Kept only once [setPassphrase] is called.
  Future<String> newPassphrase();

  /// Makes the passphrase [newPassphrase] gave last the backup passphrase, kept on this
  /// phone, once the user saw it; while sync is on, Drive's key is wrapped with it too, so
  /// new devices join with it. Only a passphrase the engine made is ever set.
  Future<void> setPassphrase();

  /// Whether this device knows its recovery key, without reading it (no unlock needed).
  Future<bool> passphraseKnown();

  /// Readable only for two minutes after the screen lock passed: call right after
  /// [DeviceClient.authenticate].
  Future<PassphraseRead> passphrase();

  /// Uncompressed.
  Future<Map<BackupLevel, int>> backupSizes();

  /// [encrypt] needs a passphrase set first. The last event says where it was saved or why it
  /// failed.
  Stream<BackupEvent> backUp(BackupLevel level, {required bool encrypt});

  /// Lets the user pick a file to restore.
  Future<Outcome<PickedFile>> pickRestoreFile();

  /// [passphrase] opens a file this phone has no key for.
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase});

  /// Merges the backup in [file] into this phone: nothing here is replaced, and no restart
  /// is needed. Fails, changing nothing, when the file changed since it was inspected.
  Future<Outcome<RestoreReport>> restore(PickedFile file, {String? passphrase});

  /// `total` is 0 when the size isn't known.
  Stream<({int read, int total})> restoreProgress();
}

/// Keeping the user's choices (favorites, archive, hidden, albums) in step across the
/// library's devices through Light View's hidden folder in Drive.
abstract interface class SyncClient {
  /// Whether sync is on, when it last finished, its problem and a run's progress: now,
  /// then each change, pushed by the engine. One listener at a time: `syncStatusProvider`.
  Stream<SyncStatus> syncStatus();

  /// Asks for Google's leave to use the hidden folder (once), then joins or starts the
  /// library's data with this phone's passphrase key, or with [passphrase] (the library's,
  /// once [TurnOnNeedsPassphrase] asked for it). Returns once joined; the first sync then
  /// runs in the background, its progress in [syncStatus]. While on, [passphrase] also
  /// takes up a passphrase changed on another device ([SyncProblem.passphraseChanged]).
  Future<TurnOn> turnOn({String? passphrase});

  Future<void> turnOff();

  /// Syncs now; the status it ended in.
  Future<SyncStatus> syncNow();

  Future<void> cancelSync();

  /// Asks for a dated copy in Drive now, whatever the schedule; it is made after anything
  /// waiting to go up.
  Future<void> backUpNow();

  Future<Devices> devices();

  /// Removes device [stream] from the library: its entry and dated copies in Drive are
  /// deleted. Null once removed, else why not.
  Future<SyncProblem?> removeDevice(String stream);

  /// Every device's dated copies in Drive, newest first; none while sync is off here.
  Future<List<SyncCopy>> copies();

  /// Restores from copy [id]: its choices merged now (nothing made since is undone), its
  /// photo data fetched for listed files in the background. Null once started, else why not.
  Future<SyncProblem?> restoreCopy(String id);

  /// Makes the choices what copy [id] says, by new changes that sync. Null once done, else why not.
  Future<SyncProblem?> revertChoices(String id);

  /// Asks for Google's leave for Light View's folder, then deletes everything Light View
  /// keeps in Drive (the choices and the device list) and turns sync off here: the way
  /// out when the passphrase is lost. Nothing else in Drive and no choice on this phone
  /// changes. After [DeleteDriveDataFailed], calling again deletes what is left.
  Future<DeleteDriveData> deleteDriveData();

  /// Null when Drive can't be asked now.
  Future<DriveSpace?> driveSpace();

  /// Null when Drive can't be read (no access to the folder yet, or offline).
  Future<bool?> driveDataExists();

  /// Never shows Google's consent screen: false when consent was never given, null when Drive
  /// can't be reached.
  Future<bool?> findDriveData();
}

/// Where the app is asked to go.
enum Destination { activity, health, backup }

/// What asking for the device credential gave.
enum AuthOutcome { passed, failed, unavailable }
