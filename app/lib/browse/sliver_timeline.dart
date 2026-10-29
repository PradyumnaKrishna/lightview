// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/sliver_segmented_list.dart.
// Changes: reads offsets from a TimelineLayout instead of a segment list.

import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/widgets.dart';

import 'timeline_layout.dart';

/// A sliver whose children (group headers and rows of tiles) sit at the offsets
/// [layout] precomputes, so a whole library is one sliver that lays out only the
/// children near the viewport, and jumps anywhere without measuring what it skips.
///
/// Each child must be exactly as tall as the layout says: a header from its
/// segment's start to its grid, a row [TimelineLayout.tileExtent].
class SliverTimeline extends SliverMultiBoxAdaptorWidget {
  const SliverTimeline({super.key, required this.layout, required super.delegate});

  final TimelineLayout layout;

  @override
  RenderSliverTimeline createRenderObject(BuildContext context) =>
      RenderSliverTimeline(childManager: context as SliverMultiBoxAdaptorElement, layout: layout);

  @override
  void updateRenderObject(BuildContext context, RenderSliverTimeline renderObject) {
    renderObject.timelineLayout = layout;
  }
}

/// [RenderSliverFixedExtentBoxAdaptor], modified to take child offsets from a
/// [TimelineLayout].
class RenderSliverTimeline extends RenderSliverMultiBoxAdaptor {
  RenderSliverTimeline({required super.childManager, required this._layout});

  TimelineLayout _layout;

  set timelineLayout(TimelineLayout value) {
    if (identical(_layout, value)) return;
    _layout = value;
    markNeedsLayout();
  }

  double _offsetOf(int index) => _layout.childCount == 0 ? 0 : _layout.childOffset(index);

  double get _maxScrollOffset => _layout.extent;

