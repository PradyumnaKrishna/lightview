// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/models/library_day.dart';
import '../../domain/models/media_item.dart';
import 'engine_client.dart';

/// A generated library at the user's scale: [itemCount] items over ten years up to
/// [newest], on about half of the days, in bursts as real libraries have. The same [seed]
/// always gives the same library, so tests and screenshots are stable.
///
/// Days and capture times are wall-clock values held in UTC fields, so no time zone or
/// daylight-saving change can move an item to another day.
class FakeEngine implements EngineClient {
  FakeEngine({this.itemCount = 15600, DateTime? newest, int seed = 7})
    : _days = List.unmodifiable(_generate(itemCount, newest ?? DateTime.utc(2026, 10, 31), Random(seed)));

  final int itemCount;
  final List<LibraryDay> _days;

  static List<LibraryDay> _generate(int total, DateTime newest, Random random) {
    final days = <LibraryDay>[];
    var left = total;
    for (var day = newest; left > 0; day = DateTime.utc(day.year, day.month, day.day - 1)) {
      if (random.nextDouble() > 0.45) continue;
      final count = min(left, random.nextDouble() < 0.1 ? 20 + random.nextInt(60) : 1 + random.nextInt(8));
      days.add((day: day, count: count));
      left -= count;
    }
    return days;
  }

  @override
  Future<List<LibraryDay>> days() async => _days;

  @override
  Future<List<MediaItem>> itemsBetween(DateTime from, DateTime until) async => [
    for (final d in _days)
      if (!d.day.isBefore(from) && d.day.isBefore(until))
        for (var i = 0; i < d.count; i++) _item(d.day, i, d.count),
  ];

  MediaItem _item(DateTime day, int index, int count) {
    final key = day.year * 10000 + day.month * 100 + day.day;
    final seed = key * 131 + index;
    final video = seed % 9 == 0;
    final portrait = (seed ~/ 9) % 3 == 0;
    return MediaItem(
      id: '$key-$index',
      kind: video ? MediaKind.video : MediaKind.photo,
      capturedAt: day.add(Duration(minutes: 22 * 60 - index * (20 * 60 ~/ count))),
      width: portrait ? 3000 : 4000,
      height: portrait ? 4000 : 3000,
      duration: video ? Duration(seconds: 5 + seed % 120) : null,
      isFavorite: seed % 37 == 0,
    );
  }
}
