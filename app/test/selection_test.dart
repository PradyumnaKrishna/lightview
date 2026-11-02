// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/item_grid_page.dart';
import 'package:light_view/browse/item_tile.dart';
import 'package:light_view/browse/selection.dart';
import 'package:light_view/engine/engine_api.g.dart';

ItemMessage _item(int i) => ItemMessage(
  id: 'item-$i',
  isVideo: false,
  localDateTimeMillis: 0,
  name: 'IMG_$i.jpg',
  isMotionPhoto: false,
  isLivePhoto: false,
  isFavorite: false,
  markable: true,
);

/// Records what the page asks the engine to mark.
class _FakeApi extends EngineHostApi {
  final marked = <(String, MarkKind, bool)>[];

  @override
  Future<void> requestVisible(List<String> ids) async {}

  @override
  Future<ItemsChangeMessage> setMark(List<String> ids, MarkKind kind, bool on) async {
    marked.add((ids.join(','), kind, on));
    return ItemsChangeMessage(changed: ids.length, notReady: []);
  }
}

void main() {
  testWidgets('a long press and drag selects every item between, which an action then applies to', (tester) async {
    final api = _FakeApi();
    final items = [for (var i = 0; i < 20; i++) _item(i)];
    await tester.pumpWidget(
      MaterialApp(
        home: ItemGridPage(api: api, statusStream: const Stream.empty(), title: 'Folder', load: () async => items),
      ),
    );
    await tester.pumpAndSettle();
    Finder tile(int i) => find.byWidgetPredicate((w) => w is ItemTile && w.item?.id == 'item-$i');

    final drag = await tester.startGesture(tester.getCenter(tile(1)));
    await tester.pump(kLongPressTimeout + const Duration(milliseconds: 100));
    await drag.moveTo(tester.getCenter(tile(3)));
    await tester.pump();
    await drag.up();
    // The actions slide up from the bottom.
    await tester.pumpAndSettle();
    await tester.tap(find.text('Archive'));
    await tester.pumpAndSettle();

    expect(api.marked, [('item-1,item-2,item-3', MarkKind.archived, true)]);
    expect(find.text('3 selected'), findsNothing);
  });

  testWidgets('the selection bar acts on items selected after it appeared', (tester) async {
    // The timeline does not rebuild the bar as items are added, only as selecting starts.
    final api = _FakeApi();
    final selection = Selection()..toggle(_item(1));
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          bottomNavigationBar: SlidingSelectionBar(api: api, selection: selection, scope: const LibraryScope()),
        ),
      ),
    );
    await tester.pumpAndSettle();

    selection.toggle(_item(2));
    await tester.pump();
    await tester.tap(find.text('Archive'));
    await tester.pumpAndSettle();

    expect(api.marked, [('item-1,item-2', MarkKind.archived, true)]);
  });

  testWidgets('two fingers held still start a pinch, not a selection', (tester) async {
    final items = [for (var i = 0; i < 20; i++) _item(i)];
    await tester.pumpWidget(
      MaterialApp(
        home: ItemGridPage(
          api: _FakeApi(),
          statusStream: const Stream.empty(),
          title: 'Folder',
          load: () async => items,
        ),
      ),
    );
    await tester.pumpAndSettle();
    Finder tile(int i) => find.byWidgetPredicate((w) => w is ItemTile && w.item?.id == 'item-$i');

    final first = await tester.startGesture(tester.getCenter(tile(1)), pointer: 1);
    final second = await tester.startGesture(tester.getCenter(tile(6)), pointer: 2);
    await tester.pump(kLongPressTimeout + const Duration(milliseconds: 100));
    await first.up();
    await second.up();
    await tester.pumpAndSettle();

    expect(find.byWidgetPredicate((w) => w is ItemTile && w.selecting), findsNothing);
  });
}
