// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/scrubber.widget.dart.
// Changes: plain widget state instead of Riverpod and freezed, an explicit scroll
// controller and month offsets, the scrubber's own height from layout, continuous
// dragging (no snapping to months) held where the thumb was grabbed, a callback while
// dragging so the timeline can hold off loading, the thumb moved without rebuilding,
// and the month in one pill at the top instead of year markers and a thumb label.

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// A draggable thumb over a timeline for jumping through years, which fades out when
/// idle. While the timeline scrolls or the thumb is dragged, a pill at the top centre
/// names the month on screen.
///
/// Dragging is continuous: the timeline goes exactly where the thumb is, so any point
/// can be reached, and a light haptic tick marks each new month.
class TimelineScrubber extends StatefulWidget {
  const TimelineScrubber({
    super.key,
    required this.controller,
    required this.months,
    required this.extent,
    required this.onScrubbing,
    required this.dateAt,
    this.topInset = 0,
    this.bottomInset = 0,
    this.leading,
    this.trailing,
    this.pinned = false,
    required this.child,
  });

  /// Scrolls [child], which must be vertical.
  final ScrollController controller;

  /// Each month in the timeline, newest first, with the scroll offset where it starts.
  final List<({DateTime month, double offset})> months;

  /// The timeline's full height, which the track maps onto.
  final double extent;

  /// Called with true when a drag starts and false when it ends. While dragging, the
  /// timeline passes through months the user does not stop at.
  final ValueChanged<bool> onScrubbing;

  /// The day shown at scroll offset, for the pill at the top; null where there is none.
  final DateTime? Function(double offset) dateAt;

  /// Space at the top (the status bar) and bottom (the floating navigation) that the
  /// top row and the thumb's track keep clear of.
  final double topInset;
  final double bottomInset;

  /// Beside the date pill in the top row, at the start and the end: the count of
  /// selected items, and a menu.
  final Widget? leading;
  final Widget? trailing;

  /// Keeps the top row shown, as while selecting; otherwise it shows while the
  /// timeline scrolls and fades out a little after.
  final bool pinned;
  final Widget child;

  @override
  State<TimelineScrubber> createState() => _TimelineScrubberState();
}

const _thumbHeight = 48.0;
const _fadeIn = Duration(milliseconds: 300);

/// Long enough after scrolling stops to reach the menu beside the date.
const _fadeOut = Duration(milliseconds: 2500);

/// Height of the top row (date pill, menu), which the thumb's track starts below.
const _topRow = 64.0;

/// The height of every pill in the top row (the date, and what sits beside it), so
/// none stands taller than the date.
const topPillHeight = 36.0;

class _TimelineScrubberState extends State<TimelineScrubber> with SingleTickerProviderStateMixin {
  late final _thumb = AnimationController(vsync: this, duration: _fadeIn);
  late final _thumbAnimation = CurvedAnimation(parent: _thumb, curve: Curves.fastEaseInToSlowEaseOut);
  Timer? _fadeOutTimer;

  double _trackHeight = 0;

  /// Moved on every scroll frame; only the thumb and the pill listen, so scrolling
  /// does not rebuild the timeline beneath them.
  final _thumbTop = ValueNotifier(0.0);
  bool _dragging = false;

  /// Where the finger took hold of the thumb, below its top, so the thumb does not
  /// jump to put its top under the finger.
  double _grab = 0;

  /// The month at the top when the last haptic tick played.
  DateTime? _lastMonth;

  @override
  void dispose() {
    _fadeOutTimer?.cancel();
    _thumb.dispose();
    _thumbTop.dispose();
    super.dispose();
  }

  /// Where the thumb's track starts: below the status bar and the top row.
  double get _trackTop => widget.topInset + _topRow;

  ScrollPosition? get _position => widget.controller.hasClients ? widget.controller.position : null;

  /// Read as the thumb rebuilds, since the scrubber itself does not rebuild on scroll.
  bool get _scrollable {
    final position = _position;
    return position != null && position.hasContentDimensions && position.maxScrollExtent > 0;
  }

  double get _scrollFraction {
    final position = _position;
    if (position == null || position.maxScrollExtent <= 0) return 0;
    return (position.pixels / position.maxScrollExtent).clamp(0.0, 1.0);
  }

  /// The day at the top of the screen, as "Thu, May 25", with the year when it is not
  /// this one ("Sun, May 25, 2025"); null before there are items.
  String? _dateOnScreen(BuildContext context) {
    final date = widget.dateAt(_position?.pixels ?? 0);
    if (date == null) return null;
    final day = MaterialLocalizations.of(context).formatMediumDate(date);
    return date.year == DateTime.now().year ? day : '$day, ${date.year}';
  }

