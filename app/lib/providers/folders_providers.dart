// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/drive_folders.dart';
import '../domain/models/library_status.dart';
import '../domain/models/outcome.dart';
import '../infrastructure/engine/clients.dart';
import 'command.dart';
import 'engine_providers.dart';
import 'sync_providers.dart';

/// Asked again after each check, as Google may have withdrawn an account's access, which signs it out.
final accountsProvider = AsyncNotifierProvider<Accounts, List<DriveAccount>>(Accounts.new);

class Accounts extends AsyncNotifier<List<DriveAccount>> {
  Future<SignIn>? _signingIn;

  @override
  Future<List<DriveAccount>> build() {
    ref.watch(statusProvider.select((s) => (s.value?.state == SyncState.signedOut, s.value?.lastCheck)));
    return ref.watch(sourcesClientProvider).accounts();
  }

  /// Coalesces double-taps so two sign-in pages never queue back to back.
  Future<SignIn> signIn({String? account}) {
    final active = _signingIn;
    if (active != null) return active;
    final run = ref.command(
      (read) => read(sourcesClientProvider).signIn(account: account),
      refresh: [accountsProvider, libraryFoldersProvider],
    );
    _signingIn = run;
    return run.whenComplete(() {
      if (identical(_signingIn, run)) _signingIn = null;
    });
  }

  Future<void> rename(String email, String label) =>
      ref.command((read) => read(sourcesClientProvider).renameAccount(email, label), refresh: [accountsProvider]);

  Future<void> signOut(String email) =>
      ref.command((read) => read(sourcesClientProvider).signOut(email), refresh: [accountsProvider]);

  Future<void> remove(String email) => ref.command(
    (read) => read(sourcesClientProvider).removeAccount(email),
    refresh: [accountsProvider, libraryFoldersProvider, notShownFoldersProvider],
  );
}

/// A file with the account's Google picture; null while it has none.
final accountPhotoProvider = FutureProvider.family<String?, String>((ref, email) {
  // Asked again as accounts sign in or are looked at anew: one offline then has its picture later.
  ref.watch(accountsProvider);
  return ref.watch(sourcesClientProvider).accountPhoto(email);
});

/// Whether some Drive folder shown here waits for its account to sign in.
final someDriveSignedOutProvider = Provider.autoDispose<bool>((ref) {
  final accounts = ref.watch(accountsProvider).value;
  final folders = ref.watch(libraryFoldersProvider).value;
  return accounts != null && (folders?.any((f) => !f.onPhone && !isSignedIn(accounts, f.account)) ?? false);
});

/// No email is a folder from before accounts were kept, whose own account hasn't signed in since.
bool isSignedIn(List<DriveAccount> accounts, String? email) => accounts.any((a) => a.signedIn && a.email == email);

final googleClientProvider = AsyncNotifierProvider.autoDispose<GoogleClientSetting, String?>(GoogleClientSetting.new);

/// The user's own Google client: changing it signs out, as its tokens are only good with it.
class GoogleClientSetting extends AsyncNotifier<String?> {
  @override
  Future<String?> build() => ref.watch(sourcesClientProvider).googleClient();

  Future<ClientImport> import() => ref.command(
    (read) => read(sourcesClientProvider).importGoogleClient(),
    refresh: [googleClientProvider, accountsProvider],
  );

  Future<bool> set(String id, String secret) => ref.command(
    (read) => read(sourcesClientProvider).setGoogleClient(id, secret),
    refresh: [googleClientProvider, accountsProvider],
  );

  Future<void> forget() => ref.command(
    (read) => read(sourcesClientProvider).forgetGoogleClient(),
    refresh: [googleClientProvider, accountsProvider],
  );
}

final libraryFoldersProvider = AsyncNotifierProvider.autoDispose<LibraryFolders, List<LibraryFolder>>(
  LibraryFolders.new,
);

class LibraryFolders extends AsyncNotifier<List<LibraryFolder>> {
  @override
  Future<List<LibraryFolder>> build() {
    // Counts and listing state move as indexing runs.
    ref.watch(statusProvider.select((s) => (s.value?.libraryGeneration, s.value?.state)));
    return ref.watch(sourcesClientProvider).libraryFolders();
  }

