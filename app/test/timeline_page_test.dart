// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_page.dart';
import 'package:light_view/engine/engine_api.g.dart';

/// Serves a large library of months and records which months the page asks for and
/// which items it reports as on screen.
class _FakeApi extends EngineHostApi {
  final requested = <String>[];
  final visible = <List<String>>[];

  @override
  Future<void> requestVisible(List<String> ids) async => visible.add(ids);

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
          isFavorite: false,
          markable: true,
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

  // Items reported as on screen are downloaded, so a hidden tab must report none.
  testWidgets('a hidden timeline reports no items as on screen', (tester) async {
    final api = _FakeApi();
    Widget page({required bool active}) => MaterialApp(
      home: TimelinePage(api: api, statusStream: const Stream.empty(), active: active),
    );
    await tester.pumpWidget(page(active: true));
    await tester.pumpAndSettle();
    final shown = api.visible.last;

    await tester.pumpWidget(page(active: false));
    await tester.pumpAndSettle();

    expect(shown, isNotEmpty);
    expect(api.visible.last, isEmpty);
  });

  // Months passed through while scrubbing would otherwise load, and their items be
  // reported as on screen and downloaded.
  testWidgets('scrubbing to a distant month loads only where it stops', (tester) async {
    final semantics = tester.ensureSemantics();
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();
    // Scrolling brings up the scrubber's thumb.
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -50));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    final requested = api.requested.length;
    final reported = api.visible.length;

    // The thumb is at the right edge; the month label beside it ignores touches.
    final thumb = tester.getRect(find.bySemanticsLabel('Scrub timeline')).centerRight - const Offset(10, 0);
    final drag = await tester.startGesture(thumb);
    for (var i = 0; i < 20; i++) {
      await drag.moveBy(const Offset(0, 25));
      await tester.pump();
    }
    final duringDrag = (requested: api.requested.length, reported: api.visible.length);
    await drag.up();
    await tester.pumpAndSettle();

    expect(duringDrag, (requested: requested, reported: reported));
    final loadedAfter = api.requested.sublist(requested);
    expect(loadedAfter, isNotEmpty);
    expect(loadedAfter, isNot(contains('2021-12')), reason: 'a month passed through: $loadedAfter');
    expect(loadedAfter.length, lessThan(5));
    semantics.dispose();
  });
}
