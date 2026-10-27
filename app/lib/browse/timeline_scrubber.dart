// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/scrubber.widget.dart.
// Changes: plain widget state instead of Riverpod and freezed, an explicit scroll
// controller and month list, the scrubber's own height from layout, snapping to a
// month's header, and a callback while dragging so the timeline can hold off loading.

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'timeline_layout.dart';

/// A draggable thumb over a timeline for jumping through years: it shows the month
/// under it while dragged, with year markers down the side, and fades out when idle.
///
/// With at least a year of months, dragging snaps to the start of each month.
class TimelineScrubber extends StatefulWidget {
  const TimelineScrubber({
    super.key,
    required this.controller,
    required this.layout,
    required this.months,
    required this.onScrubbing,
    required this.child,
  });

  /// Scrolls [child], which must be vertical.
  final ScrollController controller;
  final TimelineLayout layout;

  /// The first day of each month in [layout], in the same order.
  final List<DateTime> months;

  /// Called with true when a drag starts and false when it ends. While dragging, the
  /// timeline passes through months the user does not stop at.
  final ValueChanged<bool> onScrubbing;
  final Widget child;

  @override
  State<TimelineScrubber> createState() => _TimelineScrubberState();
}

/// Snapping needs enough months to be useful.
const _minMonthsToSnap = 12;
const _thumbHeight = 48.0;
const _fadeIn = Duration(milliseconds: 300);
const _fadeOut = Duration(milliseconds: 800);

/// Year markers closer than this to the previous one are left out.
const _markerGap = 40.0;

/// A month's place on the scrubber track.
class _Mark {
  const _Mark(this.month, this.date, this.position, {required this.showYear});

  final int month;
  final DateTime date;
  final double position;
  final bool showYear;
}

class _TimelineScrubberState extends State<TimelineScrubber> with TickerProviderStateMixin {
  late final _thumb = AnimationController(vsync: this, duration: _fadeIn);
  late final _thumbAnimation = CurvedAnimation(parent: _thumb, curve: Curves.fastEaseInToSlowEaseOut);
  late final _label = AnimationController(vsync: this, duration: _fadeIn);
  late final _labelAnimation = CurvedAnimation(parent: _label, curve: Curves.fastOutSlowIn);
  Timer? _fadeOutTimer;

  double _trackHeight = 0;
  List<_Mark> _marks = const [];
  double _thumbTop = 0;
  bool _dragging = false;
  int? _lastMonth;

  @override
  void didUpdateWidget(TimelineScrubber oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.layout, widget.layout)) _marks = const [];
  }

  @override
  void dispose() {
    _fadeOutTimer?.cancel();
    _thumb.dispose();
    _label.dispose();
    super.dispose();
  }

  List<_Mark> _buildMarks() {
    final segments = widget.layout.segments;
    final extent = widget.layout.extent;
    if (segments.isEmpty || extent <= 0) return const [];
    var lastMarker = -_markerGap;
    int? lastYear;
    return [
      for (final segment in segments)
        () {
          final date = widget.months[segment.index];
          final position = segment.startOffset / extent * _trackHeight;
          final showYear = lastMarker + _markerGap <= position && date.year != lastYear;
          lastYear = date.year;
          if (showYear) lastMarker = position;
          return _Mark(segment.index, date, position, showYear: showYear);
        }(),
    ];
  }

  ScrollPosition? get _position => widget.controller.hasClients ? widget.controller.position : null;

  double get _scrollFraction {
    final position = _position;
    if (position == null || position.maxScrollExtent <= 0) return 0;
    return (position.pixels / position.maxScrollExtent).clamp(0.0, 1.0);
  }

  void _restartFadeOut() {
    _fadeOutTimer?.cancel();
    _fadeOutTimer = Timer(_fadeOut, () {
      unawaited(_thumb.reverse());
      _fadeOutTimer = null;
    });
  }

  bool _onScroll(ScrollNotification notification) {
    // Drags move the thumb themselves; the depth check ignores nested scrollables.
    if (_dragging || notification.depth != 0) return false;
    if (notification is ScrollUpdateNotification) {
      setState(() => _thumbTop = _scrollFraction * _trackHeight);
      if (_label.status != AnimationStatus.reverse) unawaited(_label.reverse());
      if (_thumb.status != AnimationStatus.forward) unawaited(_thumb.forward());
    }
    _restartFadeOut();
    return false;
  }

  void _onDragStart(DragStartDetails _) {
    setState(() {
      _dragging = true;
      _lastMonth = null;
    });
    unawaited(_label.forward());
    _fadeOutTimer?.cancel();
    widget.onScrubbing(true);
  }

  void _onDragUpdate(DragUpdateDetails details) {
    final position = _position;
    if (!_dragging || _trackHeight <= 0 || position == null) return;
    if (_thumb.status != AnimationStatus.forward) unawaited(_thumb.forward());

    final box = context.findRenderObject()! as RenderBox;
    final y = box.globalToLocal(details.globalPosition).dy.clamp(0.0, _trackHeight);
    final nearest = _nearestMark(y);
    if (nearest != null && nearest.month != _lastMonth) {
      unawaited(HapticFeedback.selectionClick());
      _lastMonth = nearest.month;
    }

    setState(() {
      if (nearest != null && _marks.length >= _minMonthsToSnap) {
        _thumbTop = nearest.position;
        final start = widget.layout.segments[nearest.month].startOffset;
        position.jumpTo(start.clamp(0.0, position.maxScrollExtent));
      } else {
        _thumbTop = y;
        position.jumpTo(y / _trackHeight * position.maxScrollExtent);
      }
    });
  }

  void _onDragEnd() {
    unawaited(_label.reverse());
    setState(() => _dragging = false);
    _restartFadeOut();
    widget.onScrubbing(false);
  }

  _Mark? _nearestMark(double position) {
    _Mark? nearest;
    var distance = double.infinity;
    for (final mark in _marks) {
      final d = (mark.position - position).abs();
      if (d < distance) {
        distance = d;
        nearest = mark;
      }
    }
    return nearest;
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final track = constraints.maxHeight - _thumbHeight;
        if (track != _trackHeight || _marks.isEmpty) {
          _trackHeight = track;
          _marks = _buildMarks();
        }
        final fraction = _scrollFraction;
        final label = _marks.isEmpty
            ? null
            : MaterialLocalizations.of(context).formatMonthYear(
                _marks.lastWhere((m) => m.position <= fraction * _trackHeight, orElse: () => _marks.first).date,
              );
        final scrollable = (_position?.maxScrollExtent ?? 0) > 0;
        return NotificationListener<ScrollNotification>(
          onNotification: _onScroll,
          child: Stack(
            children: [
              RepaintBoundary(child: widget.child),
              if (_dragging) RepaintBoundary(child: _YearMarkers(marks: _marks)),
              if (scrollable)
                PositionedDirectional(
                  top: _thumbTop,
                  end: 0,
                  child: RepaintBoundary(
                    child: Semantics(
                      label: 'Scrub timeline',
                      slider: true,
                      child: GestureDetector(
                        onVerticalDragStart: _onDragStart,
                        onVerticalDragUpdate: _onDragUpdate,
                        onVerticalDragEnd: (_) => _onDragEnd(),
                        onVerticalDragCancel: _onDragEnd,
                        child: _Thumb(thumb: _thumbAnimation, labelAnimation: _labelAnimation, label: label),
                      ),
                    ),
                  ),
                ),
            ],
          ),
        );
      },
    );
  }
}

