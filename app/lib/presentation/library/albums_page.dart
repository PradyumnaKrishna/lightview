// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/album.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'library_strings.dart';

class AlbumsPage extends ConsumerWidget {
  const AlbumsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) => Scaffold(
    appBar: AppBar(title: const Text(LibraryStrings.albums)),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: () async {
        final name = await askAlbumName(context, title: LibraryStrings.newAlbum, action: LibraryStrings.create);
        if (name == null) return;
        await ref.read(engineProvider).createAlbum(name);
        ref.invalidate(albumsProvider);
      },
      icon: const Icon(Icons.add),
      label: const Text(LibraryStrings.newAlbum),
    ),
    body: switch (ref.watch(albumsProvider)) {
      AsyncData(value: final albums) when albums.isEmpty => const StateView.empty(
        icon: Icons.photo_album_outlined,
        title: LibraryStrings.noAlbums,
      ),
      AsyncData(value: final albums) => GridView.extent(
        maxCrossAxisExtent: 200,
        childAspectRatio: 0.8,
        padding: EdgeInsets.fromLTRB(
          Space.l,
          Space.l,
          Space.l,
          MediaQuery.paddingOf(context).bottom + Space.l + minTouchTarget + Space.xxl,
        ),
        mainAxisSpacing: Space.m,
        crossAxisSpacing: Space.m,
        children: [for (final album in albums) _AlbumCard(album: album)],
      ),
      AsyncError() => StateView.error(
        title: LibraryStrings.loadFailed,
        action: FilledButton(onPressed: () => ref.invalidate(albumsProvider), child: const Text(LibraryStrings.retry)),
      ),
      _ => const StateView.loading(),
    },
  );
}

class _AlbumCard extends StatelessWidget {
  const _AlbumCard({required this.album});

  final AlbumSummary album;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return InkWell(
      borderRadius: BorderRadius.circular(Radii.m),
      onTap: () => context.push(Routes.album(album.id)),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          // The cover shows once previews exist; the placeholder until then.
          Expanded(
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: context.palette.placeholder,
                borderRadius: BorderRadius.circular(Radii.m),
              ),
              child: const SizedBox.expand(),
            ),
          ),
          const SizedBox(height: Space.s),
          Text(album.name, style: text.titleSmall, maxLines: 1, overflow: TextOverflow.ellipsis),
          Text(LibraryStrings.items(album.count), style: text.bodySmall),
        ],
      ),
    );
  }
}

Future<String?> askAlbumName(
  BuildContext context, {
  required String title,
  required String action,
  String initial = '',
}) => showDialog<String>(
  context: context,
  builder: (_) => _AlbumNameDialog(title: title, action: action, initial: initial),
);

/// Owns its text controller, which must outlive the dialog's closing animation.
class _AlbumNameDialog extends StatefulWidget {
  const _AlbumNameDialog({required this.title, required this.action, required this.initial});

  final String title;
  final String action;
  final String initial;

  @override
  State<_AlbumNameDialog> createState() => _AlbumNameDialogState();
}

class _AlbumNameDialogState extends State<_AlbumNameDialog> {
  late final _name = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(widget.title),
    content: TextField(
      controller: _name,
      autofocus: true,
      maxLength: 100,
      decoration: const InputDecoration(labelText: LibraryStrings.albumName),
    ),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context), child: const Text(LibraryStrings.cancel)),
      ListenableBuilder(
        listenable: _name,
        builder: (context, _) => FilledButton(
          onPressed: _name.text.trim().isEmpty ? null : () => Navigator.pop(context, _name.text.trim()),
          child: Text(widget.action),
        ),
      ),
    ],
  );
}
