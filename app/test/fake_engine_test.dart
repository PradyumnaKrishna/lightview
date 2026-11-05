// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/library_day.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/routing/routes.dart';

void main() {
  int total(List<LibraryDay> days) => days.fold(0, (sum, d) => sum + d.count);

  test('the generated library is the user\'s size, spans about ten years, and is the same every time', () async {
    final days = await FakeEngine().days(timelineScope);
    final all =
        total(days) + total(await FakeEngine().days(archivedScope)) + total(await FakeEngine().days(hiddenScope));

    expect(all, 15600);
    expect(days.first.day.difference(days.last.day).inDays, inInclusiveRange(9 * 365, 11 * 365));
    expect((await FakeEngine().days(timelineScope)).map((d) => d.count), days.map((d) => d.count));
  });

  test('items between two days include the first day and exclude the last, newest first', () async {
    final engine = FakeEngine();
    final days = await engine.days(timelineScope);

    // Days 1 to 3 (newest first), up to but not including day 0.
    final items = await engine.itemsBetween(timelineScope, days[3].day, days[0].day);

    expect(items.length, days[1].count + days[2].count + days[3].count);
    for (var i = 1; i < items.length; i++) {
      expect(items[i - 1].capturedAt.isBefore(items[i].capturedAt), isFalse);
    }
  });

  test('hidden items appear only in the hidden scope', () async {
    final engine = FakeEngine();
    final hidden = {
      for (final d in await engine.days(hiddenScope))
        ...await engine.itemsBetween(hiddenScope, d.day, d.day.add(const Duration(days: 1))),
    };
    final elsewhere = [
      for (final scope in [
        timelineScope,
        favoritesScope,
        archivedScope,
        albumScope('Family'),
        searchScope(const SearchQuery()),
      ])
        ...await engine.itemsBetween(scope, DateTime.utc(2000), DateTime.utc(2100)),
    ];

    expect(hidden, isNotEmpty);
    expect(elsewhere.where(hidden.contains), isEmpty);
  });

  test('search finds archived items and needs every word', () async {
    final engine = FakeEngine();
    Future<int> count(Scope scope) async => (await engine.days(scope)).fold<int>(0, (sum, d) => sum + d.count);

    expect(await count(searchScope(const SearchQuery())), await count(timelineScope) + await count(archivedScope));
    final panaji = await count(searchScope(const SearchQuery(words: 'panaji')));
    expect(panaji, greaterThan(0));
    expect(await count(searchScope(const SearchQuery(words: 'panaji nowhere'))), 0);
  });

  test('a search scope survives the viewer route unchanged', () {
    final query = SearchQuery(
      words: 'goa & beach: 2024=yes',
      place: 'Panaji',
      from: DateTime.utc(2024, 3, 1),
      until: DateTime.utc(2024, 4, 1),
      types: const {SearchType.videos, SearchType.raw},
    );
    final route = Uri.parse(Routes.viewerOf('id', 3, searchScope(query)));

    expect(decodeScope(route.queryParameters['scope']), searchScope(query));
  });
}
