// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/item_details.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/viewer/details/details_panel.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/presentation/viewer/widgets/download_pill.dart';
import 'package:light_view/presentation/viewer/widgets/zoomable_image.dart';
import 'package:light_view/ui/components/media_tile.dart';
import 'package:light_view/ui/components/toast_box.dart';
import 'package:light_view/ui/format.dart';

void main() {
  testWidgets('a tile opens the viewer there; it pages sideways and closes on a swipe down', (tester) async {
    await tester.pumpWidget(
      ProviderScope(overrides: FakeEngine(itemCount: 2000).overrides, child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    final id = _idAt(tester, 1);

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    expect(_shown(tester), id);

    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    expect(_shown(tester), isNot(id));

    await tester.drag(find.byType(PageView), const Offset(0, 300));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsNothing);
  });

  testWidgets('the photos either side are readied without a download; only the one shown fetches', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final (before, shown, after) = (_idAt(tester, 0), _idAt(tester, 1), _idAt(tester, 2));

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();

    expect(engine.fetched, [shown]);
    expect(engine.readied, containsAll([before, after]));
  });

  testWidgets('after a double-tap zoom, a drag pans instead of paging', (tester) async {
    await tester.pumpWidget(
      ProviderScope(overrides: FakeEngine(itemCount: 2000).overrides, child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    final id = _idAt(tester, 1);
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    final centre = tester.getCenter(find.byType(PageView));

    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    Offset photo() => tester.getTopLeft(
      find.byWidget(tester.widget<ZoomableImage>(find.byType(ZoomableImage).hitTestable().first).child),
    );
    final before = photo();
    final finger = await tester.startGesture(centre);
    for (var i = 0; i < 10; i++) {
      await finger.moveBy(const Offset(-20, 0));
      await tester.pump(const Duration(milliseconds: 16));
    }
    await finger.up();
    await tester.pumpAndSettle();

    expect(photo(), isNot(before), reason: 'the photo moved');
    expect(_shown(tester), id, reason: 'still on the same page');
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

  testWidgets('a favorite set in the viewer is kept when it closes, unless Undo took it back', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    Future<bool> favorite() async => (await engine.open(id, fetch: false)).details!.isFavorite;
    final was = await favorite();
    Future<void> favoriteThenClose({required bool undo}) async {
      await tester.tap(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Favorite'));
      await tester.pumpAndSettle();
      // Shown by the shell's scaffold too, under the viewer; the viewer's is on top.
      if (undo) await tester.tap(find.text('Undo').last);
      await tester.drag(find.byType(PageView), const Offset(0, 300));
      await tester.pumpAndSettle();
    }

    await favoriteThenClose(undo: true);
    expect(await favorite(), was);

    await favoriteThenClose(undo: false);
    expect(await favorite(), !was);
  });

  test('a photo zooms on to 1.5 screen pixels per image pixel, and at least 2.5×', () {
    const box = Size(400, 800);
    expect(ZoomableImage.maxScale(box: box, image: const Size(1440, 1080), devicePixelRatio: 3), 2.5);
    expect(ZoomableImage.maxScale(box: box, image: const Size(4000, 3000), devicePixelRatio: 3), closeTo(5, 1e-9));
  });

  testWidgets('a swipe up shows what is known about the item', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final details = (await engine.open(_firstId(tester), fetch: false)).details!;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    expect(find.descendant(of: find.byType(DetailsPanel), matching: find.text(details.name)), findsOneWidget);
  });

  testWidgets('opening and closing the details keeps the photo swiped to', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    final swipedTo = _shown(tester);

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(_shown(tester), swipedTo);
  });

  testWidgets('back closes the details panel first, and then the viewer', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsNothing);
    expect(find.byType(PageView), findsOneWidget);

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(PageView), findsNothing);
  });

  testWidgets('an item whose details couldn\'t be read says so in its details', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    engine.unreadable[_firstId(tester)] = UnreadableCause.unknownFormat;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    final warning = find.descendant(of: find.byType(DetailsPanel), matching: find.byIcon(Icons.warning_amber));
    // The sheet's list builds rows as they scroll in; the warning is its last.
    await tester.scrollUntilVisible(
      warning,
      200,
      scrollable: find.descendant(of: find.byType(DetailsPanel), matching: find.byType(Scrollable)).first,
    );

    expect(warning, findsOneWidget);
  });

  testWidgets('zoomed in all the way, the original is offered with its size, and asking downloads it', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    engine.opened[id] = const OpenedPhoto(path: '/none.jpg', width: 1440, height: 1080, originalBytes: 6200000);
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    final offer = find.textContaining(formatBytes(6200000));
    expect(offer, findsNothing);

    final centre = tester.getCenter(find.byType(PageView));
    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    await tester.tap(offer);
    await tester.pump();

    expect(engine.originalsAsked, [id]);
  });

  testWidgets('an item still being indexed can\'t be marked yet, and says so', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    engine.unread(id);
    // Afresh, so the timeline loads the item as it is now.
    await tester.pumpWidget(ProviderScope(key: UniqueKey(), overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Archive'));
    await tester.pump();

    expect(find.byType(ToastBox), findsOneWidget);
    expect((await engine.open(id, fetch: false)).details!.isArchived, isFalse);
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

    expect(find.byType(DownloadPill), findsOneWidget);
    expect(find.byType(ToastBox), findsOneWidget, reason: 'the pill\'s own, no second toast over it');
    engine.holdExports!.complete();
    await tester.pumpAndSettle();
    expect(find.byType(DownloadPill), findsNothing);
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

    expect(find.byType(ToastBox), findsOneWidget);
    await tester.tap(find.text('Stop'));
    await tester.pumpAndSettle();
    expect(engine.exportCancelled, isTrue);
    expect(find.byType(ToastBox), findsNothing);
  });
}

String _idAt(WidgetTester tester, int index) =>
    (tester.widget<MediaTile>(find.byType(MediaTile).at(index)).heroTag! as String).substring('item:'.length);

String _firstId(WidgetTester tester) => _idAt(tester, 0);

/// The item on the viewer's page in front.
String _shown(WidgetTester tester) => tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id;
