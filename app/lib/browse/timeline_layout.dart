// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/segment.model.dart,
// mobile/lib/presentation/widgets/timeline/fixed/segment.model.dart and
// mobile/lib/presentation/widgets/timeline/fixed/segment_builder.dart.
// Changes: one class without Riverpod or widgets, binary search instead of linear
// lookups, item-range queries for loading and on-screen reporting, and the grouping
// chosen from tile size instead of a setting.

import 'dart:math' as math;

/// A day of capture and how many items it holds. Dates are wall-clock, in UTC.
typedef TimelineDay = ({DateTime date, int count});

/// How finely the timeline groups items. Larger tiles get finer groups, as zooming
/// out in iOS Photos goes from days to months to one unbroken grid.
enum TimelineGrouping {
  day,
  month,
  none;

  /// The grouping for square tiles [tileExtent] wide.
  static TimelineGrouping forTile(double tileExtent) => tileExtent >= 72
      ? day
      : tileExtent >= 56
      ? month
      : none;
}

/// The header above a group. Grouped by day, a month's first day also names the month.
enum TimelineHeader { none, month, day, monthAndDay }

/// Items shown under one header: from [date] (the newest day in the group) back.
class TimelineGroup {
  const TimelineGroup(this.date, this.header, this.count);

  final DateTime date;
  final TimelineHeader header;
  final int count;
}

/// Groups [days], newest first, as [grouping] says; ungrouped, everything is one group
/// without a header.
List<TimelineGroup> groupDays(List<TimelineDay> days, TimelineGrouping grouping) {
  bool sameMonth(DateTime a, DateTime b) => a.year == b.year && a.month == b.month;
  switch (grouping) {
    case TimelineGrouping.none:
      return days.isEmpty
          ? const []
          : [TimelineGroup(days.first.date, TimelineHeader.none, days.fold(0, (sum, day) => sum + day.count))];
    case TimelineGrouping.month:
      final groups = <TimelineGroup>[];
      for (final day in days) {
        final last = groups.lastOrNull;
        if (last != null && sameMonth(last.date, day.date)) {
          groups.last = TimelineGroup(last.date, last.header, last.count + day.count);
        } else {
          groups.add(TimelineGroup(day.date, TimelineHeader.month, day.count));
        }
      }
      return groups;
    case TimelineGrouping.day:
      return [
        for (final (i, day) in days.indexed)
          TimelineGroup(
            day.date,
            i > 0 && sameMonth(days[i - 1].date, day.date) ? TimelineHeader.day : TimelineHeader.monthAndDay,
            day.count,
          ),
      ];
  }
}

/// Where everything in a grouped grid sits, computed from group sizes alone, so the
/// timeline can scroll, scrub and tell what is on screen before loading items.
///
/// The grid's children are numbered in order: each group contributes a header (of
/// zero height when it has none), then one child per row of [columns] tiles. Rows
/// within a group are [spacing] apart; groups follow each other directly.
class TimelineLayout {
  /// Lays out [groups], in display order, across [width], with headers as tall as
  /// [headerExtent] says. [leading] is space above the first group's header (for
  /// what floats over the top of the page) and [trailing] space after the last row
  /// (for what floats over its bottom): part of the layout, so scroll offsets and
  /// layout offsets stay one and the same.
  TimelineLayout(
    this.groups, {
    required double width,
    required this.columns,
    required double Function(TimelineHeader) headerExtent,
    this.spacing = 2,
    double leading = 0,
    this.trailing = 0,
  }) : assert(columns > 0),
       tileExtent = (width - spacing * (columns - 1)) / columns {
    var child = 0;
    var offset = 0.0;
    var item = 0;
    segments = [
      for (final (index, group) in groups.indexed)
        () {
          final rows = (group.count / columns).ceil();
          final gridOffset = offset + headerExtent(group.header) + (index == 0 ? leading : 0);
          final segment = TimelineSegment._(
            index: index,
            firstChild: child,
            startOffset: offset,
            gridOffset: gridOffset,
            endOffset: gridOffset + rows * tileExtent + math.max(0, rows - 1) * spacing,
            firstItem: item,
            count: group.count,
            rows: rows,
          );
          child += rows + 1;
          offset = segment.endOffset;
          item += group.count;
          return segment;
        }(),
    ];
    childCount = child;
    itemCount = item;
  }

