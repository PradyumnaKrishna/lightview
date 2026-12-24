// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import 'cause.dart';
import 'clients.dart';
import 'pigeon/accounts.g.dart' as accounts_api;
import 'pigeon/google_client.g.dart' as client;
import 'pigeon/sources.g.dart' as pigeon;

class PigeonSources implements SourcesClient {
  final _api = pigeon.SourcesApi();
  final _accounts = accounts_api.AccountsApi();
  final _client = client.GoogleClientApi();

  @override
  Future<List<DriveAccount>> accounts() async => [
    for (final a in await _accounts.accounts()) (email: a.email, label: a.label, signedIn: a.signedIn),
  ];

  @override
  Future<String?> accountPhoto(String email) => _accounts.accountPhoto(email);

  @override
  Future<String?> googleClient() => _client.googleClient();

  @override
  Future<ClientImport> importGoogleClient() async => switch (await _client.importGoogleClient()) {
    client.ClientImportMessage.imported => ClientImport.imported,
    client.ClientImportMessage.notDesktop => ClientImport.notDesktop,
    client.ClientImportMessage.unreadable => ClientImport.unreadable,
    client.ClientImportMessage.cancelled => ClientImport.cancelled,
  };

  @override
  Future<bool> setGoogleClient(String id, String secret) => _client.setGoogleClient(id, secret);

  @override
  Future<void> forgetGoogleClient() => _client.forgetGoogleClient();

  @override
  Future<SignIn> signIn({String? account}) async => switch (await _accounts.signIn(account)) {
    accounts_api.SignedInMessage(:final email) => SignedIn(email),
    accounts_api.SignInNoClientMessage() => const SignInNoClient(),
    accounts_api.SignInClientRefusedMessage() => const SignInClientRefused(),
    accounts_api.SignInCancelledMessage() => const SignInCancelled(),
    accounts_api.SignInFailedMessage(:final cause) => SignInFailed(causeOf(cause)),
  };

  @override
  Future<void> renameAccount(String email, String label) => _accounts.renameAccount(email, label);

  @override
  Future<void> signOut(String email) => _accounts.signOut(email);

  @override
  Future<void> removeAccount(String email) => _accounts.removeAccount(email);

  @override
  Future<CryptImport> importCrypt() async => switch (await _api.importCrypt()) {
    pigeon.CryptImportedMessage(:final remotes) => CryptImported([for (final r in remotes) _remote(r)]),
    pigeon.CryptUnusableMessage(:final problem, :final encoding) => CryptUnusable(switch (problem) {
      pigeon.CryptProblemMessage.fileUnreadable => CryptProblem.fileUnreadable,
      pigeon.CryptProblemMessage.encryptedConfig => CryptProblem.encryptedConfig,
      pigeon.CryptProblemMessage.noCryptRemote => CryptProblem.noCryptRemote,
      pigeon.CryptProblemMessage.noPassword => CryptProblem.noPassword,
      pigeon.CryptProblemMessage.unknownNameMode => CryptProblem.unknownNameMode,
      pigeon.CryptProblemMessage.unsupportedEncoding => CryptProblem.unsupportedEncoding,
    }, encoding: encoding ?? ''),
    pigeon.CryptImportCancelledMessage() => const CryptImportCancelled(),
  };

  static CryptRemote _remote(pigeon.CryptRemoteMessage r) => (key: r.key, name: r.name, wraps: r.wraps);

  @override
  Future<ReplaceCrypt> replaceCrypt(int folderId, CryptRemote remote) async =>
      switch (await _api.replaceCrypt(folderId, remote.key)) {
        pigeon.CryptReplacedMessage() => const CryptReplaced(),
        pigeon.CryptDoesNotOpenMessage() => const CryptDoesNotOpen(),
        pigeon.CryptCantCheckMessage(:final cause) => CryptCantCheck(causeOf(cause)),
      };

  // The crypt remote's folder is named here: its own name is plain, which the engine can't decrypt.
  @override
  Future<Browse> browseTop(String account, CryptRemote? crypt) async =>
      _browse(await _api.browseTop(account, crypt?.key), name: crypt?.name ?? '');

  @override
  Future<Browse> browse(String account, String id, CryptRemote? crypt) async =>
      _browse(await _api.browse(account, id, crypt?.key), name: '');

  @override
  Future<Browse> browseLink(String account, String link, CryptRemote? crypt) async =>
      _browse(await _api.browseLink(account, link, crypt?.key), name: crypt?.name ?? '');

  @override
  Future<AddFolderResult> addFolder(String account, PickableFolder folder, CryptRemote? crypt) async =>
      _addResult(await _api.addFolder(account, folder.id, folder.name, crypt?.key));

  static AddFolderResult _addResult(pigeon.AddFolderMessage m) => switch (m) {
    pigeon.FolderAddedMessage() => const FolderAdded(),
    pigeon.FolderAlreadyAddedMessage() => const FolderAlreadyAdded(),
    pigeon.FolderInLibraryMessage() => const FolderInLibrary(),
    pigeon.FolderOverlapsMessage(:final inside) => FolderOverlaps(inside: inside),
    pigeon.FolderUnreadableMessage(:final cause) => FolderUnreadable(causeOf(cause)),
  };

  @override
  Future<AddFolderResult> reconnectFolder(
    int sourceId,
    String account,
    PickableFolder folder,
    CryptRemote? crypt,
  ) async => _addResult(await _api.reconnectFolder(sourceId, account, folder.id, crypt?.key));

