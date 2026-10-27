// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/timeline_drag_region.dart.
// Changes: one item index instead of segment and asset indices, no freezed, and the
// selection rule (DragSelection) kept beside the gesture instead of in a provider.

import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/widgets.dart';

/// Long press on a tile, then drag, to select every item between the first tile and
/// the one under the finger. Dragging near the top or bottom edge scrolls.
///
/// Tiles mark themselves with [ItemIndex]; the region finds the one under the pointer
/// by hit testing, so it works with any grid layout.
class DragSelectRegion extends StatefulWidget {
  const DragSelectRegion({
    super.key,
    required this.onStart,
    required this.onEnter,
    required this.onScroll,
    required this.child,
  });

  /// The long press landed on item [index].
  final ValueChanged<int> onStart;

  /// The drag moved onto item [index].
  final ValueChanged<int> onEnter;

  /// Called every 50 ms while the finger is near an edge, with the direction to scroll.
  final ValueChanged<AxisDirection> onScroll;
  final Widget child;

  @override
  State<DragSelectRegion> createState() => _DragSelectRegionState();
}

class _DragSelectRegionState extends State<DragSelectRegion> {
  /// The edge bands that scroll, as a fraction of the region's height.
  static const _edge = 0.10;

  int? _anchor;
  int? _under;
  Timer? _scrollTimer;

  @override
  void dispose() {
    _scrollTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return RawGestureDetector(
      gestures: {
        _EagerLongPressGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerLongPressGestureRecognizer>(
          _EagerLongPressGestureRecognizer.new,
          (recognizer) {
            recognizer.onLongPressStart = _onStart;
            recognizer.onLongPressMoveUpdate = _onMove;
            recognizer.onLongPressUp = _onEnd;
            recognizer.onLongPressCancel = _onEnd;
          },
        ),
      },
      child: widget.child,
    );
  }

  int? _indexAt(Offset global) {
    final box = context.findRenderObject() as RenderBox?;
    if (box == null) return null;
    final result = BoxHitTestResult();
    if (!box.hitTest(result, position: box.globalToLocal(global))) return null;
    for (final entry in result.path) {
      final target = entry.target;
      if (target is RenderItemIndex) return target.index;
    }
    return null;
  }

  void _onStart(LongPressStartDetails details) {
    _anchor = _indexAt(details.globalPosition);
    _under = _anchor;
    if (_anchor != null) widget.onStart(_anchor!);
  }

  void _onMove(LongPressMoveUpdateDetails details) {
    if (_anchor == null) return;
    final height = context.size?.height ?? 0;
    final y = details.localPosition.dy;
    final direction = y > height * (1 - _edge)
        ? AxisDirection.down
        : y < height * _edge
        ? AxisDirection.up
        : null;
    _scrollTimer?.cancel();
    _scrollTimer = direction == null
        ? null
        : Timer.periodic(const Duration(milliseconds: 50), (_) => widget.onScroll(direction));
    final index = _indexAt(details.globalPosition);
    if (index != null && index != _under) {
      _under = index;
      widget.onEnter(index);
    }
  }

  void _onEnd() {
    _scrollTimer?.cancel();
    _scrollTimer = null;
    _anchor = null;
    _under = null;
  }
}

/// Keeps the long press after the scrollable or a tile's tap wins the gesture arena.
class _EagerLongPressGestureRecognizer extends LongPressGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}

/// Marks a tile with its item's index for [DragSelectRegion].
class ItemIndex extends SingleChildRenderObjectWidget {
  const ItemIndex({super.key, required this.index, required super.child});

  final int index;

  @override
  RenderObject createRenderObject(BuildContext context) => RenderItemIndex(index);

  @override
  void updateRenderObject(BuildContext context, RenderItemIndex renderObject) => renderObject.index = index;
}

/// The render object of [ItemIndex], which [DragSelectRegion] finds by hit testing.
class RenderItemIndex extends RenderProxyBox {
  RenderItemIndex(this.index);

  int index;
}
