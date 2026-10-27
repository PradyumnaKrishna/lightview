// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/segment.model.dart,
// mobile/lib/presentation/widgets/timeline/fixed/segment.model.dart and
// mobile/lib/presentation/widgets/timeline/fixed/segment_builder.dart.
// Changes: one class without Riverpod or widgets, binary search instead of linear
// lookups, and item-range queries for loading and on-screen reporting.

import 'dart:math' as math;

/// Where everything in a month-grouped grid sits, computed from month sizes alone,
/// so the timeline can scroll, scrub and tell what is on screen before loading items.
///
/// The grid's children are numbered in order: each month contributes a header, then
/// one child per row of [columns] tiles. Rows within a month are [spacing] apart;
/// months follow each other directly.
class TimelineLayout {
  /// Lays out months with [counts] items each, in display order, across [width].
  TimelineLayout(
    List<int> counts, {
    required double width,
    required this.columns,
    this.headerExtent = 44,
    this.spacing = 2,
  }) : assert(columns > 0),
       tileExtent = (width - spacing * (columns - 1)) / columns {
    var child = 0;
    var offset = 0.0;
    var item = 0;
    segments = [
      for (final (index, count) in counts.indexed)
        () {
          final rows = (count / columns).ceil();
          final segment = TimelineSegment._(
            index: index,
            firstChild: child,
            startOffset: offset,
            gridOffset: offset + headerExtent,
            endOffset: offset + headerExtent + rows * tileExtent + math.max(0, rows - 1) * spacing,
            firstItem: item,
            count: count,
            rows: rows,
          );
          child += rows + 1;
          offset = segment.endOffset;
          item += count;
          return segment;
        }(),
    ];
    childCount = child;
    itemCount = item;
  }

  final int columns;
  final double headerExtent;
  final double spacing;

  /// Width and height of one square tile.
  final double tileExtent;

  /// One per month, in display order.
  late final List<TimelineSegment> segments;

  /// Headers plus rows.
  late final int childCount;
  late final int itemCount;

  double get extent => segments.isEmpty ? 0 : segments.last.endOffset;

  double get _rowExtent => tileExtent + spacing;

  /// The month containing [offset]; the last month past the end.
  TimelineSegment segmentAtOffset(double offset) =>
      segments[_search(segments.length, (i) => segments[i].endOffset > offset)];

  /// The month containing grid child [index].
  TimelineSegment segmentOfChild(int index) =>
      segments[_search(segments.length, (i) => segments[i].firstChild + segments[i].rows >= index)];

  /// The month containing the item at [index] across all months.
  TimelineSegment segmentOfItem(int index) =>
      segments[_search(segments.length, (i) => segments[i].firstItem + segments[i].count > index)];

  /// Where grid child [index] starts.
  double childOffset(int index) {
    final segment = segmentOfChild(index);
    final row = index - segment.firstChild - 1;
    return row < 0 ? segment.startOffset : segment.gridOffset + row * _rowExtent;
  }

  /// Where the row holding the item at [index] (across all months) starts.
  double itemOffset(int index) {
    final segment = segmentOfItem(index);
    return segment.gridOffset + (index - segment.firstItem) ~/ columns * _rowExtent;
  }

  /// The first child that reaches [offset] or below it.
  int firstChildAt(double offset) {
    final segment = segmentAtOffset(offset);
    final inGrid = offset - segment.gridOffset;
    if (inGrid < 0) return segment.firstChild;
    return segment.firstChild + 1 + math.min(segment.rows - 1, (inGrid / _rowExtent).floor());
  }

  /// The last child that starts above [offset].
  int lastChildAt(double offset) {
    final segment = segmentAtOffset(offset);
    final inGrid = offset - segment.gridOffset;
    if (inGrid <= 0) return segment.firstChild;
    return segment.firstChild + math.min(segment.rows, (inGrid / _rowExtent).ceil());
  }

  /// Indices (across all months) of the items whose tiles intersect [top]–[bottom].
  Iterable<int> itemsBetween(double top, double bottom) sync* {
    if (segments.isEmpty || bottom <= top) return;
    for (var i = segmentAtOffset(top).index; i < segments.length && segments[i].startOffset < bottom; i++) {
      final segment = segments[i];
      final grid = segment.gridOffset;
      final firstRow = math.max(0, ((top - grid) / _rowExtent).floor());
      final endRow = math.min(segment.rows, ((bottom - grid) / _rowExtent).ceil());
      final first = firstRow * columns;
      final end = math.min(segment.count, endRow * columns);
      for (var item = first; item < end; item++) {
        yield segment.firstItem + item;
      }
    }
  }

  /// The smallest index below [length] for which [isAtOrAfter] holds (it must be
  /// monotonic), or the last index when none does.
  static int _search(int length, bool Function(int) isAtOrAfter) {
    var low = 0;
    var high = length - 1;
    while (low < high) {
      final middle = (low + high) >> 1;
      if (isAtOrAfter(middle)) {
        high = middle;
      } else {
        low = middle + 1;
      }
    }
    return low;
  }
}

/// One month of a [TimelineLayout]: a header followed by [rows] rows of tiles.
class TimelineSegment {
  const TimelineSegment._({
    required this.index,
    required this.firstChild,
    required this.startOffset,
    required this.gridOffset,
    required this.endOffset,
    required this.firstItem,
    required this.count,
    required this.rows,
  });

  /// Position among the months.
  final int index;

  /// The header's child index; rows follow it.
  final int firstChild;
  final double startOffset;

  /// Where the first row starts, below the header.
  final double gridOffset;
  final double endOffset;

  /// Index of this month's first item across all months.
  final int firstItem;
  final int count;
  final int rows;
}
