// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/bottom_actions.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/page_motion.dart';
import 'crypt_import.dart';
import 'folder_browser.dart';
import 'folders_text.dart';
import 'sign_in.dart';

/// Browses an account's Drive for a folder to add, or for where library folder [reconnect] moved.
class AddFolderPage extends ConsumerWidget {
  const AddFolderPage({super.key, this.account, this.reconnect});

  /// Null for the folder's own, or else the first signed in.
  final String? account;
  final int? reconnect;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final accounts = ref.watch(accountsProvider);
    final folders = ref.watch(libraryFoldersProvider);
    // Kept as opened: a listing that starts meanwhile changes the folders, and must not start browsing over.
    if (!accounts.hasValue || !folders.hasValue) {
      return PageScaffold(
        close: true,
        body: AsyncBody(
          values: [accounts, folders],
          onRetry: () => ref
            ..invalidate(accountsProvider)
            ..invalidate(libraryFoldersProvider),
          builder: (_) => const SizedBox.shrink(),
        ),
      );
    }
    final folder = folders.requireValue.where((f) => f.id == reconnect).firstOrNull;
    final email = account ?? folder?.account;
    final from = accounts.requireValue.where((a) => a.signedIn && (email == null || a.email == email)).firstOrNull;
    if (from == null) {
      return PageScaffold(
        title: l10n.foldersGoogleDrive,
        close: true,
        body: StateView.empty(
          icon: Icons.cloud_outlined,
          title: l10n.foldersSignInTitle,
          message: l10n.foldersSignInMessage,
          action: AppButton(
            onPressed: () => signIn(context, ref, account: email),
            label: l10n.commonSignIn,
          ),
        ),
      );
    }
    return _Browsing(key: ValueKey(from.email), account: from, reconnect: folder);
  }
}

class _Browsing extends ConsumerStatefulWidget {
  const _Browsing({super.key, required this.account, required this.reconnect});

  final DriveAccount account;
  final LibraryFolder? reconnect;

  @override
  ConsumerState<_Browsing> createState() => _BrowsingState();
}

class _BrowsingState extends ConsumerState<_Browsing> {
  late final _provider = driveBrowsingProvider((account: widget.account.email, crypt: widget.reconnect?.crypt));

  DriveBrowser get _browser => ref.read(_provider.notifier);

  Future<void> _import() async {
    final remotes = await importCrypt(context, ref);
    if (remotes.isNotEmpty && mounted) _browser.imported(remotes);
  }

  /// With a config open, it can also be left.
  Future<void> _encryption() async {
    if (ref.read(_provider).remotes.isEmpty) return _import();
    final l10n = context.l10n;
    final another = await chooseOne(
      context,
      title: l10n.foldersEncryption,
      options: const [true, false],
      plain: true,
      icon: (another) => another ? Icons.key_outlined : Icons.lock_open_outlined,
      label: (another) => another ? l10n.foldersAnotherConfig : l10n.foldersWithoutEncryption,
    );
    if (another == null || !mounted) return;
    another ? await _import() : _browser.plain();
  }

  Future<void> _pasteLink() async {
    final l10n = context.l10n;
    final link = await askText(
      context,
      title: l10n.foldersPasteLink,
      action: l10n.commonOpen,
      label: l10n.foldersLinkLabel,
      keyboardType: TextInputType.url,
    );
    if (link != null && mounted) _browser.openLink(link);
  }

