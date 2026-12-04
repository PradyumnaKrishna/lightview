// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/album.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'albums_page.dart';
import 'item_grid_page.dart';

class AlbumPage extends ConsumerWidget {
  const AlbumPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final album = ref.watch(albumsProvider).value?.where((a) => a.id == id).firstOrNull;
    final choices = ref.read(choicesClientProvider);
    final l10n = context.l10n;

    return ItemGridPage(
      scope: albumScope(id),
      title: album?.name ?? '',
      emptyTitle: l10n.libraryAlbumEmpty,
      actions: [
        PopupMenuButton<_Action>(
          onSelected: (action) async {
            AlbumChange? change;
            switch (action) {
              case _Action.rename:
                final name = await askAlbumName(
                  context,
                  title: l10n.libraryAlbumRename,
                  action: l10n.commonSave,
                  initial: album?.name ?? '',
                );
                if (name != null) change = await choices.renameAlbum(id, name);
              case _Action.newestCover:
                change = await choices.setAlbumCover(id, null);
              case _Action.delete:
                final sure = await confirm(
                  context,
                  title: l10n.libraryAlbumDelete,
                  message: l10n.libraryAlbumDeleteMessage,
                  action: l10n.commonDelete,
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
                if (action != _Action.delete) showToast(context, albumNotChangedText(l10n, change));
                context.pop();
              case AlbumChange.invalidName || AlbumChange.notReady:
                showToast(context, albumNotChangedText(l10n, change), kind: ToastKind.error);
            }
          },
          itemBuilder: (_) => [
            PopupMenuItem(value: _Action.rename, child: Text(l10n.libraryAlbumRename)),
            PopupMenuItem(value: _Action.newestCover, child: Text(l10n.libraryAlbumUseNewestCover)),
            PopupMenuItem(value: _Action.delete, child: Text(l10n.libraryAlbumDelete)),
          ],
        ),
      ],
    );
  }
}

enum _Action { rename, newestCover, delete }
