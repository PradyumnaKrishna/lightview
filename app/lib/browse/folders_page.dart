// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../viewer/viewer_page.dart';
import 'catalog_changes.dart';
import 'item_tile.dart';
import 'timeline_items.dart';

/// Media by folder, mirroring the Drive layout under each library folder.
class FoldersPage extends StatefulWidget {
  const FoldersPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<FoldersPage> createState() => _FoldersPageState();
}

class _FoldersPageState extends State<FoldersPage> {
  late Future<List<FolderEntryMessage>> _entries;
  StreamSubscription<void>? _changes;

  @override
  void initState() {
    super.initState();
    _entries = widget.api.folderEntries();
    _changes = catalogChanges(widget.statusStream).listen((_) {
      // setState's callback must not return the Future.
      setState(() {
        _entries = widget.api.folderEntries();
      });
    });
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Folders')),
      body: StreamBuilder<StatusMessage>(
        stream: widget.statusStream,
        builder: (context, status) {
          final names = {for (final f in status.data?.folders ?? <FolderMessage>[]) f.id: f.displayName};
          return FutureBuilder<List<FolderEntryMessage>>(
            future: _entries,
            builder: (context, snapshot) {
              final entries = snapshot.data;
              if (snapshot.hasError) return Center(child: Text('Could not load folders: ${snapshot.error}'));
              if (entries == null) return const Center(child: CircularProgressIndicator());
              if (entries.isEmpty) return const Center(child: Text('No folders with photos yet.'));
              return ListView(
                children: [
                  for (final entry in entries)
                    ListTile(
                      leading: const Icon(Icons.folder_outlined),
                      title: Text(entry.path.isEmpty ? (names[entry.folderId] ?? 'Library folder') : entry.path),
                      subtitle: entry.path.isEmpty ? const Text('Top level') : Text(names[entry.folderId] ?? ''),
                      trailing: Text('${entry.count}'),
                      onTap: () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => FolderItemsPage(
                            api: widget.api,
                            statusStream: widget.statusStream,
                            entry: entry,
                            title: entry.path.isEmpty ? (names[entry.folderId] ?? 'Library folder') : entry.path,
                          ),
                        ),
                      ),
                    ),
                ],
              );
            },
          );
        },
      ),
    );
  }
}

/// The items directly inside one folder. Reloads when indexing changes them, and
/// reports the items on screen so their previews come first.
class FolderItemsPage extends StatefulWidget {
  const FolderItemsPage({
    super.key,
    required this.api,
    required this.statusStream,
    required this.entry,
    required this.title,
  });

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final FolderEntryMessage entry;
  final String title;

  @override
  State<FolderItemsPage> createState() => _FolderItemsPageState();
}

class _FolderItemsPageState extends State<FolderItemsPage> {
  final _scroll = ScrollController();
  late Future<List<ItemMessage>> _items = _load();
  StreamSubscription<void>? _changes;
  List<ItemMessage> _loaded = const [];
  double _width = 0;
  String _visibleSignature = '';

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_reportVisible);
    _changes = catalogChanges(widget.statusStream).listen((_) {
      setState(() {
        _items = _load();
      });
    });
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    _scroll.dispose();
    unawaited(widget.api.requestVisible(const []));
    super.dispose();
  }

  Future<List<ItemMessage>> _load() async {
    final items = await widget.api.folderItems(widget.entry.folderId, widget.entry.path);
    _loaded = items;
    WidgetsBinding.instance.addPostFrameCallback((_) => _reportVisible());
    return items;
  }

  void _reportVisible() {
    if (!mounted || !_scroll.hasClients || _width == 0) return;
    final position = _scroll.position;
    final ids = visibleItemIds(_loaded, _width, position.pixels, position.pixels + position.viewportDimension);
    final signature = ids.join(',');
    if (signature == _visibleSignature) return;
    _visibleSignature = signature;
    unawaited(widget.api.requestVisible(ids));
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(widget.title)),
      body: FutureBuilder<List<ItemMessage>>(
        future: _items,
        builder: (context, snapshot) {
          final items = snapshot.data;
          if (snapshot.hasError) return Center(child: Text('Could not load this folder: ${snapshot.error}'));
          if (items == null) return const Center(child: CircularProgressIndicator());
          return LayoutBuilder(
            builder: (context, constraints) {
              _width = constraints.maxWidth;
              return GridView.builder(
                controller: _scroll,
                gridDelegate: itemGridDelegate,
                itemCount: items.length,
                itemBuilder: (context, index) => ItemTile(
                  item: items[index],
                  api: widget.api,
                  onOpen: () => Navigator.of(context).push(
                    MaterialPageRoute<void>(
                      builder: (_) => ViewerPage(api: widget.api, items: ListViewerItems(items), initialIndex: index),
                    ),
                  ),
                ),
              );
            },
          );
        },
      ),
    );
  }
}
