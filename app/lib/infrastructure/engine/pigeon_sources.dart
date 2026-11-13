// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import 'clients.dart';
import 'pigeon/sources.g.dart' as pigeon;

/// Drive sign-in and the library's folders over contract v2: the only code that imports
/// the sources Pigeon file.
class PigeonSources implements SourcesClient {
  PigeonSources([pigeon.SourcesApi? api]) : _api = api ?? pigeon.SourcesApi();

  final pigeon.SourcesApi _api;

  @override
  Future<String?> account() => _api.account();

  @override
  Future<SignIn> signIn() async => switch (await _api.signIn()) {
    pigeon.SignedInMessage(:final email) => SignedIn(email),
    pigeon.SignInCancelledMessage() => const SignInCancelled(),
    pigeon.SignInOtherAccountMessage(:final expected) => SignInOtherAccount(expected),
    pigeon.SignInFailedMessage(:final cause) => SignInFailed(_cause(cause)),
  };

  @override
  Future<void> signOut() => _api.signOut();

  @override
  Future<String?> cryptRemote() => _api.cryptRemote();

  @override
  Future<CryptImport> importCrypt() async => switch (await _api.importCrypt()) {
    pigeon.CryptImportedMessage(:final remote) => CryptImported(remote),
    pigeon.CryptUnusableMessage(:final reason) => CryptUnusable(reason),
    pigeon.CryptImportCancelledMessage() => const CryptImportCancelled(),
  };

  // Where browsing starts is named here: the engine knows the folder only by its ID.
  @override
  Future<Browse> browseTop(Encryption encryption) async => _browse(
    await _api.browseTop(_encryption(encryption)),
    name: switch (encryption) {
      Encryption.plain => 'My Drive',
      Encryption.crypt => await _api.cryptRemote() ?? '',
    },
  );

  @override
  Future<Browse> browse(String id, Encryption encryption) async =>
      _browse(await _api.browse(id, _encryption(encryption)), name: '');

  @override
  Future<Browse> browseLink(String link, Encryption encryption) async =>
      _browse(await _api.browseLink(link, _encryption(encryption)), name: 'Linked folder');

  @override
  Future<AddFolderResult> addFolder(PickableFolder folder, Encryption encryption) async =>
      _addResult(await _api.addFolder(folder.id, folder.name, _encryption(encryption)));

  static AddFolderResult _addResult(pigeon.AddFolderMessage m) => switch (m) {
    pigeon.FolderAddedMessage(:final sourceId) => FolderAdded(sourceId),
    pigeon.FolderAlreadyAddedMessage(:final sourceId) => FolderAlreadyAdded(sourceId),
    pigeon.FolderOverlapsMessage(:final sourceId, :final inside) => FolderOverlaps(sourceId, inside: inside),
    pigeon.FolderUnreadableMessage(:final cause) => FolderUnreadable(_cause(cause)),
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
        photos: f.photos,
        videos: f.videos,
        missing: f.missing,
        unreadable: f.unreadable,
        awaitingDetails: f.awaitingDetails,
        scan: switch (f.scan) {
          pigeon.ScanListingMessage(:final found, :final waitingFor) => ScanListing(
            found,
            waitingFor: waitingFor == null ? null : _cause(waitingFor),
          ),
          pigeon.ScanCompleteMessage(:final at, :final added, :final changed, :final missing) => ScanComplete(
            DateTime.fromMillisecondsSinceEpoch(at),
            added: added,
            changed: changed,
            missing: missing,
          ),
          pigeon.ScanIncompleteMessage(:final at) => ScanIncomplete(DateTime.fromMillisecondsSinceEpoch(at)),
          pigeon.ScanFailedMessage(:final cause) => ScanFailed(_cause(cause)),
        },
      ),
  ];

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
  Future<bool> renameFolder(int id, String name) async =>
      await _api.renameFolder(id, name) == pigeon.RenameFolderMessage.renamed;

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
      ),
  ];

  @override
  // A folder or path gone since the page listed them changes nothing; the page lists again.
  Future<void> showSubfolder(int folderId, String path, {required bool shown, bool everywhere = false}) async {
    await _api.showSubfolder(folderId, path, shown, everywhere);
  }

  @override
  Future<Outcome<void>> checkNow() => _indexNow();

  // The engine walks every folder that needs it; one folder's listing is retried with them.
  @override
  Future<Outcome<void>> indexFolder(int folderId) => _indexNow();

  @override
  Future<int> resolveHeldSweep(int folderId, {required bool hide}) => _api.resolveHeldSweep(folderId, hide);

  Future<Outcome<void>> _indexNow() async => switch (await _api.indexNow()) {
    null => const Done(null),
    final cause => Failed(_cause(cause)),
  };

  static Browse _browse(pigeon.BrowseMessage m, {required String name}) => switch (m) {
    pigeon.BrowseAtMessage(:final id, :final folders) => BrowseAt(id, name, [
      for (final f in folders) (id: f.id, name: f.name),
    ]),
    pigeon.BrowseNotFoundMessage() => const BrowseNotFound(),
    pigeon.BrowseNoConfigMessage() => const BrowseNoConfig(),
    pigeon.BrowseFailedMessage(:final cause) => BrowseFailed(_cause(cause)),
  };

  static pigeon.EncryptionMessage _encryption(Encryption e) => switch (e) {
    Encryption.plain => pigeon.EncryptionMessage.plain,
    Encryption.crypt => pigeon.EncryptionMessage.crypt,
  };

  static Cause _cause(pigeon.CauseMessage c) => switch (c) {
    pigeon.CauseMessage.offline => Cause.offline,
    pigeon.CauseMessage.signedOut => Cause.signedOut,
    pigeon.CauseMessage.noPermission => Cause.noPermission,
    pigeon.CauseMessage.noSpace => Cause.noSpace,
    pigeon.CauseMessage.unreadable => Cause.unreadable,
    pigeon.CauseMessage.unknown => Cause.unknown,
  };
}
