// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import 'cause.dart';
import 'clients.dart';
import 'pigeon/google_client.g.dart' as client;
import 'pigeon/sources.g.dart' as pigeon;

class PigeonSources implements SourcesClient {
  PigeonSources([pigeon.SourcesApi? api, client.GoogleClientApi? clientApi])
    : _api = api ?? pigeon.SourcesApi(),
      _client = clientApi ?? client.GoogleClientApi();

  final pigeon.SourcesApi _api;
  final client.GoogleClientApi _client;

  @override
  Future<String?> account() => _api.account();

  @override
  Future<String?> googleClient() async => (await _client.googleClient())?.id;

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
  Future<SignIn> signIn() async => switch (await _api.signIn()) {
    pigeon.SignedInMessage(:final email) => SignedIn(email),
    pigeon.SignInNoClientMessage() => const SignInNoClient(),
    pigeon.SignInClientRefusedMessage() => const SignInClientRefused(),
    pigeon.SignInCancelledMessage() => const SignInCancelled(),
    pigeon.SignInOtherAccountMessage(:final expected) => SignInOtherAccount(expected),
    pigeon.SignInFailedMessage(:final cause) => SignInFailed(causeOf(cause)),
  };

  @override
  Future<void> signOut() => _api.signOut();

  @override
  Future<String?> cryptRemote() => _api.cryptRemote();

  @override
  Future<CryptImport> importCrypt() async => switch (await _api.importCrypt()) {
    pigeon.CryptImportedMessage(:final remote) => CryptImported(remote),
    pigeon.CryptUnusableMessage(:final problem, :final subject, :final cause) => CryptUnusable(
      switch (problem) {
        pigeon.CryptProblemMessage.fileUnreadable => CryptProblem.fileUnreadable,
        pigeon.CryptProblemMessage.encryptedConfig => CryptProblem.encryptedConfig,
        pigeon.CryptProblemMessage.noSuchRemote => CryptProblem.noSuchRemote,
        pigeon.CryptProblemMessage.noCryptRemote => CryptProblem.noCryptRemote,
        pigeon.CryptProblemMessage.severalRemotes => CryptProblem.severalRemotes,
        pigeon.CryptProblemMessage.noPassword => CryptProblem.noPassword,
        pigeon.CryptProblemMessage.unknownNameMode => CryptProblem.unknownNameMode,
        pigeon.CryptProblemMessage.unsupportedEncoding => CryptProblem.unsupportedEncoding,
        pigeon.CryptProblemMessage.cantCheck => CryptProblem.cantCheck,
        pigeon.CryptProblemMessage.doesNotOpenFolder => CryptProblem.doesNotOpenFolder,
        pigeon.CryptProblemMessage.doesNotOpenLibrary => CryptProblem.doesNotOpenLibrary,
      },
      subject: subject ?? '',
      cause: cause == null ? Cause.unknown : causeOf(cause),
    ),
    pigeon.CryptImportCancelledMessage() => const CryptImportCancelled(),
  };

  // The crypt remote's folder is named here: the engine knows it only by its ID.
  @override
  Future<Browse> browseTop(Encryption encryption) async => _browse(
    await _api.browseTop(_encryption(encryption)),
    name: switch (encryption) {
      Encryption.plain => '',
      Encryption.crypt => await _api.cryptRemote() ?? '',
    },
  );

  @override
  Future<Browse> browse(String id, Encryption encryption) async =>
      _browse(await _api.browse(id, _encryption(encryption)), name: '');

  @override
  Future<Browse> browseLink(String link, Encryption encryption) async =>
      _browse(await _api.browseLink(link, _encryption(encryption)), name: '');

  @override
  Future<AddFolderResult> addFolder(PickableFolder folder, Encryption encryption) async =>
      _addResult(await _api.addFolder(folder.id, folder.name, _encryption(encryption)));

  static AddFolderResult _addResult(pigeon.AddFolderMessage m) => switch (m) {
    pigeon.FolderAddedMessage(:final sourceId) => FolderAdded(sourceId),
    pigeon.FolderAlreadyAddedMessage(:final sourceId) => FolderAlreadyAdded(sourceId),
    pigeon.FolderOverlapsMessage(:final sourceId, :final inside) => FolderOverlaps(sourceId, inside: inside),
    pigeon.FolderUnreadableMessage(:final cause) => FolderUnreadable(causeOf(cause)),
  };

  @override
  Future<AddFolderResult> reconnectFolder(int sourceId, PickableFolder folder, Encryption encryption) async =>
      _addResult(await _api.reconnectFolder(sourceId, folder.id, _encryption(encryption)));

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
        missing: f.missing,
        unreadable: f.unreadable,
        awaitingDetails: f.awaitingDetails,
        scan: switch (f.scan) {
          pigeon.ScanListingMessage(:final found, :final waitingFor) => ScanListing(
            found,
            waitingFor: waitingFor == null ? null : causeOf(waitingFor),
          ),
          pigeon.ScanCompleteMessage(:final at, :final added, :final changed, :final missing) => ScanComplete(
            DateTime.fromMillisecondsSinceEpoch(at),
            added: added,
            changed: changed,
            missing: missing,
          ),
          pigeon.ScanIncompleteMessage(:final at) => ScanIncomplete(DateTime.fromMillisecondsSinceEpoch(at)),
          pigeon.ScanFailedMessage(:final cause) => ScanFailed(causeOf(cause)),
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
  Future<RemoveFolderResult> removeFolder(int id, {required bool fromLibrary}) async =>
      await _api.removeFolder(id, fromLibrary) ? RemoveFolderResult.removed : RemoveFolderResult.notFound;

  @override
  Future<List<LibraryOnlyFolder>> notShownFolders() async => [
    for (final f in await _api.notShownFolders())
      (
        key: f.key,
        name: f.name,
        encryption: switch (f.encryption) {
          pigeon.EncryptionMessage.plain => Encryption.plain,
          pigeon.EncryptionMessage.crypt => Encryption.crypt,
        },
      ),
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
      (
        name: f.name,
        path: f.path,
        photos: f.photos,
        videos: f.videos,
        folders: f.folders,
        shown: f.shown,
        everywhere: f.everywhere,
        byId: f.byId,
        hiddenBelow: f.hiddenBelow,
        coverId: f.coverId,
      ),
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
    pigeon.BrowseAtMessage(:final id, :final folders) => BrowseAt(id, name, [
      for (final f in folders) (id: f.id, name: f.name),
    ]),
    pigeon.BrowseNotFoundMessage() => const BrowseNotFound(),
    pigeon.BrowseNoConfigMessage() => const BrowseNoConfig(),
    pigeon.BrowseFailedMessage(:final cause) => BrowseFailed(causeOf(cause)),
  };

  static pigeon.EncryptionMessage _encryption(Encryption e) => switch (e) {
    Encryption.plain => pigeon.EncryptionMessage.plain,
    Encryption.crypt => pigeon.EncryptionMessage.crypt,
  };
}
