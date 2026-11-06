// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/presentation/viewer/widgets/zoomable_image.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  testWidgets('a tile opens the viewer there; it pages sideways and closes on a swipe down', (tester) async {
    await tester.pumpWidget(
      ProviderScope(overrides: FakeEngine(itemCount: 2000).overrides, child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    final tile = tester.widget<MediaTile>(find.byType(MediaTile).at(1));

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsOneWidget);
    // The title shows the tile's time, as the tile's label has it.
    final time = RegExp(r'\d\d:\d\d$').firstMatch(tile.label)!.group(0)!;
    expect(find.descendant(of: find.byType(ViewerPage), matching: find.textContaining(time)), findsOneWidget);

    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    expect(tester.widget<PageView>(find.byType(PageView)).controller!.page, 2);

    await tester.drag(find.byType(PageView), const Offset(0, 300));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsNothing);
  });

  testWidgets('after a double-tap zoom, a drag pans instead of paging', (tester) async {
    await tester.pumpWidget(
      ProviderScope(overrides: FakeEngine(itemCount: 2000).overrides, child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    final centre = tester.getCenter(find.byType(PageView));

    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    Matrix4 transform() => tester
        .widget<Transform>(
          find.descendant(of: find.byType(ZoomableImage).hitTestable().first, matching: find.byType(Transform)).first,
        )
        .transform;
    final before = transform();
    final finger = await tester.startGesture(centre);
    for (var i = 0; i < 10; i++) {
      await finger.moveBy(const Offset(-20, 0));
      await tester.pump(const Duration(milliseconds: 16));
    }
    await finger.up();
    await tester.pumpAndSettle();

    expect(transform(), isNot(before), reason: 'the photo moved');
    expect(tester.widget<PageView>(find.byType(PageView)).controller!.page, 1, reason: 'still on the same page');
  });

  testWidgets('Repair runs the free repair, leaving the download to the user', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.byTooltip('More'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Repair…'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Run'));
    await tester.pumpAndSettle();
    expect(engine.repaired, {'rederive'});
  });

  testWidgets('a favorite set in the viewer shows at once, and Undo takes it back', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    // The heart on the viewer's own button, not the tiles' badges under it.
    Finder heart(IconData icon) => find.descendant(of: find.byTooltip('Favorite'), matching: find.byIcon(icon));
    final wasFavorite = heart(Icons.favorite_rounded).evaluate().isNotEmpty;

    await tester.tap(find.byTooltip('Favorite'));
    await tester.pumpAndSettle();
    expect(heart(wasFavorite ? Icons.favorite_border_rounded : Icons.favorite_rounded), findsOneWidget);

    // Shown by the shell's scaffold too, under the viewer; the viewer's is on top.
    await tester.tap(find.text('Undo').last);
    await tester.pumpAndSettle();
    expect(heart(wasFavorite ? Icons.favorite_rounded : Icons.favorite_border_rounded), findsOneWidget);
  });

  test('a photo zooms on to 1.5 screen pixels per image pixel, and at least 2.5×', () {
    const box = Size(400, 800);
    expect(ZoomableImage.maxScale(box: box, image: const Size(1440, 1080), devicePixelRatio: 3), 2.5);
    expect(ZoomableImage.maxScale(box: box, image: const Size(4000, 3000), devicePixelRatio: 3), closeTo(5, 1e-9));
  });

  testWidgets('a swipe up shows what is known about the item', (tester) async {
    await tester.pumpWidget(
      ProviderScope(overrides: FakeEngine(itemCount: 2000).overrides, child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    expect(find.text('Taken'), findsOneWidget);
    expect(find.textContaining('UTC+05:30'), findsOneWidget);
  });

  testWidgets('zoomed in all the way, the original is offered with its size, and asking downloads it', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    engine.opened[id] = const OpenedPhoto(path: '/none.jpg', width: 1440, height: 1080, originalBytes: 6200000);
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    expect(find.textContaining('View original'), findsNothing);

    final centre = tester.getCenter(find.byType(PageView));
    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    await tester.tap(find.text('View original · 6.2 MB'));
    await tester.pump();

    expect(find.text('Preparing original…'), findsOneWidget);
  });

  testWidgets('an item still being indexed can\'t be marked yet, and says so', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    engine.unread(_firstId(tester));
    // Afresh, so the timeline loads the item as it is now.
    await tester.pumpWidget(ProviderScope(key: UniqueKey(), overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Archive'));
    await tester.pump();

    expect(find.text('This item is still being indexed; try again soon'), findsOneWidget);
    expect(find.text('Archive'), findsOneWidget, reason: 'not marked');
  });

  testWidgets('sharing an original from the viewer shows its download in one place, the pill', (tester) async {
    final engine = FakeEngine(itemCount: 2000)..holdExports = Completer();
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Share'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Share original'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.textContaining('Tap to stop'), findsOneWidget);
    expect(find.text('Sharing the original…'), findsNothing, reason: 'no second toast over the pill');
    engine.holdExports!.complete();
    await tester.pumpAndSettle();
    expect(find.textContaining('Tap to stop'), findsNothing);
  });

  testWidgets('sharing a selection\'s originals shows the download, and Stop ends it', (tester) async {
    final engine = FakeEngine(itemCount: 2000)
      ..holdExports = Completer()
      ..exporting = (saving: false, file: 1, files: 1, bytes: 1 << 20, totalBytes: 4 << 20);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.longPress(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Share'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Share original'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));

    expect(find.textContaining('Sharing ·'), findsOneWidget, reason: 'the engine\'s progress, not a fixed line');
    await tester.tap(find.text('Stop'));
    await tester.pumpAndSettle();
    expect(engine.exportCancelled, isTrue);
    expect(find.textContaining('Sharing'), findsNothing);
  });
}

/// The first tile's item, from the tag it flies into the viewer with.
String _firstId(WidgetTester tester) =>
    (tester.widget<MediaTile>(find.byType(MediaTile).first).heroTag! as String).substring('item:'.length);
