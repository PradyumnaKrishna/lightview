// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/folder_entry.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../timeline/timeline_view.dart';
import 'library_strings.dart';

/// The library folders as Drive has them: a folder with photos shows its
/// subfolders as chips above its grid; one with only subfolders, a list.
class FoldersPage extends ConsumerWidget {
  const FoldersPage({super.key, required this.path});

  /// Below the library folder; "" for the library folder itself.
  final String path;

  static const _chipsHeight = minTouchTarget + Space.s;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final scope = folderScope(path);
    final folders = ref.watch(foldersProvider(path));
    final days = ref.watch(daysProvider(scope));
    void open(String path) => context.push(Routes.folder(path));
    final subfolders = folders.value ?? const [];
    final withPhotos = days.value?.isNotEmpty ?? false;
    return Scaffold(
      appBar: AppBar(
        // The path as breadcrumbs: "Folders › 2024 › 07 July".
        // The engine's keys start with the library folder's ID ("1:2024/07 July"), never shown.
        title: Text(
          [
            LibraryStrings.folders,
            if (path.isNotEmpty) ...path.substring(path.indexOf(':') + 1).split('/'),
          ].join(' › '),
        ),
        bottom: withPhotos && subfolders.isNotEmpty
            ? PreferredSize(
                preferredSize: const Size.fromHeight(_chipsHeight),
                child: SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  padding: const EdgeInsets.symmetric(horizontal: Space.l),
                  child: Row(
                    spacing: Space.s,
                    children: [
                      for (final f in subfolders)
                        ActionChip(
                          avatar: const Icon(Icons.folder_outlined),
                          label: Text(f.name),
                          onPressed: () => open(f.path),
                        ),
                    ],
                  ),
                ),
              )
            : null,
      ),
      // A refresh keeps what is shown (the folder's grid stays mounted); the error and
      // loading views come only before both first load.
      body: switch ((folders, days)) {
        (AsyncError(hasValue: false), _) || (_, AsyncError(hasValue: false)) => StateView.error(
          title: CommonStrings.loadFailed,
          action: FilledButton(
            onPressed: () => ref
              ..invalidate(foldersProvider(path))
              ..invalidate(daysProvider(scope)),
            child: const Text(CommonStrings.tryAgain),
          ),
        ),
        (AsyncValue(hasValue: true), AsyncValue(hasValue: true)) when withPhotos => TimelineView(
          scope: scope,
          emptyTitle: LibraryStrings.emptyFolder,
        ),
        (AsyncValue(hasValue: true), AsyncValue(hasValue: true)) when subfolders.isEmpty => const StateView.empty(
          icon: Icons.folder_outlined,
          title: LibraryStrings.emptyFolder,
        ),
        (AsyncValue(hasValue: true), AsyncValue(hasValue: true)) => ListView(
          children: [for (final f in subfolders) _FolderRow(folder: f, onTap: () => open(f.path))],
        ),
        _ => const StateView.loading(),
      },
    );
  }
}

/// A folder in the list, with how many folders and items it holds. Its subfolders are
/// asked for as the row is built, so only rows on screen ask, and opening the folder
/// reuses the answer while the row is still shown.
class _FolderRow extends ConsumerWidget {
  const _FolderRow({required this.folder, required this.onTap});

  final FolderEntry folder;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final inside = ref.watch(foldersProvider(folder.path)).value?.length ?? 0;
    final counts = LibraryStrings.folderCounts(folders: inside, itemCount: folder.items);
    return ListRow(
      title: folder.name,
      subtitle: counts.isEmpty ? null : counts,
      icon: Icons.folder_outlined,
      trailing: const Icon(Icons.chevron_right),
      onTap: onTap,
    );
  }
}
