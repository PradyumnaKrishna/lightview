// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:typed_data';

import '../../domain/models/activity.dart';
import '../../domain/models/backup.dart';
import '../../domain/models/drive_folders.dart';
import '../../domain/models/export.dart';
import '../../domain/models/health.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/people.dart';
import '../../domain/models/photo_search.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../domain/models/storage_use.dart';
import '../../domain/models/sync.dart';
import '../../domain/models/trash_move.dart';
import '../../domain/models/viewer_item.dart';

abstract interface class LibraryClient {
  Stream<LibraryStatus> status();

  /// Android's thumbnail of a phone item, JPEG at about [side] pixels; null when it has none.
  Future<Uint8List?> phoneThumbnail(String itemId, int side);

  /// The file of a photo in Android's trash; null when it is gone.
  Future<Uint8List?> trashedPhoto(String itemId);

  /// Moves the phone's own among [ids] to Android's trash, back, or from there deletes them for good, after Android's
  /// dialog; the others are left.
  /// How many moved; 0 when the user said no.
  Future<int> moveToTrash(Set<String> ids, TrashMove move);

  /// The phone's items in Android's trash, the next to be deleted first.
  Future<List<MediaItem>> trashed();

  Future<List<LibraryDay>> days(LibraryScope scope);

  /// Whole days covering at least the [items] newest items: a fast start for [days].
  Future<List<LibraryDay>> newestDays(int items);

  /// [from] is included and [until] excluded; days are wall-clock dates in UTC fields.
  Future<List<MediaItem>> itemsBetween(LibraryScope scope, DateTime from, DateTime until);

  /// Null for no items.
  Future<SelectionSummary?> summary(Set<String> ids);

  /// In [ids]' order, leaving out items hidden or gone since.
  Future<List<MediaItem>> itemsOf(List<String> ids, {Set<SearchCollection> within = const {}});
}

abstract interface class SearchClient {
  /// Words fill the filters their names belong to, unless declined; the rest match names, and what
  /// is in a photo once Photo search is ready. May wait seconds for the text tower to open; a later
  /// request stops it. A search that fails answers [SearchAnswer.cantLoad], and so does one a later
  /// request stopped, whose answer means nothing: drop it.
  Future<SearchAnswer> search(SearchRequest request);

  /// Stops the search still running, if any: its answer is no longer wanted.
  void cancelSearch();

  /// Names the words being typed may be heading for, best first; none when the engine can't say.
  Future<List<SearchSuggestion>> suggest(String text);

  /// Readies Photo search for a search soon, when it is ready; nothing otherwise.
  void prepareSearch();

  /// At most 200.
  Future<List<PickCount>> places();

  Future<List<CameraCount>> cameras();

  /// Every year with photos, the newest first, each with the item that stands for it.
  Future<List<({int year, String itemId})>> years();

  /// The days of the photos [chosen] holds, by date.
  Future<List<LibraryDay>> days(List<Clause> chosen);

  /// The IDs of the photos [chosen] holds from [from] until [until] (excluded), as
  /// [LibraryClient.itemsBetween] orders them; [LibraryClient.itemsOf] reads them.
  Future<List<String>> between(List<Clause> chosen, DateTime from, DateTime until);
}

abstract interface class ViewerClient {
  /// Downloads the original when it isn't cached.
  Future<Opened> viewOriginal(String itemId);

  Future<ExportOutcome> save(Set<String> ids);

  Future<ExportOutcome> share(Set<String> ids, {required bool originals});

  Future<void> cancelExport();

  Stream<ExportProgress> exportProgress();

  /// Without [fetch], a preview that isn't kept gives [NotKept] and nothing is downloaded.
  Future<ViewerItem> open(String itemId, {bool fetch = true});
}

abstract interface class ChoicesClient {
  /// [changed] is exactly what Undo must reverse; [notReady] items have no details yet and stayed
  /// as they were.
  Future<({Set<String> changed, Set<String> notReady})> setMark(Set<String> ids, Mark mark, {required bool on});
}

abstract interface class SettingsClient {
  Stream<AppSettings> settings();

  Future<void> updateSettings(SettingChange change);

  /// Empty when no consent is needed. Otherwise ask, and pass the answer as the action's
  /// `onMobileData`; a yes lasts until that work ends or the day does.
  Future<Set<DataKind>> mobileConsentNeeded(NowAction action);
}

abstract interface class SourcesClient {
  Future<Outcome<void>> checkNow({bool onMobileData = false});

  /// Those signed in first, then those only folders still name.
  Future<List<DriveAccount>> accounts();

  /// A file with the account's Google picture; null while it has none.
  Future<String?> accountPhoto(String email);

  /// The user's own Google client's ID; null until one is set.
  Future<String?> googleClient();

  Future<ClientImport> importGoogleClient();

  /// False when [id] isn't a Google client ID.
  Future<bool> setGoogleClient(String id, String secret);

  /// Signs out too.
  Future<void> forgetGoogleClient();

  /// Adds [account], or without one the account the user picks on Google's page.
  Future<SignIn> signIn({String? account});

  /// Blank goes back to the email.
  Future<void> renameAccount(String email, String label);

  Future<void> signOut(String email);

  /// Takes its folders out of the library on every device, and signs it out.
  Future<void> removeAccount(String email);

  /// Keeps every crypt remote of an rclone.conf the user picks.
  Future<CryptImport> importCrypt();

  /// Opens an encrypted library folder with another imported config, once it reads the folder's files.
  Future<ReplaceCrypt> replaceCrypt(int folderId, CryptRemote remote);

  /// [crypt] browses decrypted, null plain; so for the calls below.
  Future<Browse> browseTop(String account, CryptRemote? crypt);