  Future<void> _add(PickableFolder folder, CryptRemote? crypt) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final reconnect = widget.reconnect;
    final l10n = context.l10n;
    final result = reconnect == null
        ? await folders.add(widget.account.email, folder, crypt)
        : await folders.reconnect(reconnect.id, widget.account.email, folder, crypt);
    if (!mounted) return;
    switch (result) {
      case FolderAdded() when reconnect != null:
        showToast(context, l10n.foldersReconnected);
        context.pop();
      case FolderAdded():
        showToast(context, l10n.foldersAdded);
        context.go(Routes.photos);
      case FolderAlreadyAdded():
        showToast(context, l10n.foldersAlreadyAdded);
      case FolderInLibrary():
        await tell(context, title: l10n.foldersCantAdd, message: l10n.foldersInLibraryElsewhere);
      case FolderOverlaps(:final inside):
        await tell(
          context,
          title: l10n.foldersCantAdd,
          message: inside ? l10n.foldersOverlapsInside : l10n.foldersOverlapsHolds,
        );
      case FolderUnreadable(:final cause):
        await tell(context, title: l10n.foldersCantAdd, message: l10n.foldersCause(cause.name));
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final browsing = ref.watch(_provider);
    final (:remotes, :crypt, :path, :fromLink, :browse) = browsing;
    final listing = remotes.isNotEmpty && crypt == null;
    // My Drive and the other places are not library folders; a crypt remote's own folder is the whole remote.
    final addable =
        !listing &&
        browse.value is BrowseAt &&
        path.isNotEmpty &&
        path.last.name.isNotEmpty &&
        (path.last.place == null || (crypt != null && path.last.place == DrivePlace.myDrive));
    return PageScaffold(
      title: widget.reconnect == null ? l10n.foldersGoogleDrive : l10n.foldersReconnectTitle(widget.reconnect!.name),
      subtitle: [
        accountName(widget.account),
        if (listing) l10n.foldersConfFile,
        if (crypt != null) crypt.name,
      ].join(' · '),
      close: true,
      actions: [
        if (!listing)
          IconButton(tooltip: l10n.foldersPasteLink, onPressed: _pasteLink, icon: const Icon(Icons.add_link)),
      ],
      bottomBar: BottomActions(
        children: [
          Align(
            alignment: Alignment.centerLeft,
            heightFactor: 1,
            child: AppButton(
              emphasis: ButtonEmphasis.tonal,
              icon: crypt == null ? Icons.key_outlined : Icons.lock_outline,
              label: crypt?.name ?? l10n.foldersEncryption,
              onPressed: _encryption,
            ),
          ),
          if (addable)
            Align(
              alignment: Alignment.centerRight,
              heightFactor: 1,
              child: AppButton(
                label: widget.reconnect == null ? l10n.foldersAddThis : l10n.foldersUseThis,
                onPressed: () => _add(path.last, crypt),
              ),
            ),
        ],
      ),
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          LayoutBuilder(
            builder: (context, space) => Padding(
              padding: columnInsets(space.maxWidth),
              child: Align(
                alignment: Alignment.centerLeft,
                heightFactor: 1,
                child: FolderPath(_crumbs(l10n, browsing)),
              ),
            ),
          ),
          Expanded(
            child: PageContent(
              key: ValueKey((crypt?.key, path.map((f) => f.id).join('/'), listing, browse.isLoading)),
              child: listing
                  ? PageList(
                      children: [
                        for (final remote in remotes)
                          ListRow(
                            icon: Icons.lock_outline,
                            title: remote.name,
                            subtitle: remote.wraps.isEmpty ? null : remote.wraps,
                            onTap: () => _browser.openRemote(remote),
                          ),
                      ],
                    )
                  : _folders(l10n, browse, plain: crypt == null),
            ),
          ),
        ],
      ),
    );
  }

  List<Crumb> _crumbs(AppLocalizations l10n, DriveBrowsing at) {
    final crypt = at.crypt;
    final start = switch (at.path.firstOrNull?.place) {
      DrivePlace.start => l10n.foldersDrive,
      _ when at.fromLink => at.path.firstOrNull?.name ?? l10n.foldersLinked,
      _ => crypt?.name ?? l10n.foldersMyDrive,
    };
    return [
      if (at.remotes.isNotEmpty)
        (name: l10n.foldersConfFile, locked: true, onTap: crypt == null ? null : _browser.listRemotes),
      if (at.remotes.isEmpty || crypt != null)
        if (at.path.isEmpty)
          (name: start, locked: crypt != null, onTap: null)
        else
          for (final (i, folder) in at.path.indexed)
            (
              name: i == 0 ? start : pickableName(l10n, folder),
              locked: i == 0 && crypt != null,
              onTap: i == at.path.length - 1 ? null : () => _browser.crumb(i),
            ),
    ];
  }

  Widget _folders(AppLocalizations l10n, AsyncValue<Browse> browse, {required bool plain}) => switch (browse) {
    AsyncError() => _failed(l10n, Cause.unknown),
    AsyncLoading() => const StateView.loading(),
    AsyncData(value: BrowseFailed(:final cause)) => _failed(l10n, cause),
    AsyncData(value: BrowseNoConfig()) => StateView.empty(
      icon: Icons.key_outlined,
      title: l10n.foldersImportConf,
      action: AppButton(onPressed: _import, label: l10n.foldersImportConf),
    ),
    AsyncData(value: BrowseNotFound()) => StateView.empty(
      icon: Icons.link,
      title: l10n.foldersPasteLink,
      message: plain ? null : l10n.foldersNotFoundMessage,
      action: AppButton(onPressed: _pasteLink, label: l10n.foldersPasteLink),
    ),
    AsyncData(value: BrowseAt(:final folders)) => FolderList(folders: folders, plain: plain, onOpen: _browser.open),
  };

  Widget _failed(AppLocalizations l10n, Cause cause) => StateView.error(
    title: l10n.foldersCause(cause.name),
    action: cause == Cause.signedOut
        ? AppButton(onPressed: _signIn, label: l10n.commonSignIn)
        : AppButton(onPressed: _browser.restart, label: l10n.commonTryAgain),
  );

  /// Signing in also says when the Google client is what's wrong.
  Future<void> _signIn() async {
    if (await signIn(context, ref, account: widget.account.email) != null && mounted) _browser.restart();
  }
}
