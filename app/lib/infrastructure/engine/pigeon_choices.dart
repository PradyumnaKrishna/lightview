// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';
import '../../domain/models/mark.dart';
import 'clients.dart';
import 'pigeon/choices.g.dart' as pigeon;

/// The user's albums over contract v2.
class PigeonChoices implements ChoicesClient {
  PigeonChoices([pigeon.ChoicesApi? api]) : _choices = api ?? pigeon.ChoicesApi();

  final pigeon.ChoicesApi _choices;

  @override
  Future<({Set<String> changed, Set<String> notReady})> setMark(Set<String> ids, Mark mark, {required bool on}) async {
    final m = await _choices.setMark(ids.toList(), switch (mark) {
      Mark.favorite => pigeon.MarkMessage.favorite,
      Mark.archived => pigeon.MarkMessage.archived,
      Mark.hidden => pigeon.MarkMessage.hidden,
    }, on);
    return (changed: m.changed.toSet(), notReady: m.notReady.toSet());
  }

  @override
  Future<({AlbumChange change, Set<String> notReady})> addToAlbum(String albumId, Set<String> ids) async {
    final m = await _choices.addToAlbum(albumId, ids.toList());
    return (change: _change(m.outcome), notReady: m.notReady.toSet());
  }

  @override
  Future<AlbumChange> removeFromAlbum(String albumId, Set<String> ids) async =>
      _change((await _choices.removeFromAlbum(albumId, ids.toList())).outcome);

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
