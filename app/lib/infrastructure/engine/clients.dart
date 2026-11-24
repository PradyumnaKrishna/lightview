// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/activity.dart';
import '../../domain/models/album.dart';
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
import '../../domain/models/people.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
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

  /// Empty when no consent is needed. Otherwise ask, and pass the answer as the action's
  /// `onMobileData`; a yes lasts until that work ends or the day does.
  Future<Set<DataKind>> mobileConsentNeeded(NowAction action);
}

/// Drive sign-in and the library's folders.
abstract interface class SourcesClient {
  Future<Outcome<void>> checkNow({bool onMobileData = false});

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

  /// For a folder that moved: its photos stay, and the next walk matches them at the new place.
  Future<AddFolderResult> reconnectFolder(int sourceId, PickableFolder folder, Encryption encryption);

  /// The library folders, as added.
  Future<List<LibraryFolder>> libraryFolders();

  /// Renames it on every device; the folder in Drive keeps its name.
  Future<RenameFolderResult> renameFolder(int id, String name);

  Future<List<LibraryOnlyFolder>> notShownFolders();

  Future<ShowFolderResult> showFolder(String key);

  /// [path] is "" for the library folder itself.
  Future<List<Subfolder>> subfolders(int folderId, String path);

  /// Hiding takes the files directly in it out of the library; nothing is deleted or marked
  /// missing, and the folders inside keep their own choice.
  Future<ShowSubfolderResult> showSubfolder(int folderId, String path, {required bool shown, bool everywhere = false});

  /// With [fromLibrary], removes it on every device. Nothing in Drive changes.
  Future<RemoveFolderResult> removeFolder(int id, {required bool fromLibrary});

  Future<int> resolveHeldSweep(int folderId, {required bool hide});

  Future<Outcome<void>> indexFolder(int folderId, {bool onMobileData = false});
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

  /// Ignored files are left out; 0 when none was left to try.
  Future<int> retryProblems(ProblemGroup group, {Set<String>? ids});

  Future<void> ignoreProblems(ProblemGroup group, {Set<String>? ids, bool ignored = true});

  Future<Outcome<void>> fixCheck(CheckKind kind, {bool onMobileData = false});

  /// Silences a check, or with [ignored] false alerts again.
  Future<void> ignoreCheck(CheckKind kind, {required bool ignored});

  Future<List<RepairOffer>> repairs(RepairTarget target);

  Future<int> repair(RepairTarget target, Set<String> ids);
}

/// The phone and the app's own state: the screen lock, storage, background runs, activity.
abstract interface class DeviceClient {
  /// Each destination arrives once.
  Stream<Destination> navigation();

  /// What each preview setting would cost.
  Future<List<PreviewEstimate>> previewEstimates();

  /// Ignores the charging rule, not the daily limit.
  Future<Outcome<void>> downloadPreviewsNow({bool onMobileData = false});

  /// Space used on the phone, by part.
  Future<StorageUse> storage();

  /// Empties the original cache; returns the bytes freed.
  Future<int> clearOriginalCache();

  Future<String> appVersion();

  /// The report names no file, folder or device.
  Future<void> shareDiagnostics(String preface);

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
  /// Whether the backup passphrase is set: encrypted backups need it.
  Future<bool> hasPassphrase();

  /// Kept only once [setPassphrase] is called.
  Future<String> newPassphrase();

  /// The text is kept only within two minutes of the screen lock passing, so call this right
  /// after [DeviceClient.authenticate]. False means the key is set but can't be shown here.
  Future<bool> setPassphrase();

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

  /// Nothing here is replaced. Refused, changing nothing, when the file changed since it was
  /// inspected.
  Future<Restore> restore(PickedFile file, {String? passphrase});

  /// `total` is 0 when the size isn't known.
  Stream<({int read, int total})> restoreProgress();
}

/// Keeping the user's choices (favorites, archive, hidden, albums) in step across the
/// library's devices through Light View's hidden folder in Drive.
abstract interface class SyncClient {
  /// Whether sync is on, when it last finished, its problem and a run's progress: now,
  /// then each change, pushed by the engine. One listener at a time: `syncStatusProvider`.
  Stream<SyncStatus> syncStatus();

  /// Returns once joined; the first sync then runs in the background.
  Future<TurnOn> turnOn({String? passphrase});

  Future<void> turnOff();

  Future<SyncStatus> syncNow({bool onMobileData = false});

  Future<void> cancelSync();

  Future<Devices> devices();

  /// May replace the library's key under a new recovery key, kept only shortly after the screen
  /// lock passed: call right after [DeviceClient.authenticate].
  Future<RemoveDevice> removeDevice(String stream);

  Future<void> cancelIntent(int id);

  /// Returns at once; the deletion runs as a [SyncIntentKind.deleteAll] intent. Nothing else in
  /// Drive changes. Asked again while one is under way or failed, that one is retried.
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

/// The user's smart features on this phone.
abstract interface class SmartFeaturesClient {
  /// Every feature now, then after each change: a download's progress at each whole percent.
  Stream<List<SmartFeature>> features();

  /// Records that the user accepted [feature]'s model licence on this phone.
  Future<void> acceptLicence(Feature feature);

  /// Runs as the user's own work, which goes on when the app leaves; joins one already under way.
  Future<void> download(Feature feature);

  /// Cancels [feature]'s download, if one runs; nothing of it is kept.
  Future<void> cancelDownload(Feature feature);

  /// Removes [feature]'s models and what they found; the user's choices stay. False while
  /// it downloads.
  Future<bool> remove(Feature feature);

  /// Forgets what [feature] found and finds it again from the previews on the phone, with
  /// no downloads; the user's choices stay. False while it downloads or isn't on.
  Future<bool> analyseAgain(Feature feature);
}

/// People: who is in the user's photos, found on the phone, and the
/// user's changes, which sync and are backed up.
abstract interface class PeopleClient {
  /// Everyone now, then after each change: named people first, then the rest, each by most
  /// photos; hidden people included and marked.
  Stream<List<Person>> people();

  /// Groups that may be [personId], most alike first, at most 20: Review's questions.
  Future<List<Suggestion>> suggestions(String personId);

  Future<PersonOutcome> answer(String id, {required List<Face> yes, required List<Face> no});

  Future<List<String>> candidates(Face face);

  /// [personId]'s faces in the parts grouping holds together, largest first: Split's rows.
  Future<List<List<Face>>> parts(String personId);

  /// [personId]'s faces, clearest first, to choose a cover from.
  Future<List<Face>> personFaces(String personId);

  /// None for a hidden item.
  Future<List<FaceInItem>> facesIn(String itemId);

  /// The path of [face]'s round picture; null while its photo has no kept preview.
  Future<String?> faceImage(Face face);

  /// Names [id]; an empty [name] takes the name away.
  Future<PersonOutcome> rename(String id, String name);

  Future<PersonOutcome> setHidden(String id, bool hidden);

  Future<PersonOutcome> setCover(String id, Face face);

  Future<PersonOutcome> decide(String id, List<Face> faces, {required bool confirmed});

  Future<PersonOutcome> removeItems(String id, Set<String> itemIds);

  /// A new person of [faces], named [name].
  Future<PersonOutcome> newPerson(List<Face> faces, String name);

  Future<void> ignoreFace(Face face, {required bool ignored});

  /// Merges [others] into [into]: their faces, and a name when [into] has none, go to [into].
  Future<PersonOutcome> merge(String into, List<String> others);

  /// Takes back the merge or Review answer whose [PersonDone.undo] is [undo].
  Future<void> undo(int undo);
}
