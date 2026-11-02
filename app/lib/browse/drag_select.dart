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
    this.topInset = 0,
    this.bottomInset = 0,
    required this.child,
  });

  /// The long press landed on item [index].
  final ValueChanged<int> onStart;

  /// The drag moved onto item [index].
  final ValueChanged<int> onEnter;

  /// Called about every frame while the finger is near an edge, with how far to
  /// scroll: negative up, positive down, faster the nearer the edge.
  final ValueChanged<double> onScroll;

  /// What floats over the top and bottom of the region (status bar, top row,
  /// navigation or selection actions): the scrolling bands lie just inside them.
  final double topInset;
  final double bottomInset;
  final Widget child;

  @override
  State<DragSelectRegion> createState() => _DragSelectRegionState();
}

class _DragSelectRegionState extends State<DragSelectRegion> {
  /// How tall the bands that scroll are.
  static const _band = 96.0;

  /// Scroll per frame at a band's outer edge, and at its inner edge.
  static const _fastest = 30.0;
  static const _slowest = 3.0;

  int? _anchor;
  int? _under;
  Timer? _scrollTimer;

  /// Fingers down: a long press made with two is the start of a pinch, not a selection.
  final _pointers = <int>{};

  @override
  void dispose() {
    _scrollTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Listener(
      onPointerDown: (event) => _pointers.add(event.pointer),
      onPointerUp: (event) => _pointers.remove(event.pointer),
      onPointerCancel: (event) => _pointers.remove(event.pointer),
      child: RawGestureDetector(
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
      ),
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
    if (_pointers.length > 1) return;
    _anchor = _indexAt(details.globalPosition);
    _under = _anchor;
    if (_anchor != null) widget.onStart(_anchor!);
  }

  void _onMove(LongPressMoveUpdateDetails details) {
    if (_anchor == null) return;
    final height = context.size?.height ?? 0;
    final y = details.localPosition.dy;
    // How deep into a band the finger is, 0 to 1: negative for the top one.
    final top = widget.topInset + _band;
    final bottom = height - widget.bottomInset - _band;
    final depth = y < top
        ? -((top - y) / _band).clamp(0.0, 1.0)
        : y > bottom
        ? ((y - bottom) / _band).clamp(0.0, 1.0)
        : 0.0;
    _scrollTimer?.cancel();
    _scrollTimer = depth == 0
        ? null
        : Timer.periodic(const Duration(milliseconds: 16), (_) {
            final speed = _slowest + (_fastest - _slowest) * depth.abs();
            widget.onScroll(depth.sign * speed);
          });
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
