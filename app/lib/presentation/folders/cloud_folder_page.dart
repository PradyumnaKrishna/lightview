// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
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
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'cloud_folders_page.dart';
import 'folders_strings.dart';

/// A library folder's page: its name on this phone, what it
/// holds, its photos, which of its subfolders this phone shows, and removing it from
/// this phone. Nothing here changes Drive.
class CloudFolderPage extends ConsumerWidget {
  const CloudFolderPage({super.key, required this.id});

  /// The library folder's ID in the engine.
  final int id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final folders = ref.watch(libraryFoldersProvider);
    final subfolders = ref.watch(subfoldersProvider(id));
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
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(subfoldersProvider(id)),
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
      maxLength: 100,
      textCapitalization: TextCapitalization.sentences,
    );
    if (name == null || name.trim() == folder.name) return;
    await container.read(sourcesClientProvider).renameFolder(folder.id, name.trim());
    container.invalidate(libraryFoldersProvider);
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
    final (IconData icon, Color color) = folderStateIcon(folder.scan, palette);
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
              Row(
                spacing: Space.xs,
                children: [
                  Icon(icon, size: IconSizes.small, color: color),
                  Expanded(child: Text(FoldersStrings.state(folder.scan))),
                ],
              ),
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
          const GroupTitle(
            'Subfolders',
            subtitle: 'Unticked ones are hidden on this phone and not read. Nothing is deleted.',
          ),
          for (final s in subfolders)
            CheckboxListTile(
              value: s.shown,
              title: Text(s.name),
              subtitle: Text('${formatCount(s.files)} files', style: TextStyle(color: palette.muted)),
              onChanged: (shown) async {
                await sources.showSubfolder(folder.id, s.name, shown: shown!);
                container
                  ..invalidate(subfoldersProvider(folder.id))
                  ..invalidate(libraryFoldersProvider)
                  ..invalidate(daysProvider);
              },
            ),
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
              message:
                  'Its photos leave this phone\'s library. Nothing in your Drive changes. '
                  'Favorites and albums come back if you add it again.',
              action: 'Remove',
              destructive: true,
            );
            if (!sure) return;
            await sources.removeFolder(folder.id);
            container
              ..invalidate(libraryFoldersProvider)
              ..invalidate(daysProvider);
            if (context.mounted) context.pop();
          },
        ),
      ],
    );
  }
}
