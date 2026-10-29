// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_items.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/viewer/viewer_page.dart';

/// Two months of two items each, recording which items the viewer opens.
class _FakeApi extends EngineHostApi {
  final opened = <String>[];

  @override
  Future<List<MonthMessage>> timelineMonths(int? folderId) async => [
    MonthMessage(year: 2026, month: 2, count: 2),
    MonthMessage(year: 2026, month: 1, count: 2),
  ];

  @override
  Future<List<ItemMessage>> timelineMonth(int year, int month, int? folderId) async => [
    for (var i = 1; i <= 2; i++)
      ItemMessage(
        id: '$month-$i',
        isVideo: false,
        localDateTimeMillis: DateTime.utc(year, month).millisecondsSinceEpoch,
        name: 'IMG_$month$i.jpg',
        isMotionPhoto: false,
        isLivePhoto: false,
        isFavorite: false,
        markable: true,
      ),
  ];

  final originals = <String>[];

  @override
  Future<OpenItemMessage> openItem(String id) async {
    opened.add(id);
    return OpenItemMessage(outcome: OpenOutcome.gone);
  }

  @override
  Future<OriginalMessage> viewOriginal(String id) async {
    originals.add(id);
    return OriginalMessage(outcome: OriginalOutcome.gone);
  }

  @override
  Future<ActivityMessage> activity() async => ActivityMessage(inFlight: [], recent: []);
}

Future<TimelineItems> _timeline(_FakeApi api) async {
  final items = TimelineItems(api);
  await items.reload();
  await items.load((await api.timelineMonths(null)).first);
  return items;
}

void main() {
  // Opening downloads a master, so a page swiped through must not be opened.
  testWidgets('swiping crosses into the next month, opening only the page it settles on', (tester) async {
    final api = _FakeApi();
    final items = await _timeline(api);
    await tester.pumpWidget(
      MaterialApp(
        home: ViewerPage(api: api, items: items, initialIndex: 1),
      ),
    );
    await tester.pumpAndSettle();

    // Dragged partly into view and let go: the next page springs back unopened.
    final drag = await tester.startGesture(tester.getCenter(find.byType(PageView)));
    for (var i = 0; i < 10; i++) {
      await drag.moveBy(const Offset(-20, 0));
      await tester.pump();
    }
    await tester.pump(const Duration(seconds: 1)); // at rest, so it does not count as a fling
    await drag.up();
    await tester.pumpAndSettle();
    expect(api.opened, ['2-2']);

    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1000);
    await tester.pumpAndSettle();
    expect(api.opened, ['2-2', '1-1']);
  });

  testWidgets('View original in the top bar asks for the original of the page shown', (tester) async {
    final api = _FakeApi();
    final items = await _timeline(api);
    await tester.pumpWidget(
      MaterialApp(
        home: ViewerPage(api: api, items: items, initialIndex: 1),
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byTooltip('View original'));
    await tester.pumpAndSettle();

    expect(api.originals, ['2-2']);
  });

  testWidgets('swiping down closes the viewer', (tester) async {
    final api = _FakeApi();
    final items = await _timeline(api);
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => TextButton(
            onPressed: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => ViewerPage(api: api, items: items, initialIndex: 0),
              ),
            ),
            child: const Text('open'),
          ),
        ),
      ),
    );
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, 200));
    await tester.pumpAndSettle();

    expect(find.byType(ViewerPage), findsNothing);
  });
}
