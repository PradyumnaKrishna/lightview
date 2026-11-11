// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/health.dart';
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
import 'folder_title.dart';
import 'folders_strings.dart';

/// A library folder's page: its name on this phone, what it
/// holds, its photos, which of its folders this phone shows, and removing it from this
/// phone. Nothing here changes Drive.
class CloudFolderPage extends ConsumerWidget {
  const CloudFolderPage({super.key, required this.id});

  /// Null when the link named none, which shows as a folder no longer in the library.
  final int? id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = this.id;
    final folders = ref.watch(libraryFoldersProvider);
    final subfolders = id == null
        ? const AsyncData(<Subfolder>[])
        : ref.watch(subfoldersProvider((folderId: id, path: '')));
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    return PageScaffold(
      // The name heads the card below.
      title: '',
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
          if (id != null) ref.invalidate(subfoldersProvider((folderId: id, path: '')));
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
    return ListView(
      children: [
        Card(
          margin: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, Space.s),
          color: palette.surface,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.m, Space.m),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                FolderTitle(folder: folder, counts: FoldersStrings.counts(folder.photos, folder.videos)),
                Row(
                  children: [
                    if (folder.encryption == Encryption.crypt)
                      Text(FoldersStrings.encrypted, style: TextStyle(color: palette.muted)),
                    const Spacer(),
                    FilledButton.tonal(
                      onPressed: () => context.push(Routes.folder('${folder.id}:')),
                      child: const Text(FoldersStrings.open),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
        // Only what needs a look, each where it can be answered when it can.
        if (folder.missing > 0) ListRow(icon: Icons.warning_amber, title: '${formatCount(folder.missing)} not found'),
        if (folder.unreadable > 0)
          ListRow(
            icon: Icons.warning_amber,
            title: '${formatCount(folder.unreadable)} unreadable',
            trailing: Icon(Icons.chevron_right, color: palette.muted),
            onTap: () => context.push(Routes.healthGroup(ProblemGroup.unreadable)),
          ),
        if (folder.awaitingDetails > 0)
          ListRow(icon: Icons.schedule, title: '${formatCount(folder.awaitingDetails)} waiting for details'),
        _Subfolders(folderId: folder.id, subfolders: subfolders),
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

/// Folder [path] inside library folder [id]: the folders directly inside it, each with
/// its tick, opening further in the same way.
class CloudSubfolderPage extends ConsumerWidget {
  const CloudSubfolderPage({super.key, required this.id, required this.path});

  /// The library folder's ID in the engine; null when the link named none.
  final int? id;

  /// Below the library folder's root, as [Subfolder.path] has it.
  final String path;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = this.id;
    // No folder, or gone meanwhile: the library folder removed, or a rebuilt catalog.
    const none = StateView.empty(icon: Icons.folder_off_outlined, title: 'No folders here');
    if (id == null) return PageScaffold(title: path.split('/').last, body: none);
    final at = (folderId: id, path: path);
    final subfolders = ref.watch(subfoldersProvider(at));
    return PageScaffold(
      title: path.split('/').last,
      body: AsyncBody(
        values: [subfolders],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(subfoldersProvider(at)),
        builder: (context) => subfolders.requireValue.isEmpty
            ? none
            : ListView(
                children: [_Subfolders(folderId: id, subfolders: subfolders.requireValue, divider: false)],
              ),
      ),
    );
  }
}

/// Folders inside a folder with their ticks, under a title saying what a tick does.
class _Subfolders extends StatelessWidget {
  const _Subfolders({required this.folderId, required this.subfolders, this.divider = true});

  final int folderId;
  final List<Subfolder> subfolders;
  final bool divider;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      if (subfolders.isNotEmpty)
        GroupTitle(
          'Subfolders',
          subtitle: 'Unticking a folder hides only the photos directly in it. Nothing is deleted.',
          divider: divider,
        ),
      for (final s in subfolders) _SubfolderTile(key: ValueKey(s.path), folderId: folderId, subfolder: s),
    ],
  );
}

/// A folder with its tick: shown or hidden on this phone, filled in part while shown
/// with a folder somewhere inside it hidden. Tapping the tick moves only this folder's own:
/// a shown folder (filled or in part) hides, a hidden one shows. The tick moves at once and
/// takes no tap until the engine answers; if that fails, it goes back and says so. A
/// folder with folders inside opens them.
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
      await ref.read(sourcesClientProvider).showSubfolder(widget.folderId, widget.subfolder.path, shown: shown);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _asked = null;
        _busy = false;
      });
      showToast(context, shown ? 'Couldn\'t show this folder' : 'Couldn\'t hide this folder', kind: ToastKind.error);
      return;
    }
    // Every listing, as the folders above it fill in part or in full; the library's
    // grids follow on their own: the change moves the library generation.
    container
      ..invalidate(subfoldersProvider)
      ..invalidate(libraryFoldersProvider);
    if (mounted) setState(() => _busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final s = widget.subfolder;
    final shown = _asked ?? s.shown;
    final files = s.photos + s.videos;
    final open = s.hasChildren ? () => context.push(Routes.cloudSubfolder(widget.folderId, s.path)) : null;
    return ListTile(
      contentPadding: const EdgeInsets.only(left: Space.xs, right: Space.l),
      leading: Checkbox(
        tristate: true,
        // Shown with a hidden folder inside: the square fill other apps use.
        value: shown ? (s.hiddenBelow ? null : true) : false,
        onChanged: _busy ? null : (_) => _show(!shown),
      ),
      title: Text(s.name),
      subtitle: files == 0
          ? null
          : Text(FoldersStrings.counts(s.photos, s.videos), style: TextStyle(color: context.palette.muted)),
      trailing: open == null ? null : Icon(Icons.chevron_right, color: context.palette.muted),
      onTap: open ?? (_busy ? null : () => _show(!shown)),
    );
  }
}
