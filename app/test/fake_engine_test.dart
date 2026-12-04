// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/routing/routes.dart';

void main() {
  test('the generated library is the same every time', () async {
    final days = await FakeEngine().days(timelineScope);
    expect((await FakeEngine().days(timelineScope)).map((d) => d.count), days.map((d) => d.count));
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
