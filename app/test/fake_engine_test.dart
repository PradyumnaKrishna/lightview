// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';

void main() {
  int total(List<({DateTime day, int count})> days) => days.fold(0, (sum, d) => sum + d.count);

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
      for (final scope in [timelineScope, favoritesScope, archivedScope, albumScope('Family')])
        ...await engine.itemsBetween(scope, DateTime.utc(2000), DateTime.utc(2100)),
    ];

    expect(hidden, isNotEmpty);
    expect(elsewhere.where(hidden.contains), isEmpty);
  });
}
