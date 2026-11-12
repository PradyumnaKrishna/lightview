// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folders_strings.dart';

class AddFolderPage extends ConsumerStatefulWidget {
  const AddFolderPage({super.key, this.reconnect});

  final ({int id, String name})? reconnect;

  @override
  ConsumerState<AddFolderPage> createState() => _AddFolderPageState();
}

class _AddFolderPageState extends ConsumerState<AddFolderPage> {
  var _encryption = Encryption.plain;

  final List<PickableFolder> _path = [];
  late Future<Browse> _browse = _start(ref.read(sourcesClientProvider).browseTop(_encryption));

  /// Browses from a new start: its folder, once found, is the first breadcrumb.
  Future<Browse> _start(Future<Browse> browse) {
    _path.clear();
    return browse.then((b) {
      if (b is BrowseAt && mounted) setState(() => _path.add((id: b.id, name: b.name)));
      return b;
    });
  }

  void _restart() => setState(() {
    _browse = _start(ref.read(sourcesClientProvider).browseTop(_encryption));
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
      case CryptUnusable(:final reason):
        await tell(context, title: 'Import rclone.conf', message: reason);
      case CryptImportCancelled():
    }
  }

  Future<void> _pasteLink() async {
    final link = await askText(
      context,
      title: 'Paste a folder link',
      action: 'Open',
      label: 'Drive folder link',
      keyboardType: TextInputType.url,
    );
    if (link == null || !mounted) return;
    setState(() {
      _browse = _start(ref.read(sourcesClientProvider).browseLink(link, _encryption));
    });
  }

  Future<void> _add(PickableFolder folder) async {
    final container = ProviderScope.containerOf(context);
    final sources = ref.read(sourcesClientProvider);
    final reconnect = widget.reconnect;
    final result = reconnect == null
        ? await sources.addFolder(folder, _encryption)
        : await sources.reconnectFolder(reconnect.id, folder, _encryption);
    if (!mounted) return;
    switch (result) {
      case FolderAdded() when reconnect != null:
        container
          ..invalidate(libraryFoldersProvider)
          ..invalidate(daysProvider);
        showToast(context, 'Reconnected. Matching your photos at the new place…');
        context.pop();
      case FolderAdded():
        container
          ..invalidate(libraryFoldersProvider)
          ..invalidate(daysProvider);
        showToast(context, 'Added. Finding your photos…');
        context.go(Routes.photos);
      case FolderAlreadyAdded():
        showToast(context, 'That folder is already in your library');
      case FolderOverlaps(:final inside):
        await tell(
          context,
          title: 'Can\'t add this folder',
          message: FoldersStrings.overlaps(inside: inside),
        );
      case FolderUnreadable(:final cause):
        await tell(context, title: 'Can\'t add this folder', message: FoldersStrings.cause(cause));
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
    return PageScaffold(
      title: widget.reconnect == null
          ? FoldersStrings.addFolder
          : FoldersStrings.reconnectTitle(widget.reconnect!.name),
      body: !signedIn
          ? StateView.empty(
              icon: Icons.cloud_outlined,
              title: FoldersStrings.signInTitle,
              message: FoldersStrings.signInMessage,
              action: FilledButton(onPressed: () => signIn(context), child: const Text(FoldersStrings.signIn)),
            )
          : Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Padding(
                  padding: const EdgeInsets.all(Space.l),
                  child: SegmentedButton<Encryption>(
                    segments: const [
                      ButtonSegment(value: Encryption.plain, label: Text('A Drive folder')),
                      ButtonSegment(value: Encryption.crypt, label: Text('Encrypted (rclone)')),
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
                        title: FoldersStrings.cause(Cause.unknown),
                        action: FilledButton(onPressed: _restart, child: const Text('Open')),
                      ),
                      null => const StateView.loading(),
                      BrowseNoConfig() => StateView.empty(
                        icon: Icons.key_outlined,
                        title: 'Import rclone.conf',
                        message: 'Light View keeps only its crypt section, to read your encrypted folder.',
                        action: FilledButton(onPressed: _import, child: const Text('Import rclone.conf')),
                      ),
                      BrowseNotFound() => StateView.empty(
                        icon: Icons.link,
                        title: 'Paste a folder link',
                        message: 'The encrypted folder isn\'t where the config says. Paste its Drive link instead.',
                        action: FilledButton(onPressed: _pasteLink, child: const Text('Paste a folder link')),
                      ),
                      BrowseFailed(:final cause) => StateView.error(
                        title: FoldersStrings.cause(cause),
                        action: FilledButton(onPressed: _restart, child: const Text('Open')),
                      ),
                      BrowseAt(:final folders) => _Folders(
                        crumbs: [for (final f in _path) f.name],
                        folders: folders,
                        onCrumb: _crumb,
                        onOpen: _open,
                        addLabel: widget.reconnect != null
                            ? 'Use this folder'
                            : (atStart && _encryption == Encryption.crypt ? 'Use whole remote' : 'Add this folder'),
                        note: atStart && _encryption == Encryption.plain
                            ? 'Open the folder that holds your photos, then add it.'
                            : null,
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

/// Signs in through the system account picker; a failure says why, a cancel says nothing.
/// True once signed in.
Future<bool> signIn(BuildContext context) async {
  final container = ProviderScope.containerOf(context);
  final outcome = await container.read(sourcesClientProvider).signIn();
  container.invalidate(accountProvider);
  if (!context.mounted) return outcome is SignedIn;
  switch (outcome) {
    case SignedIn():
      return true;
    case SignInCancelled():
      break;
    case SignInOtherAccount(:final expected):
      await tell(context, title: 'Another account', message: FoldersStrings.otherAccount(expected));
    case SignInFailed(:final cause):
      showToast(context, FoldersStrings.cause(cause), kind: ToastKind.error);
  }
  return false;
}

class _Folders extends StatelessWidget {
  const _Folders({
    required this.crumbs,
    required this.folders,
    required this.onCrumb,
    required this.onOpen,
    required this.addLabel,
    required this.note,
    required this.onAdd,
  });

  final List<String> crumbs;
  final List<PickableFolder> folders;
  final ValueChanged<int> onCrumb;
  final ValueChanged<PickableFolder> onOpen;
  final String addLabel;

  /// Why [onAdd] is off here, when it is.
  final String? note;
  final VoidCallback? onAdd;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: Space.s),
        child: Row(
          children: [
            for (final (i, name) in crumbs.indexed) ...[
              if (i > 0) const Icon(Icons.chevron_right, size: IconSizes.small),
              TextButton(onPressed: i == crumbs.length - 1 ? null : () => onCrumb(i), child: Text(name)),
            ],
          ],
        ),
      ),
      Expanded(
        child: folders.isEmpty
            ? const StateView.empty(icon: Icons.folder_outlined, title: 'No folders inside')
            : ListView(
                children: [
                  for (final f in folders) ListRow(icon: Icons.folder_outlined, title: f.name, onTap: () => onOpen(f)),
                ],
              ),
      ),
      SafeArea(
        top: false,
        child: Padding(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            spacing: Space.s,
            children: [
              if (note case final note?)
                Text(
                  note,
                  textAlign: TextAlign.center,
                  style: TextStyle(color: context.palette.muted),
                ),
              FilledButton(onPressed: onAdd, child: Text(addLabel)),
            ],
          ),
        ),
      ),
    ],
  );
}
