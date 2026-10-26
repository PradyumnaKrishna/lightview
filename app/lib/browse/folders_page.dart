// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import 'catalog_changes.dart';
import '../viewer/viewer_page.dart';
import 'item_tile.dart';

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

class FolderItemsPage extends StatelessWidget {
  const FolderItemsPage({super.key, required this.api, required this.entry, required this.title});

  final EngineHostApi api;
  final FolderEntryMessage entry;
  final String title;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(title)),
      body: FutureBuilder<List<ItemMessage>>(
        future: api.folderItems(entry.folderId, entry.path),
        builder: (context, snapshot) {
          final items = snapshot.data;
          if (snapshot.hasError) return Center(child: Text('Could not load this folder: ${snapshot.error}'));
          if (items == null) return const Center(child: CircularProgressIndicator());
          return GridView.builder(
            gridDelegate: itemGridDelegate,
            itemCount: items.length,
            itemBuilder: (context, index) => ItemTile(
              item: items[index],
              api: api,
              onOpen: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => ViewerPage(api: api, items: items, initialIndex: index),
                ),
              ),
            ),
          );
        },
      ),
    );
  }
}
