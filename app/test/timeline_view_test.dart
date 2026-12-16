// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/library_day.dart';
import 'package:light_view/domain/models/mark.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/settings.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/presentation/timeline/timeline_view.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/providers/selection_provider.dart';
import 'package:light_view/ui/components/action_sheet.dart';
import 'package:light_view/ui/components/media_tile.dart';
import 'package:light_view/ui/components/state_view.dart';
import 'package:light_view/ui/theme.dart';
import 'package:light_view/ui/tokens.dart';

void main() {
  Finder thumb() =>
      find.byWidgetPredicate((w) => w is Semantics && w.properties.label == 'Drag to move through the timeline');

  MediaTile tileAt(WidgetTester tester, Offset point) => tester
      .widgetList<MediaTile>(find.byType(MediaTile))
      .firstWhere((tile) => tester.getRect(find.byWidget(tile)).contains(point));

  Future<void> show(WidgetTester tester, FakeEngine engine) => tester.pumpWidget(
    ProviderScope(
      overrides: fakeEngineOverrides(engine),
      child: MaterialApp(
        theme: appTheme(Brightness.light),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const Scaffold(body: TimelineView(emptyTitle: 'No photos yet')),
      ),
    ),
  );

  testWidgets('the newest day comes first, and items load as the timeline scrolls', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await show(tester, engine);
    await tester.pumpAndSettle();
    final day = (await engine.days(timelineScope)).first.day;
    final newest = (await engine.itemsBetween(timelineScope, day, day.add(const Duration(days: 1)))).first;
    String first() => tester.widget<MediaTile>(find.byType(MediaTile).first).heroTag! as String;
    expect(first(), ViewerPage.heroTag(newest.id));

    await tester.drag(find.byType(CustomScrollView), const Offset(0, -20000));
    await tester.pumpAndSettle();

    expect(first(), isNot(ViewerPage.heroTag(newest.id)), reason: 'scrolled well past the newest day');
    expect(find.byType(MediaTile), findsWidgets, reason: 'items there have loaded too');
  });

  testWidgets('with grouping off, the scrubber\'s date follows the scroll', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await engine.updateSettings(const SetGroupByDate(false));
    await show(tester, engine);
    await tester.pumpAndSettle();
    String pill() => tester.widget<Semantics>(thumb()).properties.value!;

    await tester.drag(find.byType(CustomScrollView), const Offset(0, -300));
    await tester.pump();
    final newest = pill();
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -20000));
    await tester.pump();

    expect(pill(), isNot(newest));
  });

  testWidgets('spreading two fingers makes tiles larger and keeps the row under them in place', (tester) async {
    // At 800 px and a pixel ratio of 3, tiles may range from 6 to 16 columns: the spread
    // goes from the default 7 to 6.
    tester.view.devicePixelRatio = 3;
    addTearDown(tester.view.resetDevicePixelRatio);
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -3000));
    await tester.pumpAndSettle();
    final middle = tester.getCenter(find.byType(CustomScrollView));
    final tiles = find.byType(MediaTile).evaluate().map((e) => tester.getRect(find.byWidget(e.widget))).toList()
      ..sort((x, y) => (x.center - middle).distance.compareTo((y.center - middle).distance));
    final focal = tiles.first.center;
    final under = tileAt(tester, focal);
    final before = tester.getSize(find.byType(MediaTile).first).width;

    final a = await tester.startGesture(focal - const Offset(40, 0), pointer: 7);
    final b = await tester.startGesture(focal + const Offset(40, 0), pointer: 8);
    await a.moveBy(const Offset(-60, 0));
    await b.moveBy(const Offset(60, 0));
    await a.up();
    await b.up();
    await tester.pumpAndSettle();

    expect(tester.getSize(find.byType(MediaTile).first).width, greaterThan(before));
    // Its column changes with the count; its row stays under the fingers.
    final again = find.byWidgetPredicate((w) => w is MediaTile && w.label == under.label);
    final rect = tester.getRect(again);
    expect(rect.top <= focal.dy && focal.dy <= rect.bottom, isTrue, reason: '$rect around ${focal.dy}');
  });

  testWidgets('dragging the scrubber reaches the end, and items load where it stops', (tester) async {
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -300)); // the thumb shows while scrolling
    await tester.pump(const Duration(milliseconds: 300));

    final finger = await tester.startGesture(tester.getCenter(thumb()));
    await finger.moveBy(const Offset(0, 20));
    await finger.moveBy(const Offset(0, 2000));
    await tester.pump();
    expect(find.byType(MediaTile), findsNothing, reason: 'nothing loads while the thumb moves');
    await finger.up();
    await tester.pumpAndSettle();

    final position = tester.widget<CustomScrollView>(find.byType(CustomScrollView)).controller!.position;
    expect(position.pixels, position.maxScrollExtent);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('a slow drag of the scrubber loads items as it goes', (tester) async {
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -300)); // the thumb shows while scrolling
    await tester.pump(const Duration(milliseconds: 300));
    final position = tester.widget<CustomScrollView>(find.byType(CustomScrollView)).controller!.position;
    final start = position.pixels;

    final finger = await tester.startGesture(tester.getCenter(thumb()));
    await finger.moveBy(const Offset(0, 20));
    var at = Duration.zero;
    while (position.pixels - start < 5 * position.viewportDimension) {
      at += const Duration(milliseconds: 16);
      await finger.moveBy(const Offset(0, 0.5), timeStamp: at);
      await tester.pump(const Duration(milliseconds: 16));
    }

    expect(find.byType(MediaTile), findsWidgets, reason: 'items load while the thumb still moves');
    await finger.up();
  });

  testWidgets('a long press selects, and a drag extends the range', (tester) async {
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    final tiles = find.byType(MediaTile);
    final first = tester.getCenter(tiles.at(0));
    final third = tester.getCenter(tiles.at(2));

    final finger = await tester.startGesture(first);
    await tester.pump(kLongPressTimeout + const Duration(milliseconds: 50));
    await finger.moveTo(third);
    await finger.up();
    await tester.pumpAndSettle();
    await tester.pump(summaryAfter); // the summary waits for the selection to settle

    expect(tester.widgetList<MediaTile>(tiles).where((t) => t.selected).length, 3);
  });

  testWidgets('while selecting, a tap toggles an item, and the count clears the selection', (tester) async {
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    final tiles = find.byType(MediaTile);
    await tester.longPress(tiles.at(0));
    await tester.pumpAndSettle();

    await tester.tap(tiles.at(1));
    await tester.pumpAndSettle();
    expect(tester.widgetList<MediaTile>(tiles).where((t) => t.selected).length, 2);

    await tester.tap(find.byTooltip('Clear selection'));
    await tester.pumpAndSettle();
    expect(tester.widgetList<MediaTile>(tiles).any((t) => t.selecting), isFalse);
    await tester.pump(summaryAfter);
  });

  testWidgets('a drag that starts on a selected item deselects its range', (tester) async {
    await show(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    final tiles = find.byType(MediaTile);
    Future<void> dragSelect(int from, int to) async {
      final finger = await tester.startGesture(tester.getCenter(tiles.at(from)));
      await tester.pump(kLongPressTimeout + const Duration(milliseconds: 50));
      await finger.moveTo(tester.getCenter(tiles.at(to)));
      await finger.up();
      await tester.pumpAndSettle();
    }

    await dragSelect(0, 2);
    await dragSelect(1, 2);

    expect([for (final t in tester.widgetList<MediaTile>(tiles).take(3)) t.selected], [true, false, false]);
    await tester.pump(summaryAfter);
  });

  testWidgets('an item that leaves the timeline leaves the selection', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await show(tester, engine);
    await tester.pumpAndSettle();
    final tiles = find.byType(MediaTile);
    await tester.longPress(tiles.at(0));
    await tester.pumpAndSettle();
    await tester.tap(tiles.at(1));
    await tester.pumpAndSettle();
    final container = ProviderScope.containerOf(tester.element(find.byType(TimelineView)));
    Set<String> selected() => container.read(selectionProvider(timelineScope));
    final archived = selected().first;

    await engine.setMark({archived}, Mark.archived, on: true);
    await tester.pumpAndSettle();

    expect(selected(), hasLength(1));
    expect(selected(), isNot(contains(archived)));
    await tester.pump(summaryAfter);
  });

  group('removing a selection', () {
    late FakeEngine engine;
    late int phoneTile;
    late int driveTile;

    // The actions follow the summary, which waits for the selection to settle.
    Future<void> toggle(WidgetTester tester, int tile, {bool first = false}) async {
      final at = find.byType(MediaTile).at(tile);
      await (first ? tester.longPress(at) : tester.tap(at));
      await tester.pumpAndSettle();
      await tester.pump(summaryAfter);
      await tester.pumpAndSettle();
    }

    Set<String> selected(WidgetTester tester) =>
        ProviderScope.containerOf(tester.element(find.byType(TimelineView))).read(selectionProvider(timelineScope));

    setUp(() => engine = FakeEngine(itemCount: 2000)..putOnPhone(1));

    Future<void> showMixed(WidgetTester tester) async {
      await show(tester, engine);
      await tester.pumpAndSettle();
      final day = (await engine.days(timelineScope)).first.day;
      final onPhone = {
        for (final item in await engine.itemsBetween(timelineScope, day, day.add(const Duration(days: 1))))
          if (item.onPhone) ViewerPage.heroTag(item.id),
      };
      final tags = [for (final t in tester.widgetList<MediaTile>(find.byType(MediaTile))) t.heroTag];
      phoneTile = tags.indexWhere(onPhone.contains);
      driveTile = tags.indexWhere((t) => !onPhone.contains(t));
    }

    testWidgets('offers Trash for the phone\'s own, Archive for Drive\'s and Remove for both', (tester) async {
      await showMixed(tester);

      await toggle(tester, phoneTile, first: true);
      expect(find.text('Trash'), findsOneWidget);
      expect(find.text('Save'), findsNothing, reason: 'the phone already has its originals');
      await toggle(tester, driveTile);
      expect(find.text('Remove'), findsOneWidget);
      expect(find.text('Save'), findsOneWidget);
      await toggle(tester, phoneTile);
      expect(find.text('Archive'), findsOneWidget);
    });

    testWidgets('the sheet rises once its actions are known, with all of them', (tester) async {
      await showMixed(tester);
      await tester.longPress(find.byType(MediaTile).at(phoneTile));
      await tester.pump();
      expect(find.byType(ActionSheet), findsNothing);

      await tester.pump(summaryAfter);
      await tester.pump();
      expect(find.text('Trash'), findsOneWidget);
      await tester.pumpAndSettle();
    });

    testWidgets('Save shows once the selection is known to hold a Drive photo, and stays as it grows', (tester) async {
      await showMixed(tester);
      await tester.longPress(find.byType(MediaTile).at(phoneTile));
      await tester.pump();
      await tester.pump(Motion.normal);
      expect(find.text('Save'), findsNothing, reason: 'a phone photo alone has nothing to save');
      await tester.pump(summaryAfter);
      await tester.pumpAndSettle();

      await tester.tap(find.byType(MediaTile).at(driveTile));
      await tester.pump();
      expect(find.text('Save'), findsNothing, reason: 'not known yet to hold a Drive photo');
      await tester.pump(summaryAfter);
      await tester.pumpAndSettle();
      expect(find.text('Save'), findsOneWidget);

      await tester.tap(find.byType(MediaTile).at(phoneTile + 1 == driveTile ? phoneTile + 2 : phoneTile + 1));
      await tester.pump();
      expect(find.text('Save'), findsOneWidget, reason: 'a selection that grew still holds the Drive photo');
      await tester.pump(summaryAfter);
      await tester.pumpAndSettle();
    });

    testWidgets('a removal tapped before the summary catches up acts on the selection as it is now', (tester) async {
      await showMixed(tester);
      await toggle(tester, phoneTile, first: true);

      await tester.tap(find.byType(MediaTile).at(driveTile));
      await tester.pump();
      await tester.tap(find.text('Trash'));
      await tester.pump(summaryAfter);
      await tester.pumpAndSettle();

      expect(find.text('Cancel'), findsOneWidget, reason: 'both kinds are selected now, so it asks first');
      expect(selected(tester), hasLength(2));
    });

    testWidgets('a cancelled removal keeps the selection', (tester) async {
      await showMixed(tester);
      engine.trashRefused = true;

      await toggle(tester, phoneTile, first: true);
      await tester.tap(find.text('Trash'));
      await tester.pumpAndSettle();
      expect(selected(tester), hasLength(1), reason: 'Android\'s dialog said no');

      await toggle(tester, driveTile);
      await tester.tap(find.text('Remove'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
      expect(selected(tester), hasLength(2));
    });

    testWidgets('Remove offers no Undo: it would bring back only what was archived', (tester) async {
      await showMixed(tester);
      await toggle(tester, phoneTile, first: true);
      await toggle(tester, driveTile);

      await tester.tap(find.text('Remove'));
      await tester.pumpAndSettle();
      await tester.tap(find.widgetWithText(FilledButton, 'Remove'));
      await tester.pump();
      await tester.pump();

      expect(find.text('Moved 1 to the Trash, archived 1'), findsOneWidget);
      expect(find.text('Undo'), findsNothing);
      await tester.pumpAndSettle(const Duration(seconds: 10));
    });
  });

  testWidgets('when the library changes, the grid stays on screen while it loads again', (tester) async {
    final engine = _HeldDays(itemCount: 2000);
    await show(tester, engine);
    await tester.pumpAndSettle();
    final first = tester.widget<MediaTile>(find.byType(MediaTile).first).label;

    // The second newest item archived elsewhere, as sync or the viewer would, while the
    // engine takes its time to answer.
    final newest = await engine.itemsBetween(timelineScope, DateTime.utc(2026, 10), DateTime.utc(2026, 11));
    final answer = engine.hold = Completer();
    await engine.setMark({newest[1].id}, Mark.archived, on: true);
    await tester.pump();
    await tester.pump();

    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(find.byType(MediaTile), findsWidgets);
    answer.complete();
    await tester.pumpAndSettle();
    expect(tester.widget<MediaTile>(find.byType(MediaTile).first).label, first);
  });

  testWidgets('when a month loads again, only its new item fades in', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    final newest = await engine.itemsBetween(timelineScope, DateTime.utc(2026, 10), DateTime.utc(2026, 11));
    final (stayed, back) = (newest[0].id, newest[1].id);
    await engine.setMark({back}, Mark.archived, on: true);
    await show(tester, engine);
    await tester.pumpAndSettle();
    Finder tile(String id) => find.byWidgetPredicate((w) => w is MediaTile && w.heroTag == ViewerPage.heroTag(id));
    double opacity(String id) {
      var opacity = 1.0;
      tester.element(tile(id)).visitAncestorElements((e) {
        final widget = e.widget;
        if (widget is Opacity) opacity *= widget.opacity;
        if (widget is FadeTransition) opacity *= widget.opacity.value;
        return true;
      });
      return opacity;
    }

    await engine.setMark({back}, Mark.archived, on: false);
    for (var i = 0; i < 10 && tile(back).evaluate().isEmpty; i++) {
      await tester.pump();
    }
    await tester.pump(const Duration(milliseconds: 50));

    expect(opacity(back), lessThan(1));
    expect(opacity(stayed), 1);
    await tester.pumpAndSettle();
    expect(opacity(back), 1);
  });

  testWidgets('an empty library shows an empty state, not a grid', (tester) async {
    await show(tester, FakeEngine(itemCount: 0));
    await tester.pumpAndSettle();

    expect(find.byType(StateView), findsOneWidget);
    expect(find.byType(MediaTile), findsNothing);
  });
}

class _HeldDays extends FakeEngine {
  _HeldDays({super.itemCount});

  Completer<void>? hold;

  @override
  Future<List<LibraryDay>> days(LibraryScope scope) async {
    await hold?.future;
    return super.days(scope);
  }
}
