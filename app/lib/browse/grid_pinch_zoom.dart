// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/timeline_pinch_zoom.dart.
// Changes: the column range and current count come from the caller instead of a
// stored setting, and the count follows the pinch's scale continuously.

import 'package:flutter/gestures.dart';
import 'package:flutter/widgets.dart';

/// Pinch out over [child] for fewer, larger tiles; pinch in for more. While two
/// fingers are down, [controller]'s list holds still, so a pinch does not also scroll.
class GridPinchZoom extends StatefulWidget {
  const GridPinchZoom({
    super.key,
    required this.columns,
    required this.minColumns,
    required this.maxColumns,
    required this.onColumnsChanged,
    this.controller,
    required this.child,
  });

  /// The grid's scroll controller, held still during a pinch.
  final ScrollController? controller;

  final int columns;
  final int minColumns;
  final int maxColumns;

  /// Called during the pinch whenever the column count it implies changes.
  final ValueChanged<int> onColumnsChanged;
  final Widget child;

  @override
  State<GridPinchZoom> createState() => _GridPinchZoomState();
}

class _GridPinchZoomState extends State<GridPinchZoom> {
  int _startColumns = 0;
  final _pointers = <int>{};

  /// The list held still while two fingers are down; released when they all lift.
  ScrollHoldController? _hold;

  @override
  void dispose() {
    _hold?.cancel();
    super.dispose();
  }

  void _onPointerDown(PointerDownEvent event) {
    _pointers.add(event.pointer);
    final controller = widget.controller;
    if (_pointers.length == 2 && _hold == null && controller != null && controller.hasClients) {
      _hold = controller.position.hold(() => _hold = null);
    }
  }

  void _onPointerUp(PointerEvent event) {
    _pointers.remove(event.pointer);
    if (_pointers.isEmpty) _hold?.cancel();
  }

  @override
  Widget build(BuildContext context) {
    return Listener(
      onPointerDown: _onPointerDown,
      onPointerUp: _onPointerUp,
      onPointerCancel: _onPointerUp,
      child: RawGestureDetector(
        gestures: {
          _EagerScaleGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerScaleGestureRecognizer>(
            _EagerScaleGestureRecognizer.new,
            (recognizer) {
              recognizer.onStart = (_) => _startColumns = widget.columns;
              recognizer.onUpdate = (details) {
                if (details.pointerCount < 2 || _startColumns == 0) return;
                final columns = (_startColumns / details.scale).round().clamp(widget.minColumns, widget.maxColumns);
                if (columns != widget.columns) widget.onColumnsChanged(columns);
              };
            },
          ),
        },
        child: widget.child,
      ),
    );
  }
}

/// Keeps tracking a pinch after the scrollable underneath wins the gesture arena, so
/// the list still scrolls with one finger and zooms with two.
class _EagerScaleGestureRecognizer extends ScaleGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
