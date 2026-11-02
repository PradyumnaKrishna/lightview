// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_page.dart';
import 'package:light_view/engine/engine_api.g.dart';

/// Serves a large library, ten items a day on 13 days of each of 120 months, and
/// records which days the page asks for and which items it reports as on screen.
class _FakeApi extends EngineHostApi {
  final requested = <({int from, int until})>[];
  final visible = <List<String>>[];

  /// Newest first.
  static final _days = [
    for (var i = 0; i < 120; i++)
      for (var day = 13; day >= 1; day--) DateTime.utc(2026 - i ~/ 12, 12 - i % 12, day),
  ];

  static int _epochDay(DateTime date) => date.difference(DateTime.utc(1970)).inDays;

  /// Items requested so far.
  int get loaded => requested.fold(0, (sum, r) => sum + 10 * _days.where((d) => _inRange(d, r)).length);

  static bool _inRange(DateTime day, ({int from, int until}) range) =>
      _epochDay(day) >= range.from && _epochDay(day) < range.until;

  @override
  Future<void> requestVisible(List<String> ids) async => visible.add(ids);

  @override
  Future<List<DayMessage>> timelineDays(int? folderId) async => [
    for (final day in _days) DayMessage(epochDay: _epochDay(day), count: 10),
  ];

  @override
  Future<List<ItemMessage>> timelineItems(int fromEpochDay, int untilEpochDay, int? folderId) async {
    final range = (from: fromEpochDay, until: untilEpochDay);
    requested.add(range);
    return [
      for (final day in _days.where((d) => _inRange(d, range)))
        for (var i = 0; i < 10; i++)
          ItemMessage(
            id: '${day.year}-${day.month}-${day.day}-$i',
            isVideo: false,
            localDateTimeMillis: day.millisecondsSinceEpoch,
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
  testWidgets('a 15,600-item timeline loads only the items near the screen', (tester) async {
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.textContaining('December 2026'), findsOneWidget);
    expect(api.loaded, lessThan(1000), reason: 'loaded ${api.loaded} of 15,600 items');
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

  // Items passed through while scrubbing would otherwise load, and be reported as on
  // screen and downloaded.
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
    final loaded = api.loaded;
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
    // Loading starts once the timeline has rested a moment.
    await tester.pump(const Duration(milliseconds: 300));
    await tester.pumpAndSettle();

    expect(duringDrag, (requested: requested, reported: reported));
    expect(api.requested.length, greaterThan(requested));
    expect(api.loaded - loaded, lessThan(1000), reason: 'loaded ${api.loaded - loaded} items after the drag');
    semantics.dispose();
  });

  testWidgets('scrolling shows the day on screen, with the year only when it is not this one', (tester) async {
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();
    final scroll = tester.state<ScrollableState>(
      find.descendant(of: find.byType(CustomScrollView), matching: find.byType(Scrollable)),
    );

    // Well into the second year back: past 2026 (this test's library starts in December 2026).
    scroll.position.jumpTo(scroll.position.maxScrollExtent * 0.15);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));

    final thisYear = DateTime.now().year;
    expect(find.textContaining(RegExp(r'^\w+, \w+ \d+, (19|20)\d\d$')), findsOneWidget);
    expect(find.textContaining(', $thisYear'), findsNothing);
  });

  // Snapping to month starts made most of the timeline unreachable from the scrubber.
  testWidgets('the scrubber moves the timeline continuously, not month by month', (tester) async {
    final semantics = tester.ensureSemantics();
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -50));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));
    final scroll = tester.state<ScrollableState>(
      find.descendant(of: find.byType(CustomScrollView), matching: find.byType(Scrollable)),
    );

    final thumb = tester.getRect(find.bySemanticsLabel('Scrub timeline')).centerRight - const Offset(10, 0);
    final drag = await tester.startGesture(thumb);
    await drag.moveBy(const Offset(0, 40)); // past the drag's start threshold
    await tester.pump();
    final offsets = <double>[];
    for (var i = 0; i < 5; i++) {
      await drag.moveBy(const Offset(0, 1));
      await tester.pump();
      offsets.add(scroll.position.pixels);
    }
    await drag.up();
    await tester.pumpAndSettle();

    for (var i = 1; i < offsets.length; i++) {
      expect(offsets[i], greaterThan(offsets[i - 1]), reason: 'offsets $offsets');
    }
    semantics.dispose();
  });
}
