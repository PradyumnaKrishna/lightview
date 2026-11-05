// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';

import 'clients.dart';
import 'pigeon/choices.g.dart' as pigeon;

/// The user's albums over contract v2.
class PigeonChoices implements ChoicesClient {
  PigeonChoices([pigeon.ChoicesApi? api]) : _choices = api ?? pigeon.ChoicesApi();

  final pigeon.ChoicesApi _choices;

  @override
  Future<String?> createAlbum(String name) async => (await _choices.createAlbum(name)).albumId;

  @override
  Future<AlbumChange> renameAlbum(String id, String name) async => _change(await _choices.renameAlbum(id, name));

  @override
  Future<AlbumChange> deleteAlbum(String id) async => _change(await _choices.deleteAlbum(id));

  @override
  Future<AlbumChange> setAlbumCover(String id, String? itemId) async =>
      _change(await _choices.setAlbumCover(id, itemId));

  static AlbumChange _change(pigeon.AlbumOutcome outcome) => switch (outcome) {
    pigeon.AlbumOutcome.done => AlbumChange.done,
    pigeon.AlbumOutcome.notFound => AlbumChange.gone,
    pigeon.AlbumOutcome.invalidName => AlbumChange.invalidName,
    pigeon.AlbumOutcome.notReady => AlbumChange.notReady,
  };
}
