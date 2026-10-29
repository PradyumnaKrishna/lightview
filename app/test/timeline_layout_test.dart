// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_layout.dart';

void main() {
  // Groups of 5, 1 and 7 items in 3 columns: 2, 1 and 3 rows of 100 px tiles.
  final date = DateTime.utc(2026);
  final layout = TimelineLayout(
    [
      for (final count in [5, 1, 7]) TimelineGroup(date, TimelineHeader.month, count),
    ],
    width: 302,
    columns: 3,
    headerExtent: (_) => 40,
    spacing: 1,
  );

  test('items on screen are those whose tiles cross the range, across groups', () {
    // The first group spans 0–241 (header, rows at 40 and 141); the second starts
    // at 241 with its row at 281. A range from the first group's second row into the
    // second group's row covers items 3–4 and 5.
    expect(layout.itemRange(150, 300), (first: 3, end: 6));
  });

  test('the child laid out at any offset covers that offset', () {
    for (var offset = 0.0; offset < layout.extent; offset += 7) {
      final first = layout.firstChildAt(offset);
      final next = first + 1 < layout.childCount ? layout.childOffset(first + 1) : layout.extent;
      expect(layout.childOffset(first), lessThanOrEqualTo(offset), reason: 'at $offset');
      expect(next, greaterThan(offset), reason: 'at $offset');
    }
  });

  test('an item scrolls to the row that shows it', () {
    final offset = layout.itemOffset(9); // the second row of the third group
    expect(layout.itemRange(offset, offset + 1), (first: 9, end: 12));
  });

  test('grouped by day, only the first day of each month names the month', () {
    final days = [
      (date: DateTime.utc(2026, 3, 9), count: 2),
      (date: DateTime.utc(2026, 3, 2), count: 4),
      (date: DateTime.utc(2026, 2, 27), count: 1),
    ];
    expect(
      [for (final g in groupDays(days, TimelineGrouping.day)) g.header],
      [TimelineHeader.monthAndDay, TimelineHeader.day, TimelineHeader.monthAndDay],
    );
  });

  test('ungrouped, a month starting mid-row starts at the row holding its first item', () {
    final days = [(date: DateTime.utc(2026, 3, 9), count: 4), (date: DateTime.utc(2026, 2, 27), count: 3)];
    final grid = TimelineLayout(
      groupDays(days, TimelineGrouping.none),
      width: 302,
      columns: 3,
      headerExtent: (header) => header == TimelineHeader.none ? 0 : 40,
      spacing: 1,
    );
    expect(grid.monthStarts(days), [
      (month: DateTime.utc(2026, 3), offset: 0.0),
      (month: DateTime.utc(2026, 2), offset: 101.0), // item 4 is in the second row
    ]);
  });
}
