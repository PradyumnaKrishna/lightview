// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/timeline_pinch_zoom.dart.
// Changes: the column range and current count come from the caller instead of a
// stored setting, and the count follows the pinch's scale continuously.

import 'package:flutter/gestures.dart';
import 'package:flutter/widgets.dart';

/// Pinch out over [child] for fewer, larger tiles; pinch in for more.
class GridPinchZoom extends StatefulWidget {
  const GridPinchZoom({
    super.key,
    required this.columns,
    required this.minColumns,
    required this.maxColumns,
    required this.onColumnsChanged,
    required this.child,
  });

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

  @override
  Widget build(BuildContext context) {
    return RawGestureDetector(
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
    );
  }
}

/// Keeps tracking a pinch after the scrollable underneath wins the gesture arena, so
/// the list still scrolls with one finger and zooms with two.
class _EagerScaleGestureRecognizer extends ScaleGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
