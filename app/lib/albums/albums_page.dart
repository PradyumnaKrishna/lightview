// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../browse/catalog_changes.dart';
import '../browse/item_grid_page.dart';
import '../browse/item_tile.dart';
import '../browse/selection.dart';
import '../engine/engine_api.g.dart';

/// The user's albums as cards, most recently changed first. Albums live on the
/// phone and hold items from any folder; nothing about them reaches the cloud.
class AlbumsPage extends StatefulWidget {
  const AlbumsPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<AlbumsPage> createState() => _AlbumsPageState();
}

class _AlbumsPageState extends State<AlbumsPage> {
  late Future<List<AlbumMessage>> _albums = widget.api.albums();
  StreamSubscription<void>? _changes;

  @override
  void initState() {
    super.initState();
    _changes = catalogChanges(widget.statusStream).listen((_) => _reload());
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    super.dispose();
  }

  void _reload() => setState(() {
    _albums = widget.api.albums();
  });

  Future<void> _create() async {
    final album = await createAlbumDialog(context, widget.api);
    if (album != null) _reload();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Albums')),
      floatingActionButton: FloatingActionButton.extended(
        // Tabs stay built side by side, so their buttons must not share the default hero tag.
        heroTag: null,
        onPressed: _create,
        icon: const Icon(Icons.add),
        label: const Text('New album'),
      ),
      body: FutureBuilder<List<AlbumMessage>>(
        future: _albums,
        builder: (context, snapshot) {
          final albums = snapshot.data;
          if (snapshot.hasError) return Center(child: Text('Could not load albums: ${snapshot.error}'));
          if (albums == null) return const Center(child: CircularProgressIndicator());
          if (albums.isEmpty) {
            return const Center(
              child: Padding(
                padding: EdgeInsets.all(32),
                child: Text(
                  'No albums yet. Create one here, or select photos and choose Album.',
                  textAlign: TextAlign.center,
                ),
              ),
            );
          }
          return GridView.builder(
            padding: const EdgeInsets.fromLTRB(12, 12, 12, 96),
            gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
              maxCrossAxisExtent: 200,
              mainAxisSpacing: 12,
              crossAxisSpacing: 12,
              childAspectRatio: 0.8,
            ),
            itemCount: albums.length,
            itemBuilder: (context, index) => _AlbumCard(
              album: albums[index],
              onOpen: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => AlbumPage(api: widget.api, statusStream: widget.statusStream, album: albums[index]),
                ),
              ),
            ),
          );
        },
      ),
    );
  }
}

class _AlbumCard extends StatelessWidget {
  const _AlbumCard({required this.album, required this.onOpen});

  final AlbumMessage album;
  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final cover = album.cover;
    final image = cover == null ? null : thumbnailImage(cover, MediaQuery.devicePixelRatioOf(context), extent: 200);
    return InkWell(
      onTap: onOpen,
      borderRadius: BorderRadius.circular(12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(
            child: ClipRRect(
              borderRadius: BorderRadius.circular(12),
              child: SizedBox.expand(
                child: image == null
                    ? ColoredBox(
                        color: theme.colorScheme.surfaceContainerHighest,
                        child: Icon(Icons.photo_album_outlined, size: 48, color: theme.colorScheme.onSurfaceVariant),
                      )
                    : Image(image: image, fit: BoxFit.cover),
              ),
            ),
          ),
          const SizedBox(height: 6),
          Text(album.name, style: theme.textTheme.titleSmall, maxLines: 1, overflow: TextOverflow.ellipsis),
          Text('${album.count} ${album.count == 1 ? 'item' : 'items'}', style: theme.textTheme.bodySmall),
        ],
      ),
    );
  }
}

/// One album's items, with renaming and deleting. Deleting an album keeps its
/// photos; only the album goes.
class AlbumPage extends StatefulWidget {
  const AlbumPage({super.key, required this.api, required this.statusStream, required this.album});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final AlbumMessage album;

  @override
  State<AlbumPage> createState() => _AlbumPageState();
}

class _AlbumPageState extends State<AlbumPage> {
  late String _name = widget.album.name;

  Future<void> _rename() async {
    final name = await askAlbumName(context, title: 'Rename album', action: 'Rename', initial: _name);
    if (name == null) return;
    if (await widget.api.renameAlbum(widget.album.id, name) == AlbumOutcome.done && mounted) {
      setState(() => _name = name.trim());
    }
  }

  Future<void> _delete() async {
    final navigator = Navigator.of(context);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('Delete $_name?'),
        content: const Text('The photos stay in your library; only the album is removed.'),
        actions: [
          TextButton(onPressed: () => Navigator.of(context).pop(false), child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.of(context).pop(true), child: const Text('Delete album')),
        ],
      ),
    );
    if (confirmed != true) return;
    await widget.api.deleteAlbum(widget.album.id);
    navigator.pop();
  }

  @override
  Widget build(BuildContext context) {
    return ItemGridPage(
      api: widget.api,
      statusStream: widget.statusStream,
      title: _name,
      load: () => widget.api.albumItems(widget.album.id),
      scope: AlbumScope(widget.album.id),
      empty: 'This album is empty. Select photos anywhere and choose Album to add them.',
      actions: [
        PopupMenuButton<VoidCallback>(
          tooltip: 'Album options',
          onSelected: (action) => action(),
          itemBuilder: (context) => [
            PopupMenuItem(value: _rename, child: const Text('Rename')),
            PopupMenuItem(value: _delete, child: const Text('Delete album')),
          ],
        ),
      ],
    );
  }
}