  @override
  Future<List<LibraryFolder>> libraryFolders() async => [
    for (final f in await _api.libraryFolders())
      (
        id: f.id,
        name: f.name,
        encryption: switch (f.encryption) {
          pigeon.EncryptionMessage.plain => Encryption.plain,
          pigeon.EncryptionMessage.crypt => Encryption.crypt,
        },
        onPhone: f.onPhone,
        photos: f.photos,
        videos: f.videos,
        awaitingDetails: f.awaitingDetails,
        shared: f.shared,
        scan: switch (f.scan) {
          pigeon.ScanListingMessage(:final waitingFor) => ScanListing(
            waitingFor: waitingFor == null ? null : causeOf(waitingFor),
          ),
          pigeon.ScanCompleteMessage(:final at) => ScanComplete(DateTime.fromMillisecondsSinceEpoch(at)),
          pigeon.ScanIncompleteMessage(:final at) => ScanIncomplete(DateTime.fromMillisecondsSinceEpoch(at)),
          pigeon.ScanFailedMessage(:final cause) => ScanFailed(causeOf(cause)),
        },
        account: f.account,
        crypt: switch (f.crypt) {
          null => null,
          final crypt => _remote(crypt),
        },
      ),
  ];

  @override
  Future<PhoneAccess> phoneAccess() async => _phoneAccess(await _api.phoneAccess());

  @override
  Future<PhoneAccess> askForPhotos() async => _phoneAccess(await _api.askForPhotos());

  static PhoneAccess _phoneAccess(pigeon.PhoneAccessMessage m) => switch (m) {
    pigeon.PhoneAccessMessage.full => PhoneAccess.full,
    pigeon.PhoneAccessMessage.partial => PhoneAccess.partial,
    pigeon.PhoneAccessMessage.ask => PhoneAccess.ask,
    pigeon.PhoneAccessMessage.settings => PhoneAccess.settings,
  };

  @override
  Future<AddFolderResult> addPhone() async => _addResult(await _api.addPhone());

  @override
  Future<void> removeFolder(int id, {required bool fromLibrary}) => _api.removeFolder(id, fromLibrary);

  @override
  Future<List<LibraryOnlyFolder>> notShownFolders() async => [
    for (final f in await _api.notShownFolders()) (key: f.key, name: f.name),
  ];

  @override
  Future<ShowFolderResult> showFolder(String key) async => switch (await _api.showFolder(key)) {
    pigeon.ShowFolderMessage.shown => ShowFolderResult.shown,
    pigeon.ShowFolderMessage.notFound => ShowFolderResult.notFound,
    pigeon.ShowFolderMessage.needsConfig => ShowFolderResult.needsConfig,
    pigeon.ShowFolderMessage.configDoesNotFit => ShowFolderResult.configDoesNotFit,
  };

  @override
  Future<RenameFolderResult> renameFolder(int id, String name) async => switch (await _api.renameFolder(id, name)) {
    pigeon.RenameFolderMessage.renamed => RenameFolderResult.renamed,
    pigeon.RenameFolderMessage.notFound => RenameFolderResult.notFound,
    pigeon.RenameFolderMessage.invalidName => RenameFolderResult.invalidName,
  };

  @override
  Future<List<Subfolder>> subfolders(int folderId, String path) async => [
    for (final f in await _api.subfolders(folderId, path))
      (name: f.name, path: f.path, shown: f.shown, everywhere: f.everywhere, byId: f.byId, cover: _cover(f.cover)),
  ];

  @override
  Future<ShowSubfolderResult> showSubfolder(
    int folderId,
    String path, {
    required bool shown,
    bool everywhere = false,
  }) async => switch (await _api.showSubfolder(folderId, path, shown, everywhere)) {
    pigeon.ShowSubfolderMessage.done => ShowSubfolderResult.done,
    pigeon.ShowSubfolderMessage.notFound => ShowSubfolderResult.notFound,
    pigeon.ShowSubfolderMessage.noSuchSubfolder => ShowSubfolderResult.noSuchSubfolder,
  };

  @override
  Future<Outcome<void>> checkNow({bool onMobileData = false}) => _indexNow(onMobileData);

  // The engine walks every folder that needs it; one folder's listing is retried with them.
  @override
  Future<Outcome<void>> indexFolder(int folderId, {bool onMobileData = false}) => _indexNow(onMobileData);

  @override
  Future<int> resolveHeldSweep(int folderId, {required bool hide}) => _api.resolveHeldSweep(folderId, hide);

  Future<Outcome<void>> _indexNow(bool onMobileData) async => switch (await _api.indexNow(onMobileData)) {
    null => const Done(null),
    final cause => Failed(causeOf(cause)),
  };

  static Browse _browse(pigeon.BrowseMessage m, {required String name}) => switch (m) {
    pigeon.BrowseAtMessage(:final id, :final folders, :final place, name: final linked) => BrowseAt(
      id,
      linked ?? name,
      [for (final f in folders) (id: f.id, name: f.name, place: _place(f.place))],
      place: _place(place),
    ),
    pigeon.BrowseNotFoundMessage() => const BrowseNotFound(),
    pigeon.BrowseNoConfigMessage() => const BrowseNoConfig(),
    pigeon.BrowseFailedMessage(:final cause) => BrowseFailed(causeOf(cause)),
  };

  static DrivePlace? _place(pigeon.DrivePlaceMessage? place) => switch (place) {
    null => null,
    pigeon.DrivePlaceMessage.start => DrivePlace.start,
    pigeon.DrivePlaceMessage.myDrive => DrivePlace.myDrive,
    pigeon.DrivePlaceMessage.sharedDrives => DrivePlace.sharedDrives,
    pigeon.DrivePlaceMessage.sharedWithMe => DrivePlace.sharedWithMe,
  };

  static FolderCover? _cover(pigeon.CoverMessage? c) =>
      c == null ? null : (itemId: c.itemId, thumbnailPath: c.thumbnailPath);
}
