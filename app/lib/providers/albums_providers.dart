// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/album.dart';
import 'command.dart';
import 'engine_providers.dart';

/// Each command reads them again, as a change reorders them.
final albumsProvider = AsyncNotifierProvider.autoDispose<Albums, List<AlbumSummary>>(Albums.new);

class Albums extends AsyncNotifier<List<AlbumSummary>> {
  @override
  Future<List<AlbumSummary>> build() => ref.watch(libraryClientProvider).albums();

  /// Null when the engine refused the name.
  Future<String?> create(String name) =>
      ref.command((read) => read(choicesClientProvider).createAlbum(name), refresh: [albumsProvider]);

  Future<AlbumChange> rename(String id, String name) =>
      ref.command((read) => read(choicesClientProvider).renameAlbum(id, name), refresh: [albumsProvider]);

  Future<AlbumChange> useNewestCover(String id) =>
      ref.command((read) => read(choicesClientProvider).setAlbumCover(id, null), refresh: [albumsProvider]);

  Future<AlbumChange> delete(String id) =>
      ref.command((read) => read(choicesClientProvider).deleteAlbum(id), refresh: [albumsProvider]);

  /// [notReady] ones have no details yet and were left out.
  Future<({AlbumChange change, Set<String> notReady})> add(String albumId, Set<String> ids) =>
      ref.command((read) => read(choicesClientProvider).addToAlbum(albumId, ids), refresh: [albumsProvider]);

  Future<AlbumChange> remove(String albumId, Set<String> ids) =>
      ref.command((read) => read(choicesClientProvider).removeFromAlbum(albumId, ids), refresh: [albumsProvider]);
}
