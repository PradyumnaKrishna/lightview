// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import 'albums_page.dart';
import 'item_grid_page.dart';
import 'library_strings.dart';

class AlbumPage extends ConsumerWidget {
  const AlbumPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final album = ref.watch(albumsProvider).value?.where((a) => a.id == id).firstOrNull;
    final engine = ref.read(engineProvider);

    return ItemGridPage(
      scope: albumScope(id),
      title: album?.name ?? '',
      emptyTitle: LibraryStrings.emptyAlbum,
      actions: [
        PopupMenuButton<_Action>(
          onSelected: (action) async {
            switch (action) {
              case _Action.rename:
                final name = await askAlbumName(
                  context,
                  title: LibraryStrings.rename,
                  action: LibraryStrings.save,
                  initial: album?.name ?? '',
                );
                if (name != null) await engine.renameAlbum(id, name);
              case _Action.newestCover:
                await engine.setAlbumCover(id, null);
              case _Action.delete:
                final sure = await showDialog<bool>(
                  context: context,
                  builder: (context) => AlertDialog(
                    title: const Text(LibraryStrings.deleteAlbum),
                    content: const Text(LibraryStrings.deleteAlbumMessage),
                    actions: [
                      TextButton(
                        onPressed: () => Navigator.pop(context, false),
                        child: const Text(LibraryStrings.cancel),
                      ),
                      FilledButton(
                        onPressed: () => Navigator.pop(context, true),
                        child: const Text(LibraryStrings.delete),
                      ),
                    ],
                  ),
                );
                if (sure != true) return;
                await engine.deleteAlbum(id);
                if (context.mounted) context.pop();
            }
            // Renaming, a new cover or a deletion reorders the albums; the items stay.
            ref.invalidate(albumsProvider);
          },
          itemBuilder: (_) => const [
            PopupMenuItem(value: _Action.rename, child: Text(LibraryStrings.rename)),
            PopupMenuItem(value: _Action.newestCover, child: Text(LibraryStrings.useNewestAsCover)),
            PopupMenuItem(value: _Action.delete, child: Text(LibraryStrings.deleteAlbum)),
          ],
        ),
      ],
    );
  }
}

enum _Action { rename, newestCover, delete }
