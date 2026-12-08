// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:intl/intl.dart';
import 'package:light_view/domain/models/mark.dart';
import 'package:light_view/domain/models/photo_search.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/presentation/smart_features/smart_feature_page.dart';
import 'package:light_view/presentation/timeline/timeline_view.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/providers/selection_provider.dart';
import 'package:light_view/ui/components/media_tile.dart';
import 'package:light_view/ui/components/progress_line.dart';
import 'package:light_view/ui/components/state_view.dart';

import 'pump_app.dart';

void main() {
  Future<void> openSearch(WidgetTester tester, [FakeEngine? engine]) async {
    await pumpApp(tester, engine ?? FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Search'));
    await tester.pumpAndSettle();
  }

  FakeEngine ready({int indexingLeft = 0, Duration photoSearchTime = Duration.zero}) => FakeEngine(
    itemCount: 2000,
    smartFeatures: FakeSmartFeatures()..set(Feature.photoSearch, const FeatureOn()),
    indexingLeft: indexingLeft,
    photoSearchTime: photoSearchTime,
  );

  Future<void> submit(WidgetTester tester, String words) async {
    await tester.enterText(find.byType(TextField), words);
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
  }

  const examples = [
    'playing with a dog',
    'birthday cake',
    'snow in the mountains',
    'sunset at the beach',
    'a cat asleep on a sofa',
    'people riding bicycles',
    'dinner on a table',
    'a red car',
    'children at a park',
  ];
  Finder shownExamples() => find.byWidgetPredicate((w) => w is Text && examples.contains(w.data));

  testWidgets('while Photo search is ready, three examples show until words are typed; one runs when tapped', (
    tester,
  ) async {
    await openSearch(tester, ready());
    expect(find.text('Describe a photo'), findsOneWidget);
    expect(find.text('TRY'), findsOneWidget);
    expect(shownExamples(), findsNWidgets(3));

    await tester.enterText(find.byType(TextField), 'dog');
    await tester.pump();
    expect(find.text('TRY'), findsNothing);
    expect(shownExamples(), findsNothing);
    expect(find.text('Recently taken'), findsOneWidget, reason: 'the quick links stay until a search');

    await tester.enterText(find.byType(TextField), '');
    await tester.pump();
    expect(shownExamples(), findsNWidgets(3));

    final example = tester.widget<Text>(shownExamples().first).data!;
    await tester.tap(shownExamples().first);
    await tester.pumpAndSettle();
    expect(tester.widget<TextField>(find.byType(TextField)).controller!.text, example);
    expect(find.byType(MediaTile), findsWidgets);
  });

  Future<List<String>> rankedIds(WidgetTester tester, FakeEngine engine, String words) async {
    final outcome = await tester.runAsync(() => engine.photoSearch(SearchQuery(words: words)));
    return (outcome! as PhotoSearchResults).ids;
  }

  testWidgets('a search answered after a newer one is never shown', (tester) async {
    final engine = ready(photoSearchTime: const Duration(seconds: 2));
    await openSearch(tester, engine);
    engine.photoSearchTime = Duration.zero;
    final cake = await rankedIds(tester, engine, 'cake');

    engine.photoSearchTime = const Duration(seconds: 2);
    await tester.enterText(find.byType(TextField), 'dog');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pump();
    engine.photoSearchTime = Duration.zero;
    await submit(tester, 'cake');
    // The older search answers last.
    await tester.pump(const Duration(seconds: 3));
    await tester.pumpAndSettle();

    expect(_idAt(tester, 0), cake.first);
    expect(find.text(results(cake.length)), findsOneWidget);
  });

  testWidgets('a large ranked list is read a slice at a time', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    final ids = await rankedIds(tester, engine, 'img');
    engine.itemsRead.clear();

    await submit(tester, 'img');

    expect(find.text(results(ids.length)), findsOneWidget);
    expect(engine.itemsRead, everyElement(lessThanOrEqualTo(rankedSlice)));
    expect(engine.itemsRead.fold(0, (a, b) => a + b), lessThan(ids.length));
  });

  testWidgets('an item hidden from ranked results leaves the grid and the selection', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    await submit(tester, 'dog');
    final (first, second) = (_idAt(tester, 0), _idAt(tester, 1));
    await tester.longPress(find.byType(MediaTile).at(0));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();

    await engine.setMark({first}, Mark.hidden, on: true);
    await tester.pumpAndSettle();

    final scope = ProviderScope.containerOf(tester.element(find.byType(TimelineView)));
    final shown = tester.widget<TimelineView>(find.byType(TimelineView)).scope;
    expect(scope.read(selectionProvider(shown)), {second});
    expect(_idAt(tester, 0), second);
    await tester.pump(summaryAfter);
  });

  testWidgets('a search the bridge fails on says Photo search can\'t load, and stops waiting', (tester) async {
    final engine = ready()..breakPhotoSearchNext = true;
    await openSearch(tester, engine);
    await submit(tester, 'dog');

    expect(find.text('Photo search can\'t load'), findsOneWidget);
    expect(find.byType(ProgressLine), findsNothing);
  });

  testWidgets('words search only when submitted', (tester) async {
    await openSearch(tester, ready());

    await tester.enterText(find.byType(TextField), 'dog');
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsNothing);

    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('while Photo search isn\'t ready, a link to it shows before a search, never over results', (
    tester,
  ) async {
    final features = FakeSmartFeatures();
    await openSearch(tester, FakeEngine(itemCount: 2000, smartFeatures: features));
    expect(find.text('Search by what\'s in a photo'), findsOneWidget);
    expect(find.text('TRY'), findsNothing);

    features.set(Feature.photoSearch, const FeatureOn(), lacking: true);
    await tester.pumpAndSettle();
    expect(find.text('Search by what\'s in a photo'), findsOneWidget, reason: 'its text pack is still to download');

    await submit(tester, 'panaji');
    expect(find.byType(MediaTile), findsWidgets);
    expect(find.text('Search by what\'s in a photo'), findsNothing);

    await tester.tap(find.byTooltip('Clear'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Search by what\'s in a photo'));
    await tester.pumpAndSettle();
    expect(find.byType(SmartFeaturePage), findsOneWidget);
  });

  testWidgets('ranked results keep the engine\'s order, with their count', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    final outcome = await tester.runAsync(() => engine.photoSearch(const SearchQuery(words: 'dog')));
    final ids = (outcome! as PhotoSearchResults).ids;

    await submit(tester, 'dog');

    expect(find.text(results(ids.length)), findsOneWidget);
    expect([for (var i = 0; i < 4; i++) _idAt(tester, i)], ids.take(4));
  });

  testWidgets('the viewer opened from ranked results swipes through them in their order', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    final outcome = await tester.runAsync(() => engine.photoSearch(const SearchQuery(words: 'dog')));
    final ids = (outcome! as PhotoSearchResults).ids;
    await submit(tester, 'dog');

    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();

    expect(tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id, ids[1]);
  });

  testWidgets('while Photo search is still indexing, one line under the count says so', (tester) async {
    await openSearch(tester, ready(indexingLeft: 3120));
    await submit(tester, 'dog');
    expect(find.text('Still indexing 3,120 photos: more may match'), findsOneWidget);
  });

  testWidgets('a ranked search that finds nothing suggests other words', (tester) async {
    await openSearch(tester, ready());
    await submit(tester, 'zebra');
    expect(find.text('Nothing matches'), findsOneWidget);
    expect(find.text('Try other words, or fewer filters.'), findsOneWidget);
  });

  testWidgets('a search Photo search can\'t load for says so and leads to its page', (tester) async {
    final engine = ready()..failPhotoSearchNext = true;
    await openSearch(tester, engine);
    await submit(tester, 'dog');

    expect(find.text('Photo search can\'t load'), findsOneWidget);
    await tester.tap(find.text('Open Photo search'));
    await tester.pumpAndSettle();
    expect(find.byType(SmartFeaturePage), findsOneWidget);
  });

  testWidgets('a slow search shows a line only after 400 ms, keeping what was shown', (tester) async {
    await openSearch(tester, ready(photoSearchTime: const Duration(seconds: 2)));
    await tester.enterText(find.byType(TextField), 'dog');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pump();

    await tester.pump(const Duration(milliseconds: 300));
    expect(find.byType(ProgressLine), findsNothing);
    await tester.pump(const Duration(milliseconds: 200));
    expect(find.byType(ProgressLine), findsOneWidget);

    await tester.pumpAndSettle();
    expect(find.byType(ProgressLine), findsNothing);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('a search shows what matches every word, or says nothing does', (tester) async {
    await openSearch(tester);

    await tester.enterText(find.byType(TextField), 'panaji');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsWidgets);

    await tester.enterText(find.byType(TextField), 'panaji nowhere');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsNothing);
    expect(find.byType(StateView), findsOneWidget);
  });

  testWidgets('a filter narrows the search, and its sheet\'s Clear goes back to the quick links', (tester) async {
    await openSearch(tester);
    await tester.tap(find.text('Place'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Panaji'));
    await tester.pumpAndSettle();
    expect(find.text('Panaji'), findsOneWidget, reason: 'the chip names the place');
    expect(find.byType(MediaTile), findsWidgets);

    await tester.tap(find.text('Panaji'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Clear'));
    await tester.pumpAndSettle();
    expect(find.text('Panaji'), findsNothing);
    expect(find.byType(MediaTile), findsNothing);
  });
}

String results(int count) => '${NumberFormat.decimalPattern('en').format(count)} results';

String _idAt(WidgetTester tester, int index) =>
    (tester.widget<MediaTile>(find.byType(MediaTile).at(index)).heroTag! as String).substring('item:'.length);
