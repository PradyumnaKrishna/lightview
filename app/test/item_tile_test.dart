// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/item_tile.dart';
import 'package:light_view/engine/engine_api.g.dart';

void main() {
  testWidgets('a tile in a fast-moving grid shows its thumbnail but no badges until the grid rests', (tester) async {
    final moving = ValueNotifier(true);
    addTearDown(moving.dispose);
    final item = ItemMessage(
      id: 'a',
      isVideo: false,
      localDateTimeMillis: 0,
      name: 'a.jpg',
      isMotionPhoto: false,
      isLivePhoto: false,
      isFavorite: true,
      markable: true,
      thumbnailPath: '/thumbs/a.webp',
    );
    await tester.pumpWidget(
      MaterialApp(
        home: GridMotion(
          moving: moving,
          child: ItemTile(item: item, onOpen: () {}),
        ),
      ),
    );
    expect(find.byType(Image), findsOneWidget);
    expect(find.byIcon(Icons.favorite), findsNothing);

    moving.value = false;
    await tester.pump();

    expect(find.byIcon(Icons.favorite), findsOneWidget);
  });
}
