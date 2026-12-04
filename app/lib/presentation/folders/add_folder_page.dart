// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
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
  var _encryption = Encryption.plain;

  final List<PickableFolder> _path = [];
  late Future<Browse> _browse = _top();

  Future<Browse> _start(Future<Browse> browse, {required String unnamed}) {
    _path.clear();
    return browse.then((b) {
      if (b is BrowseAt && mounted) setState(() => _path.add((id: b.id, name: b.name.isEmpty ? unnamed : b.name)));
      return b;
    });
  }

  Future<Browse> _top() => _start(
    ref.read(sourcesClientProvider).browseTop(_encryption),
    unnamed: _encryption == Encryption.plain ? context.l10n.foldersMyDrive : '',
  );

  void _restart() => setState(() {
    _browse = _top();
  });

  void _open(PickableFolder folder) => setState(() {
    _path.add(folder);
    _browse = ref.read(sourcesClientProvider).browse(folder.id, _encryption);
  });

  void _crumb(int depth) => setState(() {
    _path.removeRange(depth + 1, _path.length);
    _browse = ref.read(sourcesClientProvider).browse(_path.last.id, _encryption);
  });

  Future<void> _import() async {
    final result = await ref.read(sourcesClientProvider).importCrypt();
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
    setState(() {
      _browse = _start(ref.read(sourcesClientProvider).browseLink(link, _encryption), unnamed: l10n.foldersLinked);
    });
  }

  Future<void> _add(PickableFolder folder) async {
    final container = ProviderScope.containerOf(context);
    final sources = ref.read(sourcesClientProvider);
    final reconnect = widget.reconnect;
    final l10n = context.l10n;
    final result = reconnect == null
        ? await sources.addFolder(folder, _encryption)
        : await sources.reconnectFolder(reconnect.id, folder, _encryption);
    if (!mounted) return;
    switch (result) {
      case FolderAdded() when reconnect != null:
        container
          ..invalidate(libraryFoldersProvider)
          ..invalidate(daysProvider);
        showToast(context, l10n.foldersReconnected);
        context.pop();
      case FolderAdded():
        container
          ..invalidate(libraryFoldersProvider)
          ..invalidate(daysProvider);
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
    // Browsing signed out failed; signing in starts it again.
    ref.listen(accountProvider, (before, now) {
      if (before?.value == null && now.value != null) _restart();
    });
    final signedIn = ref.watch(accountProvider).value != null;
    // My Drive itself is not a library folder; the crypt remote's own folder is "the whole remote".
    final atStart = _path.length <= 1;
    final l10n = context.l10n;
    return PageScaffold(
      title: widget.reconnect == null ? l10n.foldersAddTitle : l10n.foldersReconnectTitle(widget.reconnect!.name),
      body: !signedIn
          ? StateView.empty(
              icon: Icons.cloud_outlined,
              title: l10n.foldersSignInTitle,
              message: l10n.foldersSignInMessage,
              action: AppButton(onPressed: () => signIn(context), label: l10n.commonSignIn),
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
                    selected: {_encryption},
                    onSelectionChanged: (s) {
                      _encryption = s.single;
                      _restart();
                    },
                  ),
                ),
                Expanded(
                  child: FutureBuilder(
                    // A new browse never shows the last one's folders while it waits.
                    key: ObjectKey(_browse),
                    future: _browse,
                    builder: (context, snapshot) => switch (snapshot.data) {
                      null when snapshot.hasError => StateView.error(
                        title: l10n.foldersCause(Cause.unknown.name),
                        action: AppButton(onPressed: _restart, label: l10n.commonOpen),
                      ),
                      null => const StateView.loading(),
                      BrowseNoConfig() => StateView.empty(
                        icon: Icons.key_outlined,
                        title: l10n.foldersImportConf,
                        message: l10n.foldersNoConfigMessage,
                        action: AppButton(onPressed: _import, label: l10n.foldersImportConf),
                      ),
                      BrowseNotFound() => StateView.empty(
                        icon: Icons.link,
                        title: l10n.foldersPasteLink,
                        message: l10n.foldersNotFoundMessage,
                        action: AppButton(onPressed: _pasteLink, label: l10n.foldersPasteLink),
                      ),
                      BrowseFailed(:final cause) => StateView.error(
                        title: l10n.foldersCause(cause.name),
                        action: AppButton(onPressed: _restart, label: l10n.commonOpen),
                      ),
                      BrowseAt(:final folders) => FolderBrowser(
                        crumbs: [for (final f in _path) f.name],
                        folders: folders,
                        onCrumb: _crumb,
                        onOpen: _open,
                        addLabel: widget.reconnect != null
                            ? l10n.foldersUseThis
                            : (atStart && _encryption == Encryption.crypt
                                  ? l10n.foldersUseWholeRemote
                                  : l10n.foldersAddThis),
                        note: atStart && _encryption == Encryption.plain ? l10n.foldersOpenToAdd : null,
                        onAdd: (atStart && _encryption == Encryption.plain) || _path.isEmpty
                            ? null
                            : () => _add(_path.last),
                      ),
                    },
                  ),
                ),
              ],
            ),
    );
  }
}