  final List<TimelineGroup> groups;

  /// Space after the last row; see the constructor.
  final double trailing;
  final int columns;
  final double spacing;

  /// Width and height of one square tile.
  final double tileExtent;

  /// One per group, in display order.
  late final List<TimelineSegment> segments;

  /// Headers plus rows.
  late final int childCount;
  late final int itemCount;

  double get extent => segments.isEmpty ? 0 : segments.last.endOffset + trailing;

  double get _rowExtent => tileExtent + spacing;

  /// The group containing [offset]; the last group past the end.
  TimelineSegment segmentAtOffset(double offset) =>
      segments[_search(segments.length, (i) => segments[i].endOffset > offset)];

  /// The group containing grid child [index].
  TimelineSegment segmentOfChild(int index) =>
      segments[_search(segments.length, (i) => segments[i].firstChild + segments[i].rows >= index)];

  /// The group containing the item at [index] across all groups.
  TimelineSegment segmentOfItem(int index) =>
      segments[_search(segments.length, (i) => segments[i].firstItem + segments[i].count > index)];

  /// Where grid child [index] starts.
  double childOffset(int index) {
    final segment = segmentOfChild(index);
    final row = index - segment.firstChild - 1;
    return row < 0 ? segment.startOffset : segment.gridOffset + row * _rowExtent;
  }

  /// Where the row holding the item at [index] (across all groups) starts.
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

  /// The items (indices across all groups, from [first] up to but not including
  /// [end]) whose tiles intersect [top]–[bottom]. Rows are in item order, so the
  /// items of every row crossing a range are one run.
  ({int first, int end}) itemRange(double top, double bottom) {
    if (segments.isEmpty || bottom <= top) return (first: 0, end: 0);
    int? first;
    var end = 0;
    for (var i = segmentAtOffset(top).index; i < segments.length && segments[i].startOffset < bottom; i++) {
      final segment = segments[i];
      final firstRow = math.max(0, ((top - segment.gridOffset) / _rowExtent).floor());
      final endRow = math.min(segment.rows, ((bottom - segment.gridOffset) / _rowExtent).ceil());
      if (endRow <= firstRow) continue;
      first ??= segment.firstItem + firstRow * columns;
      end = segment.firstItem + math.min(segment.count, endRow * columns);
    }
    return first == null ? (first: 0, end: 0) : (first: first, end: end);
  }

  /// Where each month starts, for [days] (newest first) totalling [itemCount]: at its
  /// group's header when a group begins with it, otherwise at the row holding its
  /// first item.
  List<({DateTime month, double offset})> monthStarts(List<TimelineDay> days) {
    final starts = <({DateTime month, double offset})>[];
    var item = 0;
    for (final day in days) {
      final last = starts.lastOrNull?.month;
      if (last == null || last.year != day.date.year || last.month != day.date.month) {
        final segment = segmentOfItem(item);
        starts.add((
          month: DateTime.utc(day.date.year, day.date.month),
          offset: segment.firstItem == item ? segment.startOffset : itemOffset(item),
        ));
      }
      item += day.count;
    }
    return starts;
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

/// One group of a [TimelineLayout]: a header followed by [rows] rows of tiles.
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

  /// Position among the groups.
  final int index;

  /// The header's child index; rows follow it.
  final int firstChild;
  final double startOffset;

  /// Where the first row starts, below the header.
  final double gridOffset;
  final double endOffset;

  /// Index of this group's first item across all groups.
  final int firstItem;
  final int count;
  final int rows;
}