  /// The month showing at scroll [offset]; a month counts once its start is within a
  /// pixel of the top.
  DateTime? _monthAt(double offset) {
    final months = widget.months;
    if (months.isEmpty) return null;
    var low = 0;
    var high = months.length - 1;
    while (low < high) {
      final middle = (low + high + 1) >> 1;
      if (months[middle].offset <= offset + 1) {
        low = middle;
      } else {
        high = middle - 1;
      }
    }
    return months[low].month;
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
      _thumbTop.value = _scrollFraction * _trackHeight;
      if (_thumb.status != AnimationStatus.forward) unawaited(_thumb.forward());
    }
    _restartFadeOut();
    return false;
  }

  void _onDragStart(DragStartDetails details) {
    final box = context.findRenderObject()! as RenderBox;
    setState(() {
      _dragging = true;
      _grab = (box.globalToLocal(details.globalPosition).dy - _trackTop - _thumbTop.value).clamp(0.0, _thumbHeight);
      _lastMonth = _monthAt(_position?.pixels ?? 0);
    });
    _fadeOutTimer?.cancel();
    widget.onScrubbing(true);
  }

  void _onDragUpdate(DragUpdateDetails details) {
    final position = _position;
    if (!_dragging || _trackHeight <= 0 || position == null) return;
    if (_thumb.status != AnimationStatus.forward) unawaited(_thumb.forward());

    final box = context.findRenderObject()! as RenderBox;
    final top = (box.globalToLocal(details.globalPosition).dy - _trackTop - _grab).clamp(0.0, _trackHeight);
    final offset = top / _trackHeight * position.maxScrollExtent;
    _thumbTop.value = top;
    position.jumpTo(offset);
    final month = _monthAt(offset);
    if (month != null && month != _lastMonth) {
      unawaited(HapticFeedback.selectionClick());
      _lastMonth = month;
    }
  }

  void _onDragEnd() {
    setState(() => _dragging = false);
    _restartFadeOut();
    widget.onScrubbing(false);
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        _trackHeight = constraints.maxHeight - _trackTop - widget.bottomInset - _thumbHeight;
        return NotificationListener<ScrollNotification>(
          onNotification: _onScroll,
          child: Stack(
            children: [
              RepaintBoundary(child: widget.child),
              PositionedDirectional(
                top: widget.topInset + 16,
                start: 8,
                end: 8,
                child: RepaintBoundary(
                  child: Row(
                    children: [
                      ?widget.leading,
                      Expanded(
                        child: ValueListenableBuilder(
                          valueListenable: _thumbTop,
                          builder: (context, _, _) => _scrollable
                              ? _DatePill(
                                  thumb: widget.pinned ? kAlwaysCompleteAnimation : _thumbAnimation,
                                  label: _dateOnScreen(context),
                                )
                              : const SizedBox.shrink(),
                        ),
                      ),
                      if (widget.trailing case final trailing?)
                        widget.pinned ? trailing : _Fading(thumb: _thumbAnimation, child: trailing),
                    ],
                  ),
                ),
              ),
              ValueListenableBuilder(
                valueListenable: _thumbTop,
                builder: (context, top, child) => PositionedDirectional(
                  top: _trackTop + top,
                  end: 0,
                  child: !_scrollable
                      ? const SizedBox.shrink()
                      : RepaintBoundary(
                          child: Semantics(
                            label: 'Scrub timeline',
                            slider: true,
                            child: GestureDetector(
                              onVerticalDragStart: _onDragStart,
                              onVerticalDragUpdate: _onDragUpdate,
                              onVerticalDragEnd: (_) => _onDragEnd(),
                              onVerticalDragCancel: _onDragEnd,
                              child: _Thumb(thumb: _thumbAnimation),
                            ),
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

/// [child] shown with the date pill: faded in while the timeline scrolls, and not
/// tappable while hidden.
class _Fading extends StatelessWidget {
  const _Fading({required this.thumb, required this.child});

  final Animation<double> thumb;
  final Widget child;

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: thumb,
    builder: (context, child) => IgnorePointer(
      ignoring: thumb.value == 0,
      child: FadeTransition(opacity: thumb, child: child),
    ),
    child: child,
  );
}

/// The month on screen, centred at the top while the timeline scrolls or is scrubbed.
class _DatePill extends StatelessWidget {
  const _DatePill({required this.thumb, required this.label});

  final Animation<double> thumb;
  final String? label;

  @override
  Widget build(BuildContext context) {
    final label = this.label;
    if (label == null) return const SizedBox.shrink();
    final theme = Theme.of(context);
    return IgnorePointer(
      child: AnimatedBuilder(
        animation: thumb,
        builder: (context, child) => thumb.value == 0 ? const SizedBox.shrink() : child!,
        child: Center(
          child: FadeTransition(
            opacity: thumb,
            child: Material(
              elevation: 2,
              color: theme.colorScheme.surfaceContainerHigh,
              borderRadius: const BorderRadius.all(Radius.circular(20)),
              // As wide as the date: an aligned Container would fill the row.
              child: SizedBox(
                height: topPillHeight,
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 14),
                  child: Align(widthFactor: 1, child: Text(label, style: theme.textTheme.titleSmall)),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// The thumb: a tab on the right edge with up and down arrows.
class _Thumb extends StatelessWidget {
  const _Thumb({required this.thumb});

  final Animation<double> thumb;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final color = theme.brightness == Brightness.dark
        ? Color.lerp(theme.colorScheme.primary, Colors.black, 0.5)!
        : theme.colorScheme.primary;
    return AnimatedBuilder(
      animation: thumb,
      builder: (context, child) => thumb.value == 0 ? const SizedBox() : child!,
      child: SlideTransition(
        position: Tween(begin: const Offset(0.3, 0), end: Offset.zero).animate(thumb),
        child: FadeTransition(
          opacity: thumb,
          child: CustomPaint(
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
