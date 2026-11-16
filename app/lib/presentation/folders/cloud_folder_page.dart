// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../common_strings.dart';
import 'folders_strings.dart';
import 'own_photos_section.dart';
import 'subfolder_tile.dart';

class CloudFolderPage extends ConsumerWidget {
  const CloudFolderPage({super.key, required this.id, this.path = ''});

  /// Null when the link named none, which shows as a folder no longer in the library.
  final int? id;

  /// Below the library folder's root, as [Subfolder.path] has it; "" for the root.
  final String path;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = this.id;
    final folders = ref.watch(libraryFoldersProvider);
    final folder = folders.value?.where((f) => f.id == id).firstOrNull;
    final top = path.isEmpty;
    final at = (folderId: id ?? -1, path: path);
    final subfolders = id == null ? const AsyncData(<Subfolder>[]) : ref.watch(subfoldersProvider(at));
    // Whether this folder is hidden is its parent's to say; the library folder never is.
    final parent = (folderId: at.folderId, path: path.contains('/') ? path.substring(0, path.lastIndexOf('/')) : '');
    final self = top || id == null
        ? null
        : ref.watch(subfoldersProvider(parent)).value?.where((s) => s.path == path).firstOrNull;
    final hidden = self == null || self.shown
        ? null
        : self.everywhere
        ? 'Hidden on all devices'
        : 'Hidden on this phone';
    return PageScaffold(
      title: top ? folder?.name ?? '' : path.split('/').last,
      actions: [
        if (top && folder != null) ...[
          IconButton(
            icon: const Icon(Icons.edit_outlined),
            tooltip: 'Rename',
            onPressed: () => _rename(context, folder),
          ),
          PopupMenuButton<bool>(
            onSelected: (fromLibrary) => _remove(context, folder, fromLibrary: fromLibrary),
            itemBuilder: (_) => const [
              PopupMenuItem(value: false, child: Text('Remove from this phone')),
              PopupMenuItem(value: true, child: Text('Remove from library')),
            ],
          ),
        ],
      ],
      body: AsyncBody(
        values: [folders, subfolders],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(libraryFoldersProvider)
          ..invalidate(subfoldersProvider(at)),
        builder: (context) => folder == null
            // Removed meanwhile, on this page or by a restore.
            ? const StateView.empty(icon: Icons.folder_off_outlined, title: 'This folder is no longer in your library')
            : CustomScrollView(
                slivers: [
                  SliverList.list(
                    children: [
                      for (final s in subfolders.requireValue)
                        SubfolderTile(key: ValueKey(s.path), folderId: folder.id, subfolder: s),
                      if (top) _ThisFolder(folder: folder, divider: subfolders.requireValue.isNotEmpty),
                    ],
                  ),
                  OwnPhotosSection(
                    scope: folderScope('${folder.id}:$path'),
                    hidden: hidden,
                    divider: top || subfolders.requireValue.isNotEmpty,
                  ),
                ],
              ),
      ),
    );
  }

  Future<void> _rename(BuildContext context, LibraryFolder folder) async {
    final container = ProviderScope.containerOf(context);
    final name = await askText(
      context,
      title: 'Rename folder',
      message: 'On all your devices. Drive keeps its own name.',
      action: 'Rename',
      initial: folder.name,
      // Limited without a counter: a folder's name is rarely near it.
      inputFormatters: [LengthLimitingTextInputFormatter(100)],
      textCapitalization: TextCapitalization.sentences,
    );
    if (name == null || name == folder.name) return;
    final renamed = await container.read(sourcesClientProvider).renameFolder(folder.id, name);
    container.invalidate(libraryFoldersProvider);
    if (!context.mounted) return;
    switch (renamed) {
      case RenameFolderResult.renamed:
        break;
      case RenameFolderResult.notFound:
        showToast(context, 'Couldn\'t rename this folder', kind: ToastKind.error);
      case RenameFolderResult.invalidName:
        showToast(context, 'A folder\'s name needs 1 to 100 characters', kind: ToastKind.error);
    }
  }

  Future<void> _remove(BuildContext context, LibraryFolder folder, {required bool fromLibrary}) async {
    final container = ProviderScope.containerOf(context);
    final sure = await confirm(
      context,
      title: fromLibrary ? 'Remove from library?' : 'Remove from this phone?',
      message: fromLibrary
          ? 'No device will show it. Favorites, albums and backups stay; Drive doesn\'t change.'
          : 'Your other devices keep it. Favorites, albums and backups stay.',
      action: 'Remove',
      destructive: true,
    );
    if (!sure) return;
    await container.read(sourcesClientProvider).removeFolder(folder.id, fromLibrary: fromLibrary);
    container
      ..invalidate(libraryFoldersProvider)
      ..invalidate(notShownFoldersProvider);
    if (context.mounted) context.pop();
  }
}

class _ThisFolder extends StatelessWidget {
  const _ThisFolder({required this.folder, required this.divider});

  final LibraryFolder folder;

  final bool divider;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        GroupTitle('This folder', divider: divider),
        if (folder.missing > 0)
          ListRow(
            title: FoldersStrings.gone(folder.missing),
            trailing: Icon(Icons.chevron_right, color: context.palette.muted),
            onTap: () => context.push(Routes.gone(folderId: folder.id)),
          ),
        ListRow(
          title: 'Reconnect',
          subtitle: 'If it moved in Drive. Its photos stay.',
          onTap: () => context.push(Routes.reconnectFolder(folder.id, folder.name)),
        ),
      ],
    );
  }
}