  Future<Browse> browse(String account, String id, CryptRemote? crypt);

  Future<Browse> browseLink(String account, String link, CryptRemote? crypt);

  Future<AddFolderResult> addFolder(String account, PickableFolder folder, CryptRemote? crypt);

  /// For a folder that moved: its photos stay, and the next walk matches them at the new place, read through [account].
  Future<AddFolderResult> reconnectFolder(int sourceId, String account, PickableFolder folder, CryptRemote? crypt);

  Future<List<LibraryFolder>> libraryFolders();

  Future<PhoneAccess> phoneAccess();

  /// Android's dialog, or the app's settings once Android no longer asks. With partial access it
  /// lets the user pick more photos.
  Future<PhoneAccess> askForPhotos();

  /// This phone's photos, in the library here only; listed as soon as Android lets the app read them.
  Future<AddFolderResult> addPhone();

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
  Future<void> removeFolder(int id, {required bool fromLibrary});

  Future<int> resolveHeldSweep(int folderId, {required bool hide});

  Future<Outcome<void>> indexFolder(int folderId, {bool onMobileData = false});
}

abstract interface class HealthClient {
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

  Future<void> ignoreCheck(CheckKind kind, {required bool ignored});

  Future<List<RepairOffer>> repairs(Set<String> itemIds);

  Future<int> repair(Set<String> itemIds, Set<String> ids);
}

abstract interface class DeviceClient {
  /// Each destination arrives once.
  Stream<Destination> navigation();

  Future<List<PreviewEstimate>> previewEstimates();

  /// Ignores the charging rule, not the daily limit.
  Future<Outcome<void>> downloadPreviewsNow({bool onMobileData = false});

  Future<StorageUse> storage();

  Future<int> clearOriginalCache();

  Future<String> appVersion();

  /// False when no browser could open it.
  Future<bool> openWebPage(String url);

  /// The report names no file, folder or device.
  Future<void> shareDiagnostics(String preface);

  /// One listener at a time (the engine's channel has one): `activityProvider` shares it.
  Stream<ActivitySnapshot> activity();

  Future<AuthOutcome> authenticate(String reason);

  /// Copies [text] marked sensitive, cleared from the clipboard after a minute.
  Future<void> copySecret(String text);

  Future<void> setSecureScreen({required bool on});
}

abstract interface class BackupClient {
  Future<bool> hasPassphrase();

  /// Kept only once [setPassphrase] is called.
  Future<String> newPassphrase();

  /// The text is kept only within two minutes of the screen lock passing, so call this right
  /// after [DeviceClient.authenticate]. False means the key is set but can't be shown here.
  Future<bool> setPassphrase();

  /// Needs no unlock, unlike [passphrase].
  Future<bool> passphraseKnown();

  /// Readable only for two minutes after the screen lock passed: call right after
  /// [DeviceClient.authenticate].
  Future<PassphraseRead> passphrase();

  /// Uncompressed.
  Future<Map<BackupLevel, int>> backupSizes();

  /// [encrypt] needs a passphrase set first. The last event says where it was saved or why it
  /// failed.
  Stream<BackupEvent> backUp(BackupLevel level, {required bool encrypt});

  /// The backup under way then ends in [BackupCancelled], unless it was as good as done.
  Future<void> cancelBackUp();

  Future<Outcome<PickedFile>> pickRestoreFile();

  /// [passphrase] opens a file this phone has no key for.
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase});

  /// Nothing here is replaced. Refused, changing nothing, when the file changed since it was
  /// inspected.
  Future<Restore> restore(PickedFile file, {String? passphrase});

  /// `total` is 0 when the size isn't known.
  Stream<({int read, int total})> restoreProgress();
}

abstract interface class SyncClient {
  /// One listener at a time: `syncStatusProvider`.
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

enum Destination { activity, health, backup }

enum AuthOutcome { passed, failed, unavailable }

abstract interface class SmartFeaturesClient {
  Stream<List<SmartFeature>> features();

  /// Runs as the user's own work, which goes on when the app leaves; joins one already under way.
  Future<void> download(Feature feature);

  Future<void> cancelDownload(Feature feature);

  /// False while it downloads.
  Future<bool> remove(Feature feature);
}

abstract interface class PeopleClient {
  /// Carries where people moved, so a page opened under an old ID finds its person.
  Stream<PeopleShown> people();

  Future<List<Suggestion>> suggestions(String personId);

  Future<List<Question>> questions();

  Future<PersonOutcome> answer(String id, {required List<Face> yes, required List<Face> no});

  Future<List<String>> candidates(Face face);

  Future<List<Face>> personFaces(String personId);

  /// None for a hidden item.
  Future<List<FaceInItem>> facesIn(String itemId);

  /// Null while its photo has no kept preview.
  Future<String?> faceImage(Face face);

  /// An empty [name] takes the name away; a group becomes a person of all its faces.
  Future<PersonOutcome> rename(String id, String name);

  Future<PersonOutcome> setHidden(String id, bool hidden);

  Future<PersonOutcome> setCover(String id, Face face);

  Future<PersonOutcome> decide(String id, List<Face> faces, {required bool confirmed});

  Future<PersonOutcome> removeItems(String id, Set<String> itemIds);

  Future<PersonOutcome> newPerson(List<Face> faces, String name);

  Future<void> ignoreFace(Face face, {required bool ignored});

  /// [into] keeps its name, else takes the first of [others]'.
  Future<PersonOutcome> merge(String into, List<String> others);

  Future<void> undo(int undo);

  Future<ContactsAccess> contactsAccess();

  Future<ContactsAccess> askForContacts();

  /// Names are never kept.
  Future<List<String>> contactNames(String query, int limit);
}
