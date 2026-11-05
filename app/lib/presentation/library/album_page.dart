// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/album.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'albums_page.dart';
import 'item_grid_page.dart';
import 'library_strings.dart';

class AlbumPage extends ConsumerWidget {
  const AlbumPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final album = ref.watch(albumsProvider).value?.where((a) => a.id == id).firstOrNull;
    final choices = ref.read(choicesClientProvider);

    return ItemGridPage(
      scope: albumScope(id),
      title: album?.name ?? '',
      emptyTitle: LibraryStrings.emptyAlbum,
      actions: [
        PopupMenuButton<_Action>(
          onSelected: (action) async {
            AlbumChange? change;
            switch (action) {
              case _Action.rename:
                final name = await askAlbumName(
                  context,
                  title: LibraryStrings.rename,
                  action: LibraryStrings.save,
                  initial: album?.name ?? '',
                );
                if (name != null) change = await choices.renameAlbum(id, name);
              case _Action.newestCover:
                change = await choices.setAlbumCover(id, null);
              case _Action.delete:
                final sure = await confirm(
                  context,
                  title: LibraryStrings.deleteAlbum,
                  message: LibraryStrings.deleteAlbumMessage,
                  action: LibraryStrings.delete,
                );
                if (!sure) return;
                // Deleted here or meanwhile, the album is gone either way.
                await choices.deleteAlbum(id);
                change = AlbumChange.gone;
            }
            if (change == null) return;
            // Renaming, a new cover or a deletion reorders the albums; the items stay.
            ref.invalidate(albumsProvider);
            if (!context.mounted) return;
            switch (change) {
              case AlbumChange.done:
                break;
              case AlbumChange.gone:
                if (action != _Action.delete) showToast(context, LibraryStrings.albumNotChanged(change));
                context.pop();
              case AlbumChange.invalidName || AlbumChange.notReady:
                showToast(context, LibraryStrings.albumNotChanged(change), kind: ToastKind.error);
            }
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