  @override
  void performLayout() {
    childManager.didStartLayout();
    // Assume initially that we have enough children to fill the viewport/cache area.
    childManager.setDidUnderflow(false);

    final scrollOffset = constraints.scrollOffset + constraints.cacheOrigin;
    assert(scrollOffset >= 0.0);
    final remainingExtent = constraints.remainingCacheExtent;
    assert(remainingExtent >= 0.0);
    final targetScrollOffset = scrollOffset + remainingExtent;

    if (_layout.childCount == 0) {
      collectGarbage(childCount, 0);
      geometry = SliverGeometry.zero;
      childManager.didFinishLayout();
      return;
    }

    // The first and last children that should be visible or in the cache area.
    final firstRequiredChildIndex = _layout.firstChildAt(scrollOffset);
    final lastRequiredChildIndex = targetScrollOffset.isFinite ? _layout.lastChildAt(targetScrollOffset) : null;

    // Remove children that are no longer visible or within the cache area.
    if (firstChild == null) {
      collectGarbage(0, 0);
    } else {
      final leading = calculateLeadingGarbage(firstIndex: firstRequiredChildIndex);
      final trailing = lastRequiredChildIndex == null ? 0 : calculateTrailingGarbage(lastIndex: lastRequiredChildIndex);
      collectGarbage(leading, trailing);
    }

    // With no children laid out (the initial layout, or after a jump), add the first
    // child needed at the current scroll offset.
    if (firstChild == null) {
      if (!addInitialChild(index: firstRequiredChildIndex, layoutOffset: _offsetOf(firstRequiredChildIndex))) {
        // There are either no children, or we are past the end of all our children.
        final max = firstRequiredChildIndex <= 0 ? 0.0 : _maxScrollOffset;
        geometry = SliverGeometry(scrollExtent: max, maxPaintExtent: max);
        childManager.didFinishLayout();
        return;
      }
    }

    // Lay out children that scrolled into view above the current first child.
    RenderBox? highestLaidOutChild;
    final childConstraints = constraints.asBoxConstraints();
    for (var index = indexOf(firstChild!) - 1; index >= firstRequiredChildIndex; --index) {
      final child = insertAndLayoutLeadingChild(childConstraints);
      if (child == null) {
        // A missing child means the offsets are inconsistent; correct and relayout.
        geometry = SliverGeometry(scrollOffsetCorrection: _offsetOf(index));
        return;
      }
      final parentData = child.parentData! as SliverMultiBoxAdaptorParentData;
      parentData.layoutOffset = _offsetOf(index);
      assert(parentData.index == index);
      highestLaidOutChild ??= child;
    }

    // No leading children were added: the existing first child is the first needed.
    if (highestLaidOutChild == null) {
      firstChild!.layout(childConstraints);
      (firstChild!.parentData! as SliverMultiBoxAdaptorParentData).layoutOffset = _offsetOf(firstRequiredChildIndex);
      highestLaidOutChild = firstChild;
    }

    // Lay out the following children up to the last needed, or until they run out.
    var mostRecentlyLaidOutChild = highestLaidOutChild!;
    var calculatedMaxScrollOffset = double.infinity;
    for (
      var index = indexOf(mostRecentlyLaidOutChild) + 1;
      lastRequiredChildIndex == null || index <= lastRequiredChildIndex;
      ++index
    ) {
      var child = childAfter(mostRecentlyLaidOutChild);
      if (child == null || indexOf(child) != index) {
        child = insertAndLayoutChild(childConstraints, after: mostRecentlyLaidOutChild);
        if (child == null) {
          calculatedMaxScrollOffset = index < _layout.childCount ? _offsetOf(index) : _maxScrollOffset;
          break;
        }
      } else {
        child.layout(childConstraints);
      }
      mostRecentlyLaidOutChild = child;
      final parentData = child.parentData! as SliverMultiBoxAdaptorParentData;
      assert(parentData.index == index);
      parentData.layoutOffset = _offsetOf(index);
    }

    final lastLaidOutChildIndex = indexOf(lastChild!);
    final leadingScrollOffset = _offsetOf(firstRequiredChildIndex);
    final trailingScrollOffset = lastLaidOutChildIndex + 1 < _layout.childCount
        ? _offsetOf(lastLaidOutChildIndex + 1)
        : _maxScrollOffset;

    assert(
      firstRequiredChildIndex == 0 ||
          (childScrollOffset(firstChild!) ?? -1.0) - scrollOffset <= precisionErrorTolerance,
    );
    assert(debugAssertChildListIsNonEmptyAndContiguous());
    assert(indexOf(firstChild!) == firstRequiredChildIndex);
    assert(lastRequiredChildIndex == null || lastLaidOutChildIndex <= lastRequiredChildIndex);

    calculatedMaxScrollOffset = math.min(calculatedMaxScrollOffset, _maxScrollOffset);
    final paintExtent = calculatePaintOffset(constraints, from: leadingScrollOffset, to: trailingScrollOffset);
    final cacheExtent = calculateCacheOffset(constraints, from: leadingScrollOffset, to: trailingScrollOffset);
    final targetEndScrollOffsetForPaint = constraints.scrollOffset + constraints.remainingPaintExtent;
    final targetLastIndexForPaint = targetEndScrollOffsetForPaint.isFinite
        ? _layout.lastChildAt(targetEndScrollOffsetForPaint)
        : null;

    geometry = SliverGeometry(
      scrollExtent: calculatedMaxScrollOffset,
      paintExtent: paintExtent,
      maxPaintExtent: math.max(paintExtent, calculatedMaxScrollOffset),
      // Content is clipped when the last child needed for painting is laid out, or
      // when the first child is partly scrolled off.
      hasVisualOverflow:
          (targetLastIndexForPaint != null && lastLaidOutChildIndex >= targetLastIndexForPaint) ||
          constraints.scrollOffset > 0.0,
      cacheExtent: cacheExtent,
    );

    // Layout may have started while scrolled to the end, exposing no new child.
    if (calculatedMaxScrollOffset == trailingScrollOffset) childManager.setDidUnderflow(true);
    childManager.didFinishLayout();
  }
}
