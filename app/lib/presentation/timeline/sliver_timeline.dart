// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/rendering.dart';
import 'package:flutter/widgets.dart';

import 'timeline_layout.dart';

class SliverTimeline extends SliverMultiBoxAdaptorWidget {
  const SliverTimeline({super.key, required this.layout, required super.delegate});

  final TimelineLayout layout;

  @override
  RenderSliverTimeline createRenderObject(BuildContext context) =>
      RenderSliverTimeline(childManager: context as SliverMultiBoxAdaptorElement, timeline: layout);

  @override
  void updateRenderObject(BuildContext context, RenderSliverTimeline renderObject) {
    renderObject.timeline = layout;
  }
}

/// The layout knows every offset from the days' counts alone, so each lookup is a binary
/// search over segments and the sliver jumps anywhere (scrubber, pinch zoom) without
/// measuring what it skips. [RenderSliverVariedExtentList] would instead sum extents from
/// the first child on each lookup, which grows with the library.
class RenderSliverTimeline extends RenderSliverFixedExtentBoxAdaptor {
  RenderSliverTimeline({required super.childManager, required TimelineLayout timeline}) : _layout = timeline;

  TimelineLayout _layout;

  // Named apart from [RenderObject.layout].
  set timeline(TimelineLayout timeline) {
    if (identical(timeline, _layout)) return;
    _layout = timeline;
    markNeedsLayout();
  }

  @override
  double? get itemExtent => null;

  @override
  ItemExtentBuilder get itemExtentBuilder => _extentOf;

  // Null past the last child, as the builder's contract asks.
  double? _extentOf(int index, SliverLayoutDimensions _) =>
      index < _layout.childCount ? _layout.segmentOfIndex(index).extentOf(index) : null;

  @override
  double indexToLayoutOffset(double itemExtent, int index) =>
      index >= _layout.childCount ? _layout.extent : _layout.segmentOfIndex(index).indexToLayoutOffset(index);

  @override
  int getMinChildIndexForScrollOffset(double scrollOffset, double itemExtent) =>
      _layout.segments.isEmpty ? 0 : _layout.segmentAtOffset(scrollOffset).minIndexForOffset(scrollOffset);

  @override
  int getMaxChildIndexForScrollOffset(double scrollOffset, double itemExtent) =>
      _layout.segments.isEmpty ? 0 : _layout.segmentAtOffset(scrollOffset).maxIndexForOffset(scrollOffset);

  @override
  double computeMaxScrollOffset(SliverConstraints constraints, double itemExtent) => _layout.extent;

  @override
  double estimateMaxScrollOffset(
    SliverConstraints constraints, {
    int? firstIndex,
    int? lastIndex,
    double? leadingScrollOffset,
    double? trailingScrollOffset,
  }) => _layout.extent;
}
