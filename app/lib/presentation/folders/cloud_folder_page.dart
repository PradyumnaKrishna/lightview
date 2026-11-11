// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'folder_scan_line.dart';
import 'folders_strings.dart';

/// A library folder's page: its name on this phone, what it
/// holds, its photos, which of its subfolders this phone shows, and removing it from
/// this phone. Nothing here changes Drive.
class CloudFolderPage extends ConsumerWidget {
  const CloudFolderPage({super.key, required this.id});

  /// Null when the link named none, which shows as a folder no longer in the library.
  final int? id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = this.id;
    final folders = ref.watch(libraryFoldersProvider);
    final subfolders = id == null ? const AsyncData(<Subfolder>[]) : ref.watch(subfoldersProvider(id));
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    return PageScaffold(
      title: folder?.name ?? '',
      actions: [
        if (folder != null)
          IconButton(
            icon: const Icon(Icons.edit_outlined),
            tooltip: 'Rename',
            onPressed: () => _rename(context, folder),
          ),
      ],
      body: AsyncBody(
        values: [folders, subfolders],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () {
          ref.invalidate(libraryFoldersProvider);
          if (id != null) ref.invalidate(subfoldersProvider(id));
        },
        builder: (context) => folder == null
            // Removed meanwhile, on this page or by a restore.
            ? const StateView.empty(icon: Icons.folder_off_outlined, title: 'This folder is no longer in your library')
            : _Body(folder: folder, subfolders: subfolders.requireValue),
      ),
    );
  }

  Future<void> _rename(BuildContext context, LibraryFolder folder) async {
    final container = ProviderScope.containerOf(context);
    final name = await askText(
      context,
      title: 'Rename folder',
      message: 'Only on this phone. The folder in Drive keeps its name.',
      action: 'Rename',
      initial: folder.name,
      // Limited without a counter: a folder's name is rarely near it.
      inputFormatters: [LengthLimitingTextInputFormatter(100)],
      textCapitalization: TextCapitalization.sentences,
    );
    if (name == null || name == folder.name) return;
    final renamed = await container.read(sourcesClientProvider).renameFolder(folder.id, name);
    container.invalidate(libraryFoldersProvider);
    if (!renamed && context.mounted) showToast(context, 'Couldn\'t rename this folder', kind: ToastKind.error);
  }
}

class _Body extends ConsumerWidget {
  const _Body({required this.folder, required this.subfolders});

  final LibraryFolder folder;
  final List<Subfolder> subfolders;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final container = ProviderScope.containerOf(context);
    final sources = ref.read(sourcesClientProvider);
    final problems = [
      if (folder.missing > 0) '${formatCount(folder.missing)} not found',
      if (folder.unreadable > 0) '${formatCount(folder.unreadable)} unreadable',
      if (folder.awaitingDetails > 0) '${formatCount(folder.awaitingDetails)} waiting for details',
    ];
    return ListView(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, Space.s),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.s,
            children: [
              Text(FoldersStrings.counts(folder), style: Theme.of(context).textTheme.titleMedium),
              if (problems.isNotEmpty) Text(problems.join(' · '), style: TextStyle(color: palette.muted)),
              FolderScanLine(scan: folder.scan),
              const SizedBox(height: Space.xs),
              FilledButton.tonalIcon(
                onPressed: () => context.push(Routes.folder('${folder.id}:')),
                icon: const Icon(Icons.photo_library_outlined),
                label: const Text(FoldersStrings.open),
              ),
            ],
          ),
        ),
        if (subfolders.isNotEmpty) ...[
          const GroupTitle('Subfolders', subtitle: 'Unticked folders are hidden here. Nothing is deleted.'),
          for (final s in subfolders) _SubfolderTile(key: ValueKey(s.name), folderId: folder.id, subfolder: s),
        ],
        const GroupTitle('This phone'),
        ListRow(
          icon: Icons.link,
          title: 'Reconnect',
          subtitle: 'If the folder moved in Drive. Its photos stay.',
          onTap: () => context.push(Routes.reconnectFolder(folder.id, folder.name)),
        ),
        ListRow(
          icon: Icons.remove_circle_outline,
          title: 'Remove from this phone',
          destructive: true,
          onTap: () async {
            final sure = await confirm(
              context,
              title: 'Remove this folder?',
              message: 'Its photos leave this phone. Drive doesn\'t change. Favorites and albums return if you add it again.',
              action: 'Remove',
              destructive: true,
            );
            if (!sure) return;
            await sources.removeFolder(folder.id);
            container.invalidate(libraryFoldersProvider);
            if (context.mounted) context.pop();
          },
        ),
      ],
    );
  }
}

/// A subfolder with its tick: shown or hidden on this phone. The tick moves at once and
/// takes no tap until the engine answers; if that fails, it goes back and says so.
class _SubfolderTile extends ConsumerStatefulWidget {
  const _SubfolderTile({super.key, required this.folderId, required this.subfolder});

  final int folderId;
  final Subfolder subfolder;

  @override
  ConsumerState<_SubfolderTile> createState() => _SubfolderTileState();
}

class _SubfolderTileState extends ConsumerState<_SubfolderTile> {
  /// The tick asked for, shown until the subfolders load again with it; null shows theirs.
  bool? _asked;
  bool _busy = false;

  @override
  void didUpdateWidget(_SubfolderTile old) {
    super.didUpdateWidget(old);
    if (widget.subfolder != old.subfolder) _asked = null;
  }

  Future<void> _show(bool shown) async {
    setState(() {
      _asked = shown;
      _busy = true;
    });
    final container = ProviderScope.containerOf(context);
    try {
      await ref.read(sourcesClientProvider).showSubfolder(widget.folderId, widget.subfolder.name, shown: shown);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _asked = null;
        _busy = false;
      });
      showToast(context, shown ? 'Couldn\'t show this folder' : 'Couldn\'t hide this folder', kind: ToastKind.error);
      return;
    }
    // The library's grids follow on their own: the change moves the library generation.
    container
      ..invalidate(subfoldersProvider(widget.folderId))
      ..invalidate(libraryFoldersProvider);
    if (mounted) setState(() => _busy = false);
  }

  @override
  Widget build(BuildContext context) => CheckboxListTile(
    value: _asked ?? widget.subfolder.shown,
    title: Text(widget.subfolder.name),
    subtitle: Text(FoldersStrings.files(widget.subfolder.files), style: TextStyle(color: context.palette.muted)),
    onChanged: _busy ? null : (shown) => _show(shown!),
  );
}
