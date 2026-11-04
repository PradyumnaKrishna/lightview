// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/models/album.dart';
import '../../domain/models/folder_entry.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/selection_summary.dart';
import 'engine_client.dart';

/// A generated library at the user's scale: [itemCount] items over ten years up to
/// [newest], on about half of the days, in bursts as real libraries have. The same [seed]
/// always gives the same library, so tests and screenshots are stable.
///
/// Some items are favorites, archived or hidden; some are in a few albums; every item is
/// in a "year/month" folder. Days and capture times are wall-clock values held in UTC
/// fields, so no time zone or daylight-saving change can move an item to another day.
class FakeEngine implements EngineClient {
  FakeEngine({this.itemCount = 15600, DateTime? newest, int seed = 7, this.auth = AuthOutcome.passed}) {
    final random = Random(seed);
    var left = itemCount;
    for (
      var day = newest ?? DateTime.utc(2026, 10, 31);
      left > 0;
      day = DateTime.utc(day.year, day.month, day.day - 1)
    ) {
      if (random.nextDouble() > 0.45) continue;
      final count = min(left, random.nextDouble() < 0.1 ? 20 + random.nextInt(60) : 1 + random.nextInt(8));
      for (var i = 0; i < count; i++) {
        _items.add(_item(day, i, count));
      }
      left -= count;
    }
  }

  final int itemCount;

  /// What asking for the credential gives: for tests.
  AuthOutcome auth;

  /// The last [setSecureScreen], for tests.
  bool secureScreen = false;

  /// Every item, newest first.
  final List<_Fake> _items = [];
  final Map<Scope, List<LibraryDay>> _days = {};

  final List<({String id, String name, String? cover})> _albums = [
    for (final name in ['Goa', 'Family', 'Pets', 'Best of 2024']) (id: name, name: name, cover: null),
  ];
  var _created = 0;

  bool _inScope(_Fake f, Scope scope) => switch (scope.kind) {
    ScopeKind.timeline => !f.hidden && !f.archived,
    ScopeKind.favorites => !f.hidden && f.item.isFavorite,
    ScopeKind.archived => !f.hidden && f.archived,
    ScopeKind.hidden => f.hidden,
    ScopeKind.album => !f.hidden && f.albums.contains(scope.key),
    ScopeKind.folder => !f.hidden && f.folder == scope.key,
  };

  @override
  Future<List<LibraryDay>> days(Scope scope) async => _days.putIfAbsent(scope, () {
    final days = <LibraryDay>[];
    for (final f in _items.where((f) => _inScope(f, scope))) {
      final day = _dayOf(f.item);
      if (days.isNotEmpty && days.last.day == day) {
        days[days.length - 1] = (day: day, count: days.last.count + 1);
      } else {
        days.add((day: day, count: 1));
      }
    }
    return List.unmodifiable(days);
  });

