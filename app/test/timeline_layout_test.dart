// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/library_index.dart';
import 'package:light_view/presentation/timeline/timeline_layout.dart';

void main() {
  final days = [
    (day: DateTime.utc(2026, 10, 31), count: 5, signature: 0),
    (day: DateTime.utc(2026, 10, 30), count: 2, signature: 0),
    (day: DateTime.utc(2026, 9, 12), count: 3, signature: 0),
  ];

  List<String> shape(TimelineLayout layout) => [
    for (final s in layout.segments) '${s.header.name} ${s.firstItem}+${s.itemCount}',
  ];

  test('large tiles get a header per day, with the month above its first day', () {
    final layout = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);

    expect(shape(layout), ['monthAndDay 0+5', 'day 5+2', 'monthAndDay 7+3']);
  });

  test('smaller tiles group by month, then not at all', () {
    expect(shape(TimelineLayout(LibraryIndex(days), columns: 6, width: 400, groupByDate: true)), [
      'month 0+7',
      'month 7+3',
    ]);
    expect(shape(TimelineLayout(LibraryIndex(days), columns: 9, width: 400, groupByDate: true)), ['none 0+10']);
    expect(shape(TimelineLayout(LibraryIndex(days), columns: 2, width: 400, groupByDate: false)), ['none 0+10']);
  });

  test('every child is found at its own offset, and its offset from its index', () {
    final layout = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);

    for (var index = 0; index < layout.childCount; index++) {
      final offset = layout.segmentOfIndex(index).indexToLayoutOffset(index);
      expect(layout.segmentAtOffset(offset).minIndexForOffset(offset), index, reason: 'child $index');
    }
    expect(layout.extent, layout.segments.last.endOffset);
  });

  test('items load by calendar month, so a new day moves no other month', () {
    final layout = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);

    expect(layout.chunks, [
      (from: DateTime.utc(2026, 10), until: DateTime.utc(2026, 11)),
      (from: DateTime.utc(2026, 9), until: DateTime.utc(2026, 10)),
    ]);
    expect(layout.chunkOfDay, [0, 0, 1]);
  });

  test('headers grow with the text size', () {
    final normal = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);
    final large = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true, textScale: 2);

    expect(large.segments.first.headerExtent, greaterThan(normal.segments.first.headerExtent));
  });

  test('the item at a point is found again in another column count', () {
    final narrow = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);
    final (row, extent) = narrow.rowOfItem(6);
    final (item, inRow) = narrow.itemAt(150, row + extent / 2);

    expect((item, inRow), (6, 0.5));
    final wide = TimelineLayout(LibraryIndex(days), columns: 2, width: 400, groupByDate: true);
    expect(wide.itemAt(250, wide.rowOfItem(6).$1).$1, 6, reason: 'its row in two columns, right-hand tile');
  });

  test('a point over a header keeps its place above the first row', () {
    final layout = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);
    final header = layout.segments[1];

    final (item, inRow) = layout.itemAt(300, header.startOffset);

    expect(item, header.firstItem);
    expect(inRow, -header.headerExtent / header.rowExtent);
  });

  test('an item number is found in its day', () {
    final layout = TimelineLayout(LibraryIndex(days), columns: 4, width: 400, groupByDate: true);

    expect([0, 4, 5, 6, 7, 9].map(layout.locate).toList(), [(0, 0), (0, 4), (1, 0), (1, 1), (2, 0), (2, 2)]);
  });
}
