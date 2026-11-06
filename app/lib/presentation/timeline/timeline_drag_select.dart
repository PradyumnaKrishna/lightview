// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/timeline_drag_region.dart. Changed: it reports
// points, which the timeline's layout turns into items (no hit-test proxies), and it
// auto-scrolls every frame at a speed that grows with the finger's depth into the edge
// band, as the spec asks, instead of on a 50 ms timer.
import 'package:flutter/gestures.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/widgets.dart';

/// One finger only: a second one makes it a pinch. Down before the press, it stops the
/// press starting until every finger lifts; down after, [onCancel] undoes the drag. The
/// press's timer runs from the first finger, so a pinch that spreads slowly would
/// otherwise select the photo under it.
class TimelineDragSelect extends StatefulWidget {
  const TimelineDragSelect({
    super.key,
    required this.controller,
    required this.insets,
    required this.onStart,
    required this.onMove,
    required this.onEnd,
    required this.onCancel,
    required this.child,
  });

  final ScrollController controller;

  final EdgeInsets insets;

  /// Points are in [child]'s coordinates. [onStart] returns false when nothing there can
  /// be selected, and the drag is ignored.
  final bool Function(Offset point) onStart;
  final void Function(Offset point) onMove;
  final VoidCallback onEnd;

  final VoidCallback onCancel;
  final Widget child;

  static const double band = 96;
  static const double slowest = 3;
  static const double fastest = 30;

  @override
  State<TimelineDragSelect> createState() => _TimelineDragSelectState();
}

class _TimelineDragSelectState extends State<TimelineDragSelect> with SingleTickerProviderStateMixin {
  late final Ticker _ticker = createTicker((_) => _autoScroll());
  Offset? _point;

  int _fingers = 0;
  bool _pinch = false;

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  void _down(PointerDownEvent _) {
    if (++_fingers < 2) return;
    _pinch = true;
    if (_point == null) return;
    _point = null;
    _ticker.stop();
    widget.onCancel();
  }

  void _up(PointerEvent _) {
    if (--_fingers == 0) _pinch = false;
  }

  void _start(LongPressStartDetails details) {
    if (_pinch || !widget.onStart(details.localPosition)) return;
    _point = details.localPosition;
    if (!_ticker.isActive) _ticker.start();
  }

  void _move(LongPressMoveUpdateDetails details) {
    if (_point == null) return;
    _point = details.localPosition;
    widget.onMove(details.localPosition);
  }

  void _end() {
    if (_point == null) return;
    _point = null;
    _ticker.stop();
    widget.onEnd();
  }

  void _autoScroll() {
    final point = _point;
    final height = context.size?.height;
    if (point == null || height == null || !widget.controller.hasClients) return;
    final top = widget.insets.top + TimelineDragSelect.band;
    final bottom = height - widget.insets.bottom - TimelineDragSelect.band;
    final double depth;
    if (point.dy < top) {
      depth = -(top - point.dy) / TimelineDragSelect.band;
    } else if (point.dy > bottom) {
      depth = (point.dy - bottom) / TimelineDragSelect.band;
    } else {
      return;
    }
    final position = widget.controller.position;
    final speed =
        TimelineDragSelect.slowest +
        (TimelineDragSelect.fastest - TimelineDragSelect.slowest) * depth.abs().clamp(0.0, 1.0);
    final target = (position.pixels + depth.sign * speed).clamp(position.minScrollExtent, position.maxScrollExtent);
    if (target == position.pixels) return;
    position.jumpTo(target);
    widget.onMove(point);
  }

  @override
  Widget build(BuildContext context) => Listener(
    onPointerDown: _down,
    onPointerUp: _up,
    onPointerCancel: _up,
    child: RawGestureDetector(
      gestures: {
        _EagerLongPressGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerLongPressGestureRecognizer>(
          _EagerLongPressGestureRecognizer.new,
          (recognizer) {
            recognizer
              ..onLongPressStart = _start
              ..onLongPressMoveUpdate = _move
              ..onLongPressUp = _end
              ..onLongPressCancel = _end;
          },
        ),
      },
      child: widget.child,
    ),
  );
}

/// Keeps the long press even when the scroll view would win the gesture, so a press that
/// starts selecting keeps selecting as the finger moves.
class _EagerLongPressGestureRecognizer extends LongPressGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
