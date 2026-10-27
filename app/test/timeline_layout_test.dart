// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/timeline_layout.dart';

void main() {
  // Months of 5, 1 and 7 items in 3 columns: 2, 1 and 3 rows of 100 px tiles.
  final layout = TimelineLayout([5, 1, 7], width: 302, columns: 3, headerExtent: 40, spacing: 1);

  test('items on screen are those whose tiles cross the range, across months', () {
    // The first month spans 0–241 (header, rows at 40 and 141); the second starts
    // at 241 with its row at 281. A range from the first month's second row into the
    // second month's row covers items 3–4 and 5.
    expect(layout.itemsBetween(150, 300), [3, 4, 5]);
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
    final offset = layout.itemOffset(9); // the second row of the third month
    expect(layout.itemsBetween(offset, offset + 1), [9, 10, 11]);
  });
}
