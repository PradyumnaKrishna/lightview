// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_page.dart';
import 'package:light_view/engine/engine_api.g.dart';

/// Serves a large library of months and records which months the page asks for.
class _FakeApi extends EngineHostApi {
  final requested = <String>[];

  @override
  Future<List<MonthMessage>> timelineMonths(int? folderId) async => [
    for (var i = 0; i < 120; i++) MonthMessage(year: 2026 - i ~/ 12, month: 12 - i % 12, count: 130),
  ];

  @override
  Future<List<ItemMessage>> timelineMonth(int year, int month, int? folderId) async {
    requested.add('$year-$month');
    return [
      for (var i = 0; i < 130; i++)
        ItemMessage(
          id: '$year-$month-$i',
          isVideo: false,
          localDateTimeMillis: DateTime.utc(year, month).millisecondsSinceEpoch,
          name: 'IMG_$i.jpg',
          isMotionPhoto: false,
          isLivePhoto: false,
        ),
    ];
  }
}

void main() {
  testWidgets('a 15,600-item timeline loads only the months near the screen', (tester) async {
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.textContaining('December 2026'), findsOneWidget);
    expect(api.requested.first, '2026-12');
    expect(api.requested.length, lessThan(5), reason: 'loaded ${api.requested.length} of 120 months');
  });
}
