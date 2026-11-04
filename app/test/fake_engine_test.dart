// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';

void main() {
  test('the generated library is the user\'s size, spans about ten years, and is the same every time', () async {
    final days = await FakeEngine().days();

    expect(days.fold<int>(0, (sum, d) => sum + d.count), 15600);
    expect(days.first.day.difference(days.last.day).inDays, inInclusiveRange(9 * 365, 11 * 365));
    expect((await FakeEngine().days()).map((d) => d.count), days.map((d) => d.count));
  });

  test('items between two days include the first day and exclude the last, newest first', () async {
    final engine = FakeEngine();
    final days = await engine.days();

    // Days 1 to 3 (newest first), up to but not including day 0.
    final items = await engine.itemsBetween(days[3].day, days[0].day);

    expect(items.length, days[1].count + days[2].count + days[3].count);
    for (var i = 1; i < items.length; i++) {
      expect(items[i - 1].capturedAt.isBefore(items[i].capturedAt), isFalse);
    }
  });
}
