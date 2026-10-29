// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_items.dart';
import 'package:light_view/engine/engine_api.g.dart';

/// One busy month: 100 items on each of 30 days. Records how many items each
/// request returns.
class _FakeApi extends EngineHostApi {
  final replies = <int>[];

  static final _first = DateTime.utc(2026, 3).difference(DateTime.utc(1970)).inDays;

  @override
  Future<List<DayMessage>> timelineDays(int? folderId) async => [
    for (var day = _first + 29; day >= _first; day--) DayMessage(epochDay: day, count: 100),
  ];

  @override
  Future<List<ItemMessage>> timelineItems(int fromEpochDay, int untilEpochDay, int? folderId) async {
    final items = [
      for (var day = untilEpochDay - 1; day >= fromEpochDay; day--)
        for (var i = 0; i < 100; i++)
          ItemMessage(
            id: '$day-$i',
            isVideo: false,
            localDateTimeMillis: day * Duration.millisecondsPerDay,
            name: 'IMG_$i.jpg',
            isMotionPhoto: false,
            isLivePhoto: false,
            isFavorite: false,
            markable: true,
          ),
    ];
    replies.add(items.length);
    return items;
  }
}

void main() {
  // A reply is decoded on the UI thread, so a whole busy month at once drops frames.
  test('the first items of a busy month load without the rest of it', () async {
    final api = _FakeApi();
    final items = TimelineItems(api);
    await items.reload();

    await items.loadRange(0, 1);

    expect(items.loadedAt(0)?.id, isNotNull);
    expect(api.replies.single, lessThan(3000));
  });
}
