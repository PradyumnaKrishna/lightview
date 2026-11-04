// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/timeline_pinch_zoom.dart. Changed: the column
// count follows the scale from the gesture's start, within a range the caller gives, and
// the caller learns the focal point, so it can keep the item under the fingers in place.
import 'package:flutter/gestures.dart';
import 'package:flutter/widgets.dart';

class TimelinePinchZoom extends StatefulWidget {
  const TimelinePinchZoom({
    super.key,
    required this.columns,
    required this.minColumns,
    required this.maxColumns,
    required this.onColumns,
    required this.onPinching,
    required this.child,
  });

  final int columns;
  final int minColumns;
  final int maxColumns;

  final void Function(int columns, Offset focalPoint) onColumns;

  /// Lets the caller stop the view scrolling under a pinch.
  final void Function(bool pinching) onPinching;

  final Widget child;

  @override
  State<TimelinePinchZoom> createState() => _TimelinePinchZoomState();
}

class _TimelinePinchZoomState extends State<TimelinePinchZoom> {
  static const hysteresis = 0.15;

  int _startColumns = 0;

  @override
  Widget build(BuildContext context) => RawGestureDetector(
    gestures: {
      _EagerScaleGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerScaleGestureRecognizer>(
        _EagerScaleGestureRecognizer.new,
        (scale) {
          // The recognizer restarts whenever a finger comes or goes, so each start sees
          // the fingers now down.
          scale.onStart = (details) {
            _startColumns = widget.columns;
            widget.onPinching(details.pointerCount >= 2);
          };
          scale.onEnd = (_) => widget.onPinching(false);
          scale.onUpdate = (details) {
            if (details.pointerCount < 2) return;
            final wanted = _startColumns / details.scale;
            // Past the halfway point by a margin, so fingers resting near it do not flip
            // between two counts.
            if ((wanted - widget.columns).abs() < 0.5 + hysteresis) return;
            final next = wanted.round().clamp(widget.minColumns, widget.maxColumns);
            if (next != widget.columns) widget.onColumns(next, details.localFocalPoint);
          };
        },
      ),
    },
    child: widget.child,
  );
}

/// Takes part in the gesture even when the scroll view wins it, so a second finger can
/// still turn a scroll into a pinch.
class _EagerScaleGestureRecognizer extends ScaleGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
