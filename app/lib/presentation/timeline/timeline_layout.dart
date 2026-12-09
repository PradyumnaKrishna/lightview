// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/library_index.dart';
import '../../domain/models/library_day.dart';
import '../../ui/tokens.dart';

enum Grouping { days, months, none }

/// [label] heads a section of an undated list (a search's "Nearby").
enum HeaderKind { none, day, month, monthAndDay, label }

/// Children are numbered across the timeline: a segment's header is child [firstIndex]
/// (zero high when it has none) and its rows follow, up to [lastIndex]. Items are numbered
/// across the timeline too, newest first; this segment holds [itemCount] from [firstItem].
class Segment {
  Segment({
    required this.firstIndex,
    required this.startOffset,
    required this.header,
    required this.headerExtent,
    required this.firstItem,
    required this.itemCount,
    required this.firstDay,
    required this.columns,
    required this.rowExtent,
    this.label,
  }) : rows = (itemCount / columns).ceil();

  final int firstIndex;
  final double startOffset;
  final HeaderKind header;
  final double headerExtent;
  final int firstItem;
  final int itemCount;

  final int firstDay;
  final int columns;

  final double rowExtent;
  final int rows;

  final String? label;

  int get lastIndex => firstIndex + rows;
  double get gridOffset => startOffset + headerExtent;
  double get endOffset => gridOffset + rows * rowExtent;

  double extentOf(int index) => index == firstIndex ? headerExtent : rowExtent;

  double indexToLayoutOffset(int index) =>
      index <= firstIndex ? startOffset : gridOffset + (index - firstIndex - 1) * rowExtent;

  int minIndexForOffset(double offset) {
    final inGrid = offset - gridOffset;
    if (!inGrid.isFinite || inGrid < 0) return firstIndex;
    return min(lastIndex, firstIndex + 1 + (inGrid / rowExtent).floor());
  }

  int maxIndexForOffset(double offset) {
    final inGrid = offset - gridOffset;
    if (!inGrid.isFinite || inGrid <= 0) return firstIndex;
    return min(lastIndex, firstIndex + (inGrid / rowExtent).ceil());
  }

  (int first, int count) rowItems(int index) {
    final start = (index - firstIndex - 1) * columns;
    return (firstItem + start, min(columns, itemCount - start));
  }
}

/// Where everything in the timeline goes, from the days' item counts alone, before any
/// item loads: the scroll extent and every child's offset are known at once, and a child's
/// height never changes when its items arrive.
class TimelineLayout {
  TimelineLayout(
    this.index, {
    required this.columns,
    required this.width,
    required this.groupByDate,
    this.textScale = 1,
    this.labels = const {},
  }) : tileExtent = (width - (columns - 1) * Space.gap) / columns {
    grouping = groupingFor(tileExtent, groupByDate: groupByDate);
    segments = _segments();
  }

  final LibraryIndex index;
  final int columns;
  final double width;
  final bool groupByDate;

  final double textScale;

  /// Without grouping by date, the days that begin a labelled section, and their labels.
  final Map<DateTime, String> labels;

  /// In logical pixels.
  final double tileExtent;
  late final Grouping grouping;
  late final List<Segment> segments;

  List<LibraryDay> get days => index.days;
  List<DayChunk> get chunks => index.chunks;
  List<int> get chunkOfDay => index.chunkOfDay;

  static const double monthHeaderHeight = 56;
  static const double dayHeaderHeight = 36;

  static Grouping groupingFor(double tileExtent, {required bool groupByDate}) => switch (tileExtent) {
    _ when !groupByDate => Grouping.none,
    >= 72 => Grouping.days,
    >= 56 => Grouping.months,
    _ => Grouping.none,
  };

  int get itemCount => index.itemCount;
  int get childCount => segments.isEmpty ? 0 : segments.last.lastIndex + 1;
  double get extent => segments.isEmpty ? 0 : segments.last.endOffset;

  Segment segmentOfIndex(int index) => segments[_lastWhere((s) => s.firstIndex <= index)];

  /// The last segment when [offset] is past the end.
  Segment segmentAtOffset(double offset) => segments[_lastWhere((s) => s.startOffset <= offset)];

  (double offset, double extent) rowOfItem(int number) {
    final segment = segments[_lastWhere((s) => s.firstItem <= number)];
    final row = segment.firstIndex + 1 + (number - segment.firstItem) ~/ columns;
    return (segment.indexToLayoutOffset(row), segment.rowExtent);
  }

  /// The item at ([dx], [offset]) in scroll coordinates: the tile there, or for a header
  /// the first item below it; and how far down its row [offset] is, in rows (below 0 over
  /// the header above it, so keeping that value keeps the header where it was too).
  (int item, double inRow) itemAt(double dx, double offset) {
    final segment = segmentAtOffset(offset);
    final index = segment.minIndexForOffset(offset);
    final row = index == segment.firstIndex ? segment.firstIndex + 1 : index;
    final (first, count) = segment.rowItems(row);
    final column = index == segment.firstIndex ? 0 : (dx / segment.rowExtent).floor().clamp(0, count - 1);
    return (first + column, (offset - segment.indexToLayoutOffset(row)) / segment.rowExtent);
  }

  (int day, int index) locate(int number) => index.locate(number);

  int _lastWhere(bool Function(Segment) test) {
    var low = 0;
    var high = segments.length - 1;
    while (low < high) {
      final mid = (low + high + 1) ~/ 2;
      if (test(segments[mid])) {
        low = mid;
      } else {
        high = mid - 1;
      }
    }
    return low;
  }

  double _headerExtent(HeaderKind kind) =>
      textScale *
      switch (kind) {
        HeaderKind.none => 0,
        HeaderKind.day || HeaderKind.label => dayHeaderHeight,
        HeaderKind.month => monthHeaderHeight,
        HeaderKind.monthAndDay => monthHeaderHeight + dayHeaderHeight,
      };

  List<Segment> _segments() {
    final segments = <Segment>[];
    void add(HeaderKind header, int firstDay, int untilDay, {String? label}) {
      final previous = segments.isEmpty ? null : segments.last;
      segments.add(
        Segment(
          firstIndex: previous == null ? 0 : previous.lastIndex + 1,
          startOffset: previous?.endOffset ?? 0,
          header: header,
          headerExtent: _headerExtent(header),
          firstItem: index.startOf(firstDay),
          itemCount: index.startOf(untilDay) - index.startOf(firstDay),
          firstDay: firstDay,
          columns: columns,
          rowExtent: tileExtent + Space.gap,
          label: label,
        ),
      );
    }

    if (days.isEmpty) return segments;
    if (grouping == Grouping.none) {
      var start = 0;
      String? label = labels[days.first.day];
      for (var i = 1; i <= days.length; i++) {
        final next = i < days.length ? labels[days[i].day] : null;
        if (i == days.length || next != null) {
          add(label == null ? HeaderKind.none : HeaderKind.label, start, i, label: label);
          start = i;
          label = next;
        }
      }
      return segments;
    }
    var monthStart = 0;
    for (var i = 0; i < days.length; i++) {
      final newMonth = i == 0 || !LibraryIndex.sameMonth(days[i - 1].day, days[i].day);
      if (newMonth) monthStart = i;
      if (grouping == Grouping.days) {
        add(newMonth ? HeaderKind.monthAndDay : HeaderKind.day, i, i + 1);
      } else if (i == days.length - 1 || !LibraryIndex.sameMonth(days[i + 1].day, days[i].day)) {
        add(HeaderKind.month, monthStart, i + 1);
      }
    }
    return segments;
  }
}
