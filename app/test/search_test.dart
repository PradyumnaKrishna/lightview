// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/mark.dart';
import 'package:light_view/domain/models/photo_search.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/presentation/search/search_page.dart';
import 'package:light_view/presentation/smart_features/smart_feature_page.dart';
import 'package:light_view/presentation/timeline/item_tile.dart';
import 'package:light_view/presentation/timeline/timeline_view.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/providers/search_providers.dart';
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

  FakeEngine ready({Duration photoSearchTime = Duration.zero}) => FakeEngine(
    itemCount: 2000,
    smartFeatures: FakeSmartFeatures()..set(Feature.photoSearch, const FeatureOn()),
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
    expect(shownExamples(), findsNWidgets(3));

    await tester.enterText(find.byType(TextField), 'dog');
    await tester.pump();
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
    final answer = await tester.runAsync<SearchAnswer>(
      () => engine.search.search((text: words, chosen: const [], declined: const {}, picks: const {})),
    );
    return answer!.ids;
  }

  testWidgets('a search answered after a newer one is never shown', (tester) async {
    final engine = ready(photoSearchTime: const Duration(seconds: 2));
    await openSearch(tester, engine);
    engine.search.photoSearchTime = Duration.zero;
    final cake = await rankedIds(tester, engine, 'cake');

    engine.search.photoSearchTime = const Duration(seconds: 2);
    await tester.enterText(find.byType(TextField), 'dog');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pump();
    engine.search.photoSearchTime = Duration.zero;
    await submit(tester, 'cake');
    // The older search answers last.
    await tester.pump(const Duration(seconds: 3));
    await tester.pumpAndSettle();

    expect(_idAt(tester, 0), cake.first);
    expect(shown(tester), cake.length);
  });

  testWidgets('a large ranked list is read a slice at a time', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    final ids = await rankedIds(tester, engine, 'img');
    engine.itemsRead.clear();

    await submit(tester, 'img');

    expect(shown(tester), ids.length);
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
    expect(shownExamples(), findsNothing);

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

  testWidgets('the viewer opened from ranked results swipes through them in their order', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    final ids = await rankedIds(tester, engine, 'dog');
    await submit(tester, 'dog');

    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();

    expect(tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id, ids[1]);
  });

  testWidgets('a search Photo search can\'t load for says so and leads to its page', (tester) async {
    final engine = ready()..search.failPhotoSearchNext = true;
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

  testWidgets('a search nothing matches says so', (tester) async {
    await openSearch(tester);
    await submit(tester, 'panaji nowhere');

    expect(find.byType(MediaTile), findsNothing);
    expect(find.byType(StateView), findsOneWidget);
  });

  testWidgets('a place the words name lights its chip, and taking it back leaves the words as words', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await openSearch(tester, engine);
    await submit(tester, 'panaji');
    expect(chip('Panaji'), findsOneWidget, reason: 'the place chip names the place the words read');
    expect(field(tester), 'panaji', reason: 'the field keeps them');

    await tester.tap(remove('Panaji'));
    await tester.pumpAndSettle();
    expect(chip('Panaji'), findsNothing);

    await submit(tester, 'panaji');
    expect(chip('Panaji'), findsNothing, reason: 'a reading taken back stays taken back');
    engine.search.failPhotoSearchNext = true;
    await submit(tester, 'panaji');
    engine.smartFeatures.set(Feature.photoSearch, const FeatureOff());
    await submit(tester, 'panaji');
    expect(chip('Panaji'), findsNothing, reason: 'after a search that failed');
  });

  testWidgets('results under the search bar have no fade over their first row', (tester) async {
    await openSearch(tester);
    await submit(tester, 'panaji');
    final fades = find.descendant(
      of: find.byType(TimelineView),
      matching: find.byWidgetPredicate(
        (w) => w is DecoratedBox && w.decoration is BoxDecoration && (w.decoration as BoxDecoration).gradient != null,
      ),
    );
    expect(fades, findsNothing);
  });

  testWidgets('tapping a guessed chip keeps the guess, lit, for those words', (tester) async {
    final engine = FakeEngine(itemCount: 2000)
      ..search.readings['vietjam'] = [
        const FakeReading('vietjam', [PlaceFilter('Vietnam')], labels: ['Vietnam'], guessed: true),
      ];
    await openSearch(tester, engine);
    await submit(tester, 'vietjam');
    final guess = tester.widget<InputChip>(find.widgetWithText(InputChip, 'Vietnam'));
    expect(guess.side, isNotNull, reason: 'a guess is outlined');

    await tester.tap(find.widgetWithText(InputChip, 'Vietnam'));
    await tester.pumpAndSettle();
    expect(tester.widget<InputChip>(find.widgetWithText(InputChip, 'Vietnam')).side, isNull);
  });

  testWidgets('a typed chip holds only while the field holds its words, as whole words', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    final priya = engine.people.now.first;
    await engine.people.rename(priya.id, 'Priya');
    engine.search.readings['priya'] = [
      FakeReading('priya', [PersonFilter(priya.id)], labels: const ['Priya']),
    ];
    await openSearch(tester, engine);
    await submit(tester, 'priya');

    await tester.enterText(find.byType(TextField), 'priyanka');
    await tester.pump();
    expect(lit(tester, SearchKind.person), isEmpty);
    expect(chip('Priya'), findsNothing);

    await tester.enterText(find.byType(TextField), 'priya beach');
    await tester.pump();
    expect(lit(tester, SearchKind.person), [PersonFilter(priya.id)]);

    await tester.enterText(find.byType(TextField), '');
    await tester.pump();
    expect(lit(tester, SearchKind.person), isEmpty, reason: 'a person picked next is asked for alone');
  });

  testWidgets('a person typed beside one chosen by hand is asked for too', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    final [first, second, ...] = engine.people.now;
    await engine.people.rename(second.id, 'Ammu');
    engine.search.readings['ammu'] = [
      FakeReading('ammu', [PersonFilter(second.id)], labels: const ['Ammu']),
    ];
    await openSearch(tester, engine);
    final search = ProviderScope.containerOf(tester.element(find.byType(SearchPage))).read(searchProvider.notifier);
    await tester.runAsync(() => search.choose(SearchKind.person, [(value: PersonFilter(first.id), label: null)]));
    await submit(tester, 'ammu');

    expect(lit(tester, SearchKind.person), [PersonFilter(first.id), PersonFilter(second.id)]);
  });

  testWidgets('words that name a person and a month are undecided; choosing the month sets it', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    final june = engine.people.now.first;
    await engine.people.rename(june.id, 'June');
    const month = MonthFilter(Month.june);
    engine.search.readings['june'] = [
      FakeReading(
        'june',
        [PersonFilter(june.id)],
        labels: const ['June'],
        candidates: [(value: PersonFilter(june.id), label: 'June'), const (value: month, label: null)],
      ),
    ];
    await openSearch(tester, engine);
    await submit(tester, 'june');
    expect(chip('June · 2 meanings'), findsOneWidget);

    await tester.tap(chip('June · 2 meanings'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ListTile, 'June').last);
    await tester.pumpAndSettle();

    expect(lit(tester, SearchKind.dates), [month]);
  });

  testWidgets('a city typed or chosen by hand shows the photos nearby after a Nearby header', (tester) async {
    await openSearch(tester);
    Future<void> expectNearby() async {
      await tester.dragUntilVisible(find.text('Nearby'), find.byType(CustomScrollView).first, const Offset(0, -500));
      expect(find.text('Nearby'), findsOneWidget);
    }

    await submit(tester, 'bengaluru');
    expect(chip('Bengaluru'), findsOneWidget);
    await expectNearby();

    final search = ProviderScope.containerOf(tester.element(find.byType(SearchPage))).read(searchProvider.notifier);
    await tester.runAsync(search.clearWords);
    await tester.runAsync(
      () => search.choose(SearchKind.place, [(value: const PlaceFilter('Bengaluru'), label: 'Bengaluru')]),
    );
    await tester.pumpAndSettle();
    await expectNearby();
  });
}

Finder chip(String label) => find.widgetWithText(InputChip, label);

/// [label]'s chip's ✕.
Finder remove(String label) => find.descendant(of: chip(label), matching: find.byIcon(Icons.clear));

String field(WidgetTester tester) => tester.widget<TextField>(find.byType(TextField)).controller!.text;

/// The values of [kind] the search holds photos to now.
List<SearchFilter> lit(WidgetTester tester, SearchKind kind) => [
  for (final p in ProviderScope.containerOf(tester.element(find.byType(SearchPage))).read(searchProvider).inForce(kind))
    p.value,
];

int shown(WidgetTester tester) =>
    ProviderScope.containerOf(tester.element(find.byType(SearchPage))).read(rankedListProvider)!.ids.length;

String _idAt(WidgetTester tester, int index) => tester.widget<ItemTile>(find.byType(ItemTile).at(index)).item.id;