  Future<AddFolderResult> add(String account, PickableFolder folder, CryptRemote? crypt) =>
      _added(ref.command((read) => read(sourcesClientProvider).addFolder(account, folder, crypt)));

  Future<AddFolderResult> reconnect(int id, String account, PickableFolder folder, CryptRemote? crypt) =>
      _added(ref.command((read) => read(sourcesClientProvider).reconnectFolder(id, account, folder, crypt)));

  Future<CryptImport> importCrypt() => ref.command((read) => read(sourcesClientProvider).importCrypt());

  Future<ReplaceCrypt> replaceCrypt(int id, CryptRemote crypt) =>
      ref.command((read) => read(sourcesClientProvider).replaceCrypt(id, crypt), refresh: [libraryFoldersProvider]);

  Future<AddFolderResult> addPhone() =>
      _added(ref.command((read) => read(sourcesClientProvider).addPhone(), refresh: [phoneAccessProvider]));

  Future<AddFolderResult> _added(Future<AddFolderResult> adding) async {
    final container = ref.container;
    final result = await adding;
    if (result is FolderAdded) {
      container
        ..invalidate(libraryFoldersProvider)
        ..invalidate(daysProvider);
    }
    return result;
  }

  /// On every device; the folder in Drive keeps its name.
  Future<RenameFolderResult> rename(int id, String name) =>
      ref.command((read) => read(sourcesClientProvider).renameFolder(id, name), refresh: [libraryFoldersProvider]);

  Future<void> remove(int id, {required bool fromLibrary}) => ref.command(
    (read) => read(sourcesClientProvider).removeFolder(id, fromLibrary: fromLibrary),
    refresh: [libraryFoldersProvider, notShownFoldersProvider],
  );

  Future<ShowFolderResult> show(String key) => ref.command(
    (read) => read(sourcesClientProvider).showFolder(key),
    refresh: [libraryFoldersProvider, notShownFoldersProvider],
  );

  /// Every listing loads again once all are done, or one failed, as the folders above fill in part or in full.
  Future<List<ShowSubfolderResult>> showSubfolders(
    int folderId,
    List<String> paths, {
    required bool shown,
    bool everywhere = false,
  }) async {
    final container = ref.container;
    final sources = container.read(sourcesClientProvider);
    try {
      return [
        for (final path in paths) await sources.showSubfolder(folderId, path, shown: shown, everywhere: everywhere),
      ];
    } finally {
      container
        ..invalidate(subfoldersProvider)
        ..invalidate(libraryFoldersProvider);
    }
  }

  Future<List<LibraryOnlyFolder>> notShown() => ref.command((read) => read(sourcesClientProvider).notShownFolders());

  Future<Outcome<void>> checkNow({bool onMobileData = false}) =>
      ref.command((read) => read(sourcesClientProvider).checkNow(onMobileData: onMobileData));
}

/// Asked again whenever the app comes back, as the user may have changed it in Android's settings.
final phoneAccessProvider = AsyncNotifierProvider.autoDispose<PhoneAccessed, PhoneAccess>(PhoneAccessed.new);

class PhoneAccessed extends AsyncNotifier<PhoneAccess> {
  @override
  Future<PhoneAccess> build() {
    final listener = AppLifecycleListener(onResume: ref.invalidateSelf);
    ref.onDispose(listener.dispose);
    return ref.watch(sourcesClientProvider).phoneAccess();
  }

  /// Folders are asked again too: what Android lets the app read is listed at once.
  Future<PhoneAccess> ask() => ref.command(
    (read) => read(sourcesClientProvider).askForPhotos(),
    refresh: [phoneAccessProvider, libraryFoldersProvider],
  );
}

/// Where photos can go: Drive's to the archive, the phone's to the trash. By the last folders read, while they are read
/// again; neither is lost when they can't be.
final removalsProvider = Provider.autoDispose<({bool archive, bool trash})>(
  (ref) => ref.watch(
    libraryFoldersProvider.select(
      (v) => switch (v) {
        AsyncValue(value: final folders?) => (
          archive: folders.any((f) => !f.onPhone),
          trash: folders.any((f) => f.onPhone),
        ),
        AsyncError() => (archive: true, trash: true),
        _ => (archive: false, trash: false),
      },
    ),
  ),
);