  @override
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until) async => [
    for (final f in _items)
      if (_inScope(f, scope) && !_dayOf(f.item).isBefore(from) && _dayOf(f.item).isBefore(until)) f.item,
  ];

  @override
  Future<List<AlbumSummary>> albums() async => [
    for (final album in _albums)
      () {
        final items = _items.where((f) => _inScope(f, albumScope(album.id))).toList();
        return AlbumSummary(
          id: album.id,
          name: album.name,
          count: items.length,
          coverId: album.cover ?? items.firstOrNull?.item.id,
        );
      }(),
  ];

  @override
  Future<String> createAlbum(String name) async {
    final id = 'new-${_created++}';
    _albums.insert(0, (id: id, name: name, cover: null));
    return id;
  }

  @override
  Future<void> renameAlbum(String id, String name) async => _update(id, (a) => (id: a.id, name: name, cover: a.cover));

  @override
  Future<void> deleteAlbum(String id) async => _albums.removeWhere((a) => a.id == id);

  @override
  Future<void> setAlbumCover(String id, String? itemId) async =>
      _update(id, (a) => (id: a.id, name: a.name, cover: itemId));

  /// Changes album [id] and moves it first, as the most recently changed.
  void _update(
    String id,
    ({String id, String name, String? cover}) Function(({String id, String name, String? cover})) change,
  ) {
    final i = _albums.indexWhere((a) => a.id == id);
    if (i >= 0) _albums.insert(0, change(_albums.removeAt(i)));
  }

  @override
  Future<AuthOutcome> authenticate(String reason) async => auth;

  @override
  Future<void> setSecureScreen({required bool on}) async => secureScreen = on;

  @override
  Future<List<FolderEntry>> folders(String path) async {
    final prefix = path.isEmpty ? '' : '$path/';
    final children = <String, int>{};
    for (final f in _items.where((f) => !f.hidden && f.folder.startsWith(prefix))) {
      final rest = f.folder.substring(prefix.length);
      final slash = rest.indexOf('/');
      final child = prefix + (slash < 0 ? rest : rest.substring(0, slash));
      children[child] = (children[child] ?? 0) + (slash < 0 ? 1 : 0);
    }
    return [
      for (final e in (children.entries.toList()..sort((a, b) => b.key.compareTo(a.key))))
        FolderEntry(path: e.key, items: e.value),
    ];
  }

  @override
  Future<SelectionSummary?> summary(Set<String> ids) async {
    if (ids.isEmpty) return null;
    final items = [
      for (final f in _items)
        if (ids.contains(f.item.id)) f,
    ];
    final videos = items.where((f) => f.item.kind == MediaKind.video).length;
    final days = items.map((f) => _dayOf(f.item)).toList()..sort();
    return SelectionSummary(
      count: items.length,
      photos: items.length - videos,
      videos: videos,
      bytes: items.fold(0, (sum, f) => sum + f.bytes),
      first: days.first,
      last: days.last,
    );
  }

  static DateTime _dayOf(MediaItem item) =>
      DateTime.utc(item.capturedAt.year, item.capturedAt.month, item.capturedAt.day);

  static const _monthNames = [
    '01 January',
    '02 February',
    '03 March',
    '04 April',
    '05 May',
    '06 June',
    '07 July',
    '08 August',
    '09 September',
    '10 October',
    '11 November',
    '12 December',
  ];

  static _Fake _item(DateTime day, int index, int count) {
    final key = day.year * 10000 + day.month * 100 + day.day;
    final seed = key * 131 + index;
    final video = seed % 9 == 0;
    final portrait = (seed ~/ 9) % 3 == 0;
    final item = MediaItem(
      id: '$key-$index',
      kind: video ? MediaKind.video : MediaKind.photo,
      capturedAt: day.add(Duration(minutes: 22 * 60 - index * (20 * 60 ~/ count))),
      width: portrait ? 3000 : 4000,
      height: portrait ? 4000 : 3000,
      duration: video ? Duration(seconds: 5 + seed % 120) : null,
      isFavorite: seed % 37 == 0,
    );
    return _Fake(
      item,
      archived: seed % 41 == 0,
      hidden: seed % 53 == 0,
      albums: {
        if (day.month == 12 && count > 15) 'Goa',
        if (seed % 23 == 0) 'Family',
        if (seed % 31 == 0) 'Pets',
        if (day.year == 2024 && seed % 13 == 0) 'Best of 2024',
      },
      folder: '${day.year}/${_monthNames[day.month - 1]}',
      bytes: video ? 20000000 + seed % 180000000 : 2500000 + seed % 4000000,
    );
  }
}

class _Fake {
  _Fake(
    this.item, {
    required this.archived,
    required this.hidden,
    required this.albums,
    required this.folder,
    required this.bytes,
  });

  final MediaItem item;
  final bool archived;
  final bool hidden;
  final Set<String> albums;
  final String folder;
  final int bytes;
}