class _YearMarkers extends StatelessWidget {
  const _YearMarkers({required this.marks});

  final List<_Mark> marks;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return IgnorePointer(
      child: Stack(
        children: [
          for (final mark in marks.where((m) => m.showYear))
            PositionedDirectional(
              top: mark.position,
              end: 100,
              child: Material(
                color: theme.colorScheme.surface,
                borderRadius: const BorderRadius.all(Radius.circular(16)),
                child: Container(
                  constraints: const BoxConstraints(maxHeight: 28),
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  alignment: Alignment.center,
                  child: Text(
                    '${mark.date.year}',
                    style: theme.textTheme.labelMedium?.copyWith(fontWeight: FontWeight.w600),
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }
}

/// The thumb, with the current month beside it while dragging.
class _Thumb extends StatelessWidget {
  const _Thumb({required this.thumb, required this.labelAnimation, required this.label});

  final Animation<double> thumb;
  final Animation<double> labelAnimation;
  final String? label;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final color = theme.brightness == Brightness.dark
        ? Color.lerp(theme.colorScheme.primary, Colors.black, 0.5)!
        : theme.colorScheme.primary;
    final label = this.label;
    return AnimatedBuilder(
      animation: thumb,
      builder: (context, child) => thumb.value == 0 ? const SizedBox() : child!,
      child: SlideTransition(
        position: Tween(begin: const Offset(0.3, 0), end: Offset.zero).animate(thumb),
        child: FadeTransition(
          opacity: thumb,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (label != null)
                IgnorePointer(
                  child: FadeTransition(
                    opacity: labelAnimation,
                    child: Container(
                      margin: const EdgeInsets.only(right: 12),
                      child: Material(
                        elevation: 4,
                        color: color,
                        borderRadius: const BorderRadius.all(Radius.circular(16)),
                        child: Container(
                          constraints: const BoxConstraints(maxHeight: 28),
                          padding: const EdgeInsets.symmetric(horizontal: 10),
                          alignment: Alignment.center,
                          child: Text(
                            label,
                            style: theme.textTheme.bodyLarge?.copyWith(
                              color: Colors.white,
                              fontWeight: FontWeight.bold,
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              CustomPaint(
                foregroundPainter: const _ArrowsPainter(Colors.white),
                child: Material(
                  elevation: 4,
                  color: color,
                  borderRadius: const BorderRadius.only(
                    topLeft: Radius.circular(_thumbHeight),
                    bottomLeft: Radius.circular(_thumbHeight),
                    topRight: Radius.circular(4),
                    bottomRight: Radius.circular(4),
                  ),
                  child: const SizedBox(width: _thumbHeight * 0.6, height: _thumbHeight),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Up and down arrows on the thumb.
class _ArrowsPainter extends CustomPainter {
  const _ArrowsPainter(this.color);

  final Color color;

  @override
  bool shouldRepaint(_ArrowsPainter oldDelegate) => color != oldDelegate.color;

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()..color = color;
    const width = 12.0;
    const height = 8.0;
    final x = size.width / 2;
    final y = size.height / 2;
    canvas.drawPath(_triangle(Offset(x, y - 2), width, height, up: true), paint);
    canvas.drawPath(_triangle(Offset(x, y + 2), width, height, up: false), paint);
  }

  static Path _triangle(Offset o, double width, double height, {required bool up}) => Path()
    ..moveTo(o.dx, o.dy)
    ..lineTo(o.dx + width, o.dy)
    ..lineTo(o.dx + width / 2, up ? o.dy - height : o.dy + height)
    ..close();
}
