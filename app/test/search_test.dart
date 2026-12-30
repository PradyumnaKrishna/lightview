// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart' hide SearchController;
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/mark.dart';
import 'package:light_view/domain/models/photo_search.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/domain/models/trash_move.dart';
import 'package:light_view/domain/models/viewer_item.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/presentation/search/filter_bar.dart';
import 'package:light_view/presentation/search/search_chip.dart';
import 'package:light_view/presentation/search/search_filters.dart';
import 'package:light_view/presentation/search/search_page.dart';
import 'package:light_view/presentation/smart_features/smart_feature_page.dart';
import 'package:light_view/presentation/timeline/item_tile.dart';
import 'package:light_view/presentation/timeline/timeline_view.dart';
import 'package:light_view/presentation/viewer/details/details_panel.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/providers/search_providers.dart';
import 'package:light_view/providers/selection_provider.dart';
import 'package:light_view/ui/components/list_row.dart';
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

  testWidgets('while Photo search isn\'t ready, its card shows before a search, never over results', (tester) async {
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

  testWidgets('Photo search on but short of files asks to finish its download, not to turn it on', (tester) async {
    final features = FakeSmartFeatures()..set(Feature.photoSearch, const FeatureOn(), lacking: true);
    await openSearch(tester, FakeEngine(itemCount: 2000, smartFeatures: features));

    expect(find.textContaining('Finish download'), findsOneWidget);
    expect(find.textContaining('Turn on'), findsNothing);
  });

  testWidgets('until every photo was looked at once, words match names alone and the card says how far it is', (
    tester,
  ) async {
    final features = FakeSmartFeatures()..set(Feature.photoSearch, const FeatureOn(), indexed: 62);
    await openSearch(tester, FakeEngine(itemCount: 2000, smartFeatures: features));
    expect(find.text('Getting photos ready · 62%'), findsOneWidget);
    expect(find.text('Places, cameras, file names'), findsOneWidget);
    expect(shownExamples(), findsNothing);

    features.set(Feature.photoSearch, const FeatureOn());
    await tester.pumpAndSettle();
    expect(find.text('Search by what\'s in a photo'), findsNothing);
    expect(shownExamples(), findsNWidgets(3));
  });

  testWidgets('+ Filter holds the kinds that have no button, and types take the button of a library with no places', (
    tester,
  ) async {
    Future<List<String>> buttons() async => [
      for (final chip in tester.widgetList<FilterChip>(find.byType(FilterChip))) (chip.label as Text).data!,
    ];
    Future<List<String>> others() async {
      await tester.ensureVisible(find.text('Filter'));
      await tester.tap(find.text('Filter'));
      await tester.pumpAndSettle();
      final texts = find.descendant(of: find.byType(Dialog), matching: find.byType(Text));
      return [for (final text in tester.widgetList<Text>(texts).skip(1)) text.data!];
    }

    tester.view.physicalSize = const Size(412, 915) * tester.view.devicePixelRatio;
    addTearDown(tester.view.reset);
    await openSearch(tester);
    expect(await buttons(), ['Date', 'Place', 'Collection']);
    expect(await others(), ['Camera', 'Type']);

    await pumpApp(
      tester,
      FakeEngine(itemCount: 2000),
      key: UniqueKey(),
      overrides: [
        placesProvider.overrideWith((ref) async => const []),
        camerasProvider.overrideWith((ref) async => const []),
      ],
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Search'));
    await tester.pumpAndSettle();
    expect(await buttons(), ['Date', 'Collection', 'Type']);
    expect(find.text('Filter'), findsNothing, reason: 'nothing is left to add');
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

  testWidgets('a place searched from the details is a search of its own; the one below stays', (tester) async {
    final engine = ready();
    await openSearch(tester, engine);
    await submit(tester, 'dog');
    final first = _idAt(tester, 0);
    final place = (await engine.open(first, fetch: false)).details!.place!;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    final row = find.descendant(of: find.byType(DetailsPanel), matching: find.textContaining(place.city));
    await tester.ensureVisible(row);
    await tester.pumpAndSettle();
    await tester.tap(row);
    await tester.pumpAndSettle();

    final opened = ProviderScope.containerOf(tester.element(find.byType(FilterBar).last)).read(searchProvider);
    expect(opened.draft.text, isEmpty);
    expect(opened.inForce(SearchKind.place).map((p) => p.value), [isA<PlaceFilter>()]);

    while (find.byType(ViewerPage, skipOffstage: false).evaluate().isNotEmpty) {
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
    }
    expect(field(tester), 'dog');
    expect(lit(tester, SearchKind.place), isEmpty);
    expect(_idAt(tester, 0), first);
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

  testWidgets('a filter narrows the search, and its sheet\'s Clear goes back to the start', (tester) async {
    await openSearch(tester);
    await tester.tap(find.text('Place'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Panaji'));
    await tester.pumpAndSettle();
    expect(chip('Panaji'), findsOneWidget, reason: 'the chip names the place');
    expect(find.byType(MediaTile), findsWidgets);

    await tester.tap(chip('Panaji'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Clear'));
    await tester.pumpAndSettle();
    expect(chip('Panaji'), findsNothing);
    expect(find.byType(MediaTile), findsNothing);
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
    await tester.tap(find.text('Filter'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Camera'));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(ListRow).first);
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();
    expect(chip('Panaji'), findsNothing, reason: 'when a filter is chosen next');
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

  testWidgets('a name being typed is suggested, and choosing it sets its chip and takes its words', (tester) async {
    await openSearch(tester);
    await tester.enterText(find.byType(TextField), 'sunset beng');
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ListRow, 'Bengaluru'));
    await tester.pumpAndSettle();

    expect(chip('Bengaluru'), findsOneWidget);
    expect(field(tester), 'sunset');
  });

  testWidgets('a suggestion tapped after more is typed still takes its words', (tester) async {
    await openSearch(tester);
    final search = ProviderScope.containerOf(tester.element(find.byType(SearchPage)));
    final controller = search.read(searchProvider.notifier)..type('sunset beng');
    await tester.pumpAndSettle();
    final bengaluru = search.read(searchProvider).suggestions.names.firstWhere((s) => s.pick.label == 'Bengaluru');

    controller.type('sunset bengal');
    await tester.runAsync(() => controller.pick(bengaluru));
    await tester.pumpAndSettle();

    expect(chip('Bengaluru'), findsOneWidget);
    expect(field(tester), 'sunset');
  });

  testWidgets('a place chosen over one the words read takes those words, wherever they were typed', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    engine.search.readings['panaji beach'] = [
      const FakeReading('panaji', [PlaceFilter('Panaji')], labels: ['Panaji']),
    ];
    await openSearch(tester, engine);
    await submit(tester, '  panaji beach');

    await tester.tap(chip('Panaji'));
    await tester.pumpAndSettle();
    final other = tester.widgetList<ListRow>(find.byType(ListRow)).firstWhere((r) => r.title != 'Panaji').title;
    await tester.tap(find.widgetWithText(ListRow, other));
    await tester.pumpAndSettle();

    expect(chip(other), findsOneWidget);
    expect(field(tester), 'beach');
  });

  testWidgets('a type the words read and then chose by hand goes with one removal', (tester) async {
    await openSearch(tester);
    await submit(tester, 'videos');
    await tester.tap(chip('Videos'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();
    expect(field(tester), '', reason: 'the words were for the type');

    await tester.tap(remove('Videos'));
    await tester.pumpAndSettle();
    expect(chip('Videos'), findsNothing);
  });

  testWidgets('the labelled filters stay after a search until a chip is in force', (tester) async {
    await openSearch(tester);
    await submit(tester, 'dog');
    expect(find.widgetWithText(FilterChip, 'Date'), findsOneWidget);
    await submit(tester, 'panaji');
    expect(chip('Panaji'), findsOneWidget);
    expect(find.widgetWithText(FilterChip, 'Date'), findsNothing);
  });

  testWidgets('beside chips, + Filter offers every kind, each opening its picker', (tester) async {
    await openSearch(tester);
    await submit(tester, 'panaji');

    await tester.tap(find.text('Filter'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Type'));
    await tester.pumpAndSettle();
    expect(find.text('Screenshots'), findsOneWidget);
  });

  testWidgets('cameras are chosen by maker, those that name none last, and a choice stays while others are looked at', (
    tester,
  ) async {
    final engine = FakeEngine(itemCount: 2000);
    engine.search.makers.remove('Canon EOS R6');
    await openSearch(tester, engine);
    await tester.tap(find.text('Filter'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Camera'));
    await tester.pumpAndSettle();
    Future<void> tap(String text) async {
      await tester.tap(find.text(text));
      await tester.pumpAndSettle();
    }

    await tap('Google');
    await tap('All');
    expect(
      tester.getTopLeft(find.text('Other')).dy,
      greaterThan(
        [
          for (final m in ['Google', 'Samsung', 'Apple']) tester.getTopLeft(find.text(m)).dy,
        ].reduce(max),
      ),
    );
    await tap('Other');
    expect(find.text('Pixel 7'), findsNothing);
    await tap('EOS R6');
    await tap('Apply');

    expect(lit(tester, SearchKind.camera).toSet(), {
      const CameraFilter('Google Pixel 7'),
      const CameraFilter('Google Pixel 9a'),
      const CameraFilter('Canon EOS R6'),
    });
    expect(find.byType(ChipView), findsOneWidget);
  });

  testWidgets('with many cameras both sides scroll, and the sheet stays', (tester) async {
    final makers = [
      for (var m = 0; m < 20; m++)
        (
          name: 'Maker $m',
          cameras: [
            for (var c = 0; c < 20; c++) (model: 'Model $m-$c', names: ['Maker $m Model $m-$c']),
          ],
        ),
    ];
    await pumpApp(
      tester,
      FakeEngine(itemCount: 200),
      overrides: [cameraMakersProvider.overrideWith((ref) async => makers)],
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Search'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Filter'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Camera'));
    await tester.pumpAndSettle();

    await tester.drag(find.text('Model 0-1'), const Offset(0, -300));
    await tester.pumpAndSettle();
    expect(find.text('Model 0-1').hitTestable(), findsNothing);
    expect(find.text('Maker 0').hitTestable(), findsOneWidget, reason: 'the makers did not move');
    await tester.drag(find.text('Maker 1'), const Offset(0, -300));
    await tester.pumpAndSettle();
    expect(find.text('Maker 0').hitTestable(), findsNothing);
    await tester.drag(find.byType(ListRow).hitTestable().first, const Offset(0, 900));
    await tester.pumpAndSettle();

    expect(find.byType(BottomSheet), findsOneWidget, reason: 'dragging a list down never closes the sheet');
    expect(find.text('Apply').hitTestable(), findsOneWidget);
  });

  group('a range', () {
    final thisYear = DateTime.now().year;

    Future<void> tap(WidgetTester tester, String text) async {
      await tester.tap(find.text(text));
      await tester.pumpAndSettle();
    }

    Future<int> openRange(WidgetTester tester) async {
      tester.view.physicalSize = const Size(412, 915) * tester.view.devicePixelRatio;
      addTearDown(tester.view.reset);
      final engine = FakeEngine(itemCount: 6000);
      final oldest = (await engine.search.years()).last.year;
      await openSearch(tester, engine);
      await tap(tester, 'Date');
      await tap(tester, 'Pick a range');
      return oldest;
    }

    testWidgets('of months reaches any year from its name, and starts again on a third', (tester) async {
      final oldest = await openRange(tester);
      await tap(tester, '$thisYear');
      await tap(tester, '$oldest');
      await tap(tester, 'May');
      expect(find.text('Same month'), findsOneWidget);
      await tap(tester, 'Aug');
      expect(find.text('May $oldest'), findsOneWidget);
      expect(find.text('Aug $oldest'), findsOneWidget);
      await tap(tester, 'Mar');
      await tap(tester, 'Feb');
      await tap(tester, 'Apply');

      expect(lit(tester, SearchKind.dates), [DaysFilter(DateTime.utc(oldest, 2), DateTime.utc(oldest, 3, 31))]);
      expect(chip('Feb – Mar $oldest'), findsOneWidget);
    });

    testWidgets('runs from one year into the next, by its arrows or a swipe', (tester) async {
      await openRange(tester);
      expect(tester.widget<IconButton>(find.widgetWithIcon(IconButton, Icons.chevron_right)).onPressed, isNull);
      await tester.tap(find.byTooltip('Earlier'));
      await tester.pumpAndSettle();
      await tester.fling(find.text('Jun'), const Offset(300, 0), 1000);
      await tester.pumpAndSettle();
      await tap(tester, 'Nov');
      await tester.fling(find.text('Jun'), const Offset(-300, 0), 1000);
      await tester.pumpAndSettle();
      await tap(tester, 'Feb');
      await tap(tester, 'Apply');

      expect(chip('Nov ${thisYear - 2} – Feb ${thisYear - 1}'), findsOneWidget);
    });

    testWidgets('is exact to the day from either end, and never turns round', (tester) async {
      final oldest = await openRange(tester);
      await tap(tester, '$thisYear');
      await tap(tester, '$oldest');
      await tap(tester, 'Mar');
      await tap(tester, 'Jun');
      await tap(tester, 'From');
      expect(find.text('March $oldest'), findsOneWidget, reason: 'the days of the month it starts in');
      await tap(tester, '12');
      expect(find.text('30 Jun $oldest'), findsOneWidget, reason: 'the other end stays');
      await tap(tester, 'To');
      await tap(tester, '4');
      await tester.tap(find.byTooltip('Earlier'));
      await tester.pumpAndSettle();
      await tap(tester, 'Whole month');
      expect(find.text('31 May $oldest'), findsOneWidget);
      await tap(tester, 'From');
      for (var month = 3; month < 6; month++) {
        await tester.tap(find.byTooltip('Later'));
        await tester.pumpAndSettle();
      }
      await tap(tester, '9');
      await tap(tester, 'Apply');

      expect(lit(tester, SearchKind.dates), [DaysFilter(DateTime.utc(oldest, 6, 9), DateTime.utc(oldest, 6, 9))]);
    });
  });

  /// Searches the archive and the trash, with one photo there, whose ID it gives.
  Future<String> searchPutAway(WidgetTester tester, FakeEngine engine) async {
    engine.putOnPhone(5);
    await engine.addPhone();
    final onPhone = (await engine.itemsBetween(
      timelineScope,
      DateTime.utc(2000),
      DateTime.utc(2100),
    )).firstWhere((i) => i.onPhone).id;
    await engine.moveToTrash({onPhone}, TrashMove.toTrash);
    await openSearch(tester, engine);
    await tester.tap(find.text('Collection'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Archive'));
    await tester.tap(find.text('Trash'));
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();
    return onPhone;
  }

  Finder tile(bool Function(String id) of) =>
      find.byWidgetPredicate((w) => w is MediaTile && of((w.heroTag! as String).substring('item:'.length)));

  testWidgets('the archive and the trash are searched only once chosen, and share a chip', (tester) async {
    final engine = FakeEngine(itemCount: 200);
    final onPhone = await searchPutAway(tester, engine);
    final archived = await engine.itemsBetween(archivedScope, DateTime.utc(2000), DateTime.utc(2100));

    expect(chip('Archive or Trash'), findsOneWidget);
    expect(_ids(tester), containsAll([onPhone, archived.first.id]));
    expect({onPhone, for (final i in archived) i.id}, containsAll(_ids(tester)));
    expect(find.bySemanticsLabel(RegExp(r', archived$')), findsWidgets);
  });

  testWidgets('a trashed photo found with others can only be restored', (tester) async {
    final engine = FakeEngine(itemCount: 200);
    final onPhone = await searchPutAway(tester, engine);

    await tester.longPress(tile((id) => id == onPhone).first);
    await tester.pumpAndSettle();
    expect(find.text('Delete'), findsOneWidget);
    await tester.tap(tile((id) => id != onPhone).first);
    await tester.pumpAndSettle();
    expect(find.text('Delete'), findsNothing);
    expect(find.text('Share'), findsNothing);
    await tester.tap(find.text('Restore'));
    await tester.pumpAndSettle();

    expect(engine.inTrash, isEmpty);
  });

  testWidgets('the details close on a swipe to a photo in the trash, which has none', (tester) async {
    final onPhone = await searchPutAway(tester, FakeEngine(itemCount: 200));
    await tester.tap(tile((id) => id != onPhone).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsOneWidget);

    await tester.fling(find.byType(PageView), const Offset(400, 0), 1500);
    await tester.pumpAndSettle();
    expect(find.text('Restore'), findsOneWidget, reason: 'the photo in the trash shows');
    expect(find.byType(DetailsPanel), findsNothing);
  });

  testWidgets('an archived photo found offers Unarchive before its details are read', (tester) async {
    final onPhone = await searchPutAway(tester, _NeverOpens(itemCount: 200));
    await tester.tap(tile((id) => id != onPhone).first);
    await tester.pumpAndSettle();
    expect(find.text('Unarchive'), findsOneWidget);
  });

  test('the last month ends on a day it has, and whole years are said as years', () {
    expect(DaysFilter.lastMonths(1, DateTime.utc(2026, 3, 31)).from, DateTime.utc(2026, 2, 28));
    final l10n = lookupAppLocalizations(const Locale('en'));
    String said(DaysFilter days) => days.look(l10n, null).name;
    expect(said(DaysFilter(DateTime.utc(2012), DateTime.utc(2014, 12, 31))), '2012 – 2014');
    expect(said(DaysFilter(DateTime.utc(2012), DateTime.utc(2012, 12, 31))), 'In 2012');
  });

  testWidgets('typed words leaving favorites out stay through the Collection picker', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    engine.search.readings['not favorites'] = [
      const FakeReading('not favorites', [CollectionFilter(SearchCollection.favorites)], mode: SearchMode.none),
    ];
    await openSearch(tester, engine);
    await submit(tester, 'not favorites');
    expect(chip('Not Favorites'), findsOneWidget);

    await tester.tap(find.text('Filter'));
    await tester.pumpAndSettle();
    await tester.tap(find.descendant(of: find.byType(Dialog), matching: find.text('Collection')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();

    expect(chip('Not Favorites'), findsOneWidget);
  });

  group('people', () {
    FakeEngine withPeople() =>
        FakeEngine(itemCount: 2000, smartFeatures: FakeSmartFeatures()..set(Feature.people, const FeatureOn()));

    Future<void> openPicker(WidgetTester tester, Finder from) async {
      await tester.tap(from);
      await tester.pumpAndSettle();
    }

    Future<void> tapRow(WidgetTester tester, String name, [int times = 1]) async {
      for (var i = 0; i < times; i++) {
        await tester.tap(find.widgetWithText(ListTile, name));
        await tester.pump();
      }
    }

    Future<void> done(WidgetTester tester) async {
      await tester.tap(find.text('Done'));
      await tester.pumpAndSettle();
    }

    testWidgets('people chosen in the picker share one chip; its footer says how they hold together', (tester) async {
      await openSearch(tester, withPeople());
      await openPicker(tester, find.text('Filter'));
      await openPicker(tester, find.descendant(of: find.byType(Dialog), matching: find.text('People')));
      SegmentedButton<SearchMode> footer() => tester.widget(find.byType(SegmentedButton<SearchMode>));
      await tapRow(tester, 'Asha');
      expect(footer().onSelectionChanged, isNull, reason: 'it matters from two people on');
      await tapRow(tester, 'Ravi');
      await tapRow(tester, 'Maa');
      await done(tester);
      expect(find.bySemanticsLabel('Asha & Ravi & Maa'), findsOneWidget);

      await openPicker(tester, find.bySemanticsLabel('Asha & Ravi & Maa'));
      await tester.tap(find.text('Any of them'));
      await done(tester);
      expect(find.bySemanticsLabel('Asha or Ravi or Maa'), findsOneWidget);
    });

    testWidgets('the picker lists only who its search names, and everyone once cleared', (tester) async {
      await openSearch(tester, withPeople());
      await openPicker(tester, find.text('Filter'));
      await openPicker(tester, find.descendant(of: find.byType(Dialog), matching: find.text('People')));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'ash');
      await tester.pumpAndSettle();
      expect(find.widgetWithText(ListTile, 'Asha'), findsOneWidget);
      expect(find.widgetWithText(ListTile, 'Ravi'), findsNothing);

      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), '');
      await tester.pumpAndSettle();
      expect(find.widgetWithText(ListTile, 'Ravi'), findsOneWidget);
    });

    testWidgets('the last face opens everyone when the row can\'t hold them', (tester) async {
      await openSearch(
        tester,
        FakeEngine(
          itemCount: 2000,
          namedPeople: 40,
          smartFeatures: FakeSmartFeatures()..set(Feature.people, const FeatureOn()),
        ),
      );
      await tester.scrollUntilVisible(find.text('More'), 200, scrollable: find.byType(Scrollable).last);
      await openPicker(tester, find.text('More'));
      expect(find.text('Choose people'), findsOneWidget);
    });

    testWidgets('an undecided chip opens the picker on its words; choosing one lights it alone', (tester) async {
      final engine = withPeople();
      final [first, second, ...] = engine.people.now;
      await engine.people.rename(first.id, 'Priya Sharma');
      await engine.people.rename(second.id, 'Priya Nair');
      final both = [PersonFilter(first.id), PersonFilter(second.id)];
      engine.search.readings['priya'] = [
        FakeReading(
          'priya',
          both,
          labels: const ['Priya Sharma', 'Priya Nair'],
          candidates: [(value: both[0], label: 'Priya Sharma'), (value: both[1], label: 'Priya Nair')],
        ),
      ];
      await openSearch(tester, engine);
      await submit(tester, 'priya');
      expect(lit(tester, SearchKind.person), isEmpty, reason: 'no one is picked');

      await openPicker(tester, chip('Priya · 2 people'));
      expect(find.bySemanticsLabel('Matching “priya”'), findsOneWidget);
      expect(tester.widget<TextField>(find.byType(TextField).last).controller!.text, 'priya');
      await tapRow(tester, 'Priya Nair');
      await done(tester);

      expect(lit(tester, SearchKind.person), [PersonFilter(second.id)]);
      expect(chip('Priya N.'), findsOneWidget);
      expect(field(tester), 'priya', reason: 'the words stay, read as the one chosen');

      await submit(tester, 'dog');
      await submit(tester, 'priya');
      expect(lit(tester, SearchKind.person), [PersonFilter(second.id)], reason: 'the pick holds for those words');
    });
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
    ProviderScope.containerOf(tester.element(find.byType(SearchPage)))
        .read(rankedListProvider)
        .values
        .single
        .ids
        .length;

Set<String> _ids(WidgetTester tester) => {
  for (final t in tester.widgetList<MediaTile>(find.byType(MediaTile)))
    (t.heroTag! as String).substring('item:'.length),
};

String _idAt(WidgetTester tester, int index) => tester.widget<ItemTile>(find.byType(ItemTile).at(index)).item.id;

class _NeverOpens extends FakeEngine {
  _NeverOpens({required super.itemCount});

  @override
  Future<ViewerItem> open(String itemId, {bool fetch = true}) => Completer<ViewerItem>().future;
}
