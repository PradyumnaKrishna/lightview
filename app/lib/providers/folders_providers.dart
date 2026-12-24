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

/// Null when signed out; asked again when the engine signs out on its own (access withdrawn).
final accountProvider = AsyncNotifierProvider<Account, String?>(Account.new);

class Account extends AsyncNotifier<String?> {
  Future<SignIn>? _signingIn;

  @override
  Future<String?> build() {
    ref.watch(statusProvider.select((s) => s.value?.state == SyncState.signedOut));
    return ref.watch(sourcesClientProvider).account();
  }

  /// Coalesces double-taps so two sign-in sheets never queue back to back.
  Future<SignIn> signIn() {
    final active = _signingIn;
    if (active != null) return active;
    final run = ref.command((read) => read(sourcesClientProvider).signIn(), refresh: [accountProvider]);
    _signingIn = run;
    return run.whenComplete(() {
      if (identical(_signingIn, run)) _signingIn = null;
    });
  }

  Future<void> signOut() => ref.command((read) => read(sourcesClientProvider).signOut(), refresh: [accountProvider]);
}

final googleClientProvider = AsyncNotifierProvider.autoDispose<GoogleClientSetting, String?>(GoogleClientSetting.new);

/// The user's own Google client: changing it signs out, as its tokens are only good with it.
class GoogleClientSetting extends AsyncNotifier<String?> {
  @override
  Future<String?> build() => ref.watch(sourcesClientProvider).googleClient();

  Future<ClientImport> import() => ref.command(
    (read) => read(sourcesClientProvider).importGoogleClient(),
    refresh: [googleClientProvider, accountProvider],
  );

  Future<bool> set(String id, String secret) => ref.command(
    (read) => read(sourcesClientProvider).setGoogleClient(id, secret),
    refresh: [googleClientProvider, accountProvider],
  );

  Future<void> forget() => ref.command(
    (read) => read(sourcesClientProvider).forgetGoogleClient(),
    refresh: [googleClientProvider, accountProvider],
  );
}

final cryptRemoteProvider = AsyncNotifierProvider.autoDispose<CryptRemote, String?>(CryptRemote.new);

class CryptRemote extends AsyncNotifier<String?> {
  @override
  Future<String?> build() => ref.watch(sourcesClientProvider).cryptRemote();

  Future<CryptImport> import() =>
      ref.command((read) => read(sourcesClientProvider).importCrypt(), refresh: [cryptRemoteProvider]);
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

  Future<AddFolderResult> add(PickableFolder folder, Encryption encryption) =>
      _added(ref.command((read) => read(sourcesClientProvider).addFolder(folder, encryption)));

  Future<AddFolderResult> reconnect(int id, PickableFolder folder, Encryption encryption) =>
      _added(ref.command((read) => read(sourcesClientProvider).reconnectFolder(id, folder, encryption)));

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

  Future<RemoveFolderResult> remove(int id, {required bool fromLibrary}) => ref.command(
    (read) => read(sourcesClientProvider).removeFolder(id, fromLibrary: fromLibrary),
    refresh: [libraryFoldersProvider, notShownFoldersProvider],
  );

  Future<ShowFolderResult> show(String key) => ref.command(
    (read) => read(sourcesClientProvider).showFolder(key),
    refresh: [libraryFoldersProvider, notShownFoldersProvider],
  );

  /// Every listing loads again, as the folders above it fill in part or in full.
  Future<ShowSubfolderResult> showSubfolder(
    int folderId,
    String path, {
    required bool shown,
    bool everywhere = false,
  }) => ref.command(
    (read) => read(sourcesClientProvider).showSubfolder(folderId, path, shown: shown, everywhere: everywhere),
    refresh: [subfoldersProvider, libraryFoldersProvider],
  );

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

/// The phone's items in Android's trash, read again as the library changes.
final trashProvider = FutureProvider.autoDispose((ref) {
  ref.watch(libraryGenerationProvider);
  return ref.watch(libraryClientProvider).trashed();
});

final notShownFoldersProvider = FutureProvider.autoDispose((ref) {
  ref.watch(syncStatusProvider.select((s) => s.value?.lastSynced));
  ref.watch(libraryGenerationProvider);
  return ref.watch(sourcesClientProvider).notShownFolders();
});

/// `path` "" is the library folder itself.
final subfoldersProvider = FutureProvider.autoDispose.family(
  (ref, ({int folderId, String path}) at) => ref.watch(sourcesClientProvider).subfolders(at.folderId, at.path),
);

/// [path] holds the folders opened, the start first; empty until the start is found.
typedef DriveBrowsing = ({Encryption encryption, List<PickableFolder> path, bool fromLink, AsyncValue<Browse> browse});

/// Starts again once the user signs in, as browsing signed out failed.
final driveBrowsingProvider = NotifierProvider.autoDispose<DriveBrowser, DriveBrowsing>(DriveBrowser.new);

class DriveBrowser extends Notifier<DriveBrowsing> {
  /// Counts browses asked: an answer shows only while no newer one was asked.
  int _asked = 0;

  @override
  DriveBrowsing build() {
    ref.listen(accountProvider, (before, now) {
      if (before?.value == null && now.value != null) restart();
    });
    return _top(Encryption.plain);
  }

  void restart([Encryption? encryption]) => state = _top(encryption ?? state.encryption);

  void open(PickableFolder folder) => state = _browse((
    encryption: state.encryption,
    path: [...state.path, folder],
    fromLink: state.fromLink,
    browse: state.browse,
  ), (sources) => sources.browse(folder.id, state.encryption));

  /// 0 is the start.
  void crumb(int depth) {
    final path = state.path.sublist(0, depth + 1);
    state = _browse((
      encryption: state.encryption,
      path: path,
      fromLink: state.fromLink,
      browse: state.browse,
    ), (sources) => sources.browse(path.last.id, state.encryption));
  }

  void openLink(String link) => state = _browse(
    (encryption: state.encryption, path: const [], fromLink: true, browse: state.browse),
    (sources) => sources.browseLink(link, state.encryption),
    starts: true,
  );

  DriveBrowsing _top(Encryption encryption) => _browse(
    (encryption: encryption, path: const [], fromLink: false, browse: const AsyncLoading()),
    (sources) => sources.browseTop(encryption),
    starts: true,
  );

  DriveBrowsing _browse(
    DriveBrowsing at,
    Future<Browse> Function(SourcesClient sources) browse, {
    bool starts = false,
  }) {
    final asked = ++_asked;
    browse(ref.read(sourcesClientProvider)).then(
      (b) {
        if (!ref.mounted || asked != _asked) return;
        state = (
          encryption: state.encryption,
          path: [...state.path, if (starts && b is BrowseAt) (id: b.id, name: b.name)],
          fromLink: state.fromLink,
          browse: AsyncData(b),
        );
      },
      onError: (Object error, StackTrace stack) {
        if (!ref.mounted || asked != _asked) return;
        state = (
          encryption: state.encryption,
          path: state.path,
          fromLink: state.fromLink,
          browse: AsyncError(error, stack),
        );
      },
    );
    // A new browse never shows the last one's folders while it waits.
    return (encryption: at.encryption, path: at.path, fromLink: at.fromLink, browse: const AsyncLoading());
  }
}
