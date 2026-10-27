// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/item_grid_page.dart';
import 'package:light_view/browse/item_tile.dart';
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
    await tester.pump();
    await tester.tap(find.text('Archive'));
    await tester.pumpAndSettle();

    expect(api.marked, [('item-1,item-2,item-3', MarkKind.archived, true)]);
    expect(find.text('3 selected'), findsNothing);
  });
}
