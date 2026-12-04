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
import '../../ui/components/dialogs.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'folder_browser.dart';
import 'folders_text.dart';
import 'sign_in.dart';

class AddFolderPage extends ConsumerStatefulWidget {
  const AddFolderPage({super.key, this.reconnect});

  final ({int id, String name})? reconnect;

  @override
  ConsumerState<AddFolderPage> createState() => _AddFolderPageState();
}

class _AddFolderPageState extends ConsumerState<AddFolderPage> {
  DriveBrowser get _browser => ref.read(driveBrowsingProvider.notifier);

  void _restart() => _browser.restart();

  Future<void> _import() async {
    final result = await ref.read(cryptRemoteProvider.notifier).import();
    if (!mounted) return;
    switch (result) {
      case CryptImported():
        _restart();
      case final CryptUnusable unusable:
        await tell(context, title: context.l10n.foldersImportConf, message: cryptUnusableText(context.l10n, unusable));
      case CryptImportCancelled():
    }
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
    if (link == null || !mounted) return;
    _browser.openLink(link);
  }

  Future<void> _add(PickableFolder folder, Encryption encryption) async {
    final folders = ref.read(libraryFoldersProvider.notifier);
    final reconnect = widget.reconnect;
    final l10n = context.l10n;
    final result = reconnect == null
        ? await folders.add(folder, encryption)
        : await folders.reconnect(reconnect.id, folder, encryption);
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
    final signedIn = ref.watch(accountProvider).value != null;
    final (:encryption, :path, :fromLink, :browse) = ref.watch(driveBrowsingProvider);
    // My Drive itself is not a library folder; the crypt remote's own folder is "the whole remote".
    final atStart = path.length <= 1;
    final l10n = context.l10n;
    final crumbs = [
      for (final (i, f) in path.indexed)
        i > 0 || f.name.isNotEmpty
            ? f.name
            : fromLink
            ? l10n.foldersLinked
            : (encryption == Encryption.plain ? l10n.foldersMyDrive : ''),
    ];
    return PageScaffold(
      title: widget.reconnect == null ? l10n.foldersAddTitle : l10n.foldersReconnectTitle(widget.reconnect!.name),
      body: !signedIn
          ? StateView.empty(
              icon: Icons.cloud_outlined,
              title: l10n.foldersSignInTitle,
              message: l10n.foldersSignInMessage,
              action: AppButton(onPressed: () => signIn(context, ref), label: l10n.commonSignIn),
            )
          : Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Padding(
                  padding: const EdgeInsets.all(Space.l),
                  child: SegmentedButton<Encryption>(
                    segments: [
                      ButtonSegment(value: Encryption.plain, label: Text(l10n.foldersPlain)),
                      ButtonSegment(value: Encryption.crypt, label: Text(l10n.foldersCrypt)),
                    ],
                    selected: {encryption},
                    onSelectionChanged: (s) => _browser.restart(s.single),
                  ),
                ),
                Expanded(
                  child: switch (browse) {
                    AsyncError() => StateView.error(
                      title: l10n.foldersCause(Cause.unknown.name),
                      action: AppButton(onPressed: _restart, label: l10n.commonOpen),
                    ),
                    AsyncLoading() => const StateView.loading(),
                    AsyncData(value: BrowseNoConfig()) => StateView.empty(
                      icon: Icons.key_outlined,
                      title: l10n.foldersImportConf,
                      message: l10n.foldersNoConfigMessage,
                      action: AppButton(onPressed: _import, label: l10n.foldersImportConf),
                    ),
                    AsyncData(value: BrowseNotFound()) => StateView.empty(
                      icon: Icons.link,
                      title: l10n.foldersPasteLink,
                      message: l10n.foldersNotFoundMessage,
                      action: AppButton(onPressed: _pasteLink, label: l10n.foldersPasteLink),
                    ),
                    AsyncData(value: BrowseFailed(:final cause)) => StateView.error(
                      title: l10n.foldersCause(cause.name),
                      action: AppButton(onPressed: _restart, label: l10n.commonOpen),
                    ),
                    AsyncData(value: BrowseAt(:final folders)) => FolderBrowser(
                      crumbs: crumbs,
                      folders: folders,
                      onCrumb: _browser.crumb,
                      onOpen: _browser.open,
                      addLabel: widget.reconnect != null
                          ? l10n.foldersUseThis
                          : (atStart && encryption == Encryption.crypt
                                ? l10n.foldersUseWholeRemote
                                : l10n.foldersAddThis),
                      note: atStart && encryption == Encryption.plain ? l10n.foldersOpenToAdd : null,
                      onAdd: (atStart && encryption == Encryption.plain) || path.isEmpty
                          ? null
                          : () => _add(path.last, encryption),
                    ),
                  },
                ),
              ],
            ),
    );
  }
}