final notShownFoldersProvider = FutureProvider.autoDispose((ref) {
  ref.watch(syncStatusProvider.select((s) => s.value?.lastSynced));
  ref.watch(libraryGenerationProvider);
  return ref.watch(sourcesClientProvider).notShownFolders();
});

/// `path` "" is the library folder itself. Read again as the library changes, so a first index fills it in.
final subfoldersProvider = FutureProvider.autoDispose.family((ref, ({int folderId, String path}) at) {
  ref.watch(libraryGenerationProvider);
  return ref.watch(sourcesClientProvider).subfolders(at.folderId, at.path);
});

/// [remotes] are those of the rclone.conf imported here, and [crypt] the one opened: with none opened the
/// remotes are what is listed. [path] holds the folders opened, the start first; empty until the start is found.
typedef DriveBrowsing = ({
  List<CryptRemote> remotes,
  CryptRemote? crypt,
  List<PickableFolder> path,
  bool fromLink,
  AsyncValue<Browse> browse,
});

/// By account, and the encrypted folder's config to start in when one is reconnected.
final driveBrowsingProvider = NotifierProvider.autoDispose
    .family<DriveBrowser, DriveBrowsing, ({String account, CryptRemote? crypt})>(DriveBrowser.new);

class DriveBrowser extends Notifier<DriveBrowsing> {
  DriveBrowser(this._from);

  final ({String account, CryptRemote? crypt}) _from;

  /// Counts browses asked: an answer shows only while no newer one was asked.
  int _asked = 0;

  @override
  DriveBrowsing build() => _start([?_from.crypt], _from.crypt);

  void restart() => state = _start(state.remotes, state.crypt);

  void plain() => state = _start(const [], null);

  /// A lone remote opens at once; several are listed first.
  void imported(List<CryptRemote> remotes) =>
      remotes.length == 1 ? openRemote(remotes.single, of: remotes) : state = _listing(remotes);

  void listRemotes() => state = _listing(state.remotes);

  void openRemote(CryptRemote remote, {List<CryptRemote>? of}) => state = _start(of ?? state.remotes, remote);

  void open(PickableFolder folder) => state = _browse(
    state.remotes,
    state.crypt,
    [...state.path, folder],
    fromLink: state.fromLink,
    (sources) => sources.browse(_from.account, folder.id, state.crypt),
  );

  /// 0 is the start.
  void crumb(int depth) {
    final path = state.path.sublist(0, depth + 1);
    state = _browse(
      state.remotes,
      state.crypt,
      path,
      fromLink: state.fromLink,
      (sources) => sources.browse(_from.account, path.last.id, state.crypt),
    );
  }

  void openLink(String link) => state = _browse(
    state.remotes,
    state.crypt,
    const [],
    fromLink: true,
    starts: true,
    (sources) => sources.browseLink(_from.account, link, state.crypt),
  );

  DriveBrowsing _listing(List<CryptRemote> remotes) {
    _asked++;
    return (remotes: remotes, crypt: null, path: const [], fromLink: false, browse: const AsyncLoading());
  }

  DriveBrowsing _start(List<CryptRemote> remotes, CryptRemote? crypt) =>
      _browse(remotes, crypt, const [], starts: true, (sources) => sources.browseTop(_from.account, crypt));

  /// A new browse never shows the last one's folders while it waits.
  DriveBrowsing _browse(
    List<CryptRemote> remotes,
    CryptRemote? crypt,
    List<PickableFolder> path,
    Future<Browse> Function(SourcesClient sources) browse, {
    bool fromLink = false,
    bool starts = false,
  }) {
    final asked = ++_asked;
    void answer(AsyncValue<Browse> result) {
      if (!ref.mounted || asked != _asked) return;
      state = (
        remotes: remotes,
        crypt: crypt,
        path: [
          ...path,
          if (result case AsyncData(value: BrowseAt(:final id, :final name, :final place)) when starts)
            (id: id, name: name, place: place),
        ],
        fromLink: fromLink,
        browse: result,
      );
    }

    browse(
      ref.read(sourcesClientProvider),
    ).then((b) => answer(AsyncData(b)), onError: (Object error, StackTrace stack) => answer(AsyncError(error, stack)));
    return (remotes: remotes, crypt: crypt, path: path, fromLink: fromLink, browse: const AsyncLoading());
  }
}
