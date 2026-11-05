// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  testWidgets('a tile opens the viewer there; it pages sideways and closes on a swipe down', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [engineProvider.overrideWithValue(FakeEngine(itemCount: 2000))],
        child: const LightViewApp(),
      ),
    );
    await tester.pumpAndSettle();
    final tile = tester.widget<MediaTile>(find.byType(MediaTile).at(1));

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsOneWidget);
    // The title shows the tile's time, as the tile's label has it.
    final time = RegExp(r'\d\d:\d\d$').firstMatch(tile.label)!.group(0)!;
    expect(find.descendant(of: find.byType(ViewerPage), matching: find.text(time)), findsOneWidget);

    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    expect(tester.widget<PageView>(find.byType(PageView)).controller!.page, 2);

    await tester.drag(find.byType(PageView), const Offset(0, 300));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsNothing);
  });

  testWidgets('after a double-tap zoom, a drag pans instead of paging', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [engineProvider.overrideWithValue(FakeEngine(itemCount: 2000))],
        child: const LightViewApp(),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    final centre = tester.getCenter(find.byType(PageView));

    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    final zoomed = tester.widget<InteractiveViewer>(find.byType(InteractiveViewer).hitTestable().first);
    final before = zoomed.transformationController!.value.clone();
    final finger = await tester.startGesture(centre);
    for (var i = 0; i < 10; i++) {
      await finger.moveBy(const Offset(-20, 0));
      await tester.pump(const Duration(milliseconds: 16));
    }
    await finger.up();
    await tester.pumpAndSettle();

    expect(zoomed.transformationController!.value, isNot(before), reason: 'the photo moved');
    expect(tester.widget<PageView>(find.byType(PageView)).controller!.page, 1, reason: 'still on the same page');
  });

  testWidgets('Repair runs the free repair, leaving the download to the user', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(
      ProviderScope(overrides: [engineProvider.overrideWithValue(engine)], child: const LightViewApp()),
    );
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
}
