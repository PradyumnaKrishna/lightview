// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../domain/library_index.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/floating_pill.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'timeline_layout.dart';

class TimelineSkipping extends InheritedNotifier<ValueNotifier<bool>> {
  const TimelineSkipping({super.key, required ValueNotifier<bool> super.notifier, required super.child});

  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<TimelineSkipping>()?.notifier?.value ?? false;
}

class TimelineScrubber extends StatefulWidget {
  const TimelineScrubber({
    super.key,
    required this.layout,
    required this.controller,
    required this.scrubbing,
    required this.skipping,
    this.trailing,
    this.pinned = false,
    required this.child,
  });

  final TimelineLayout layout;
  final ScrollController controller;

  final ValueNotifier<bool> scrubbing;

  final ValueNotifier<bool> skipping;
  final Widget? trailing;

  final bool pinned;
  final Widget child;

  static const fadeAfter = Duration(milliseconds: 2500);

  /// The thumb's track starts below the date pill's row, so the thumb never covers it.
  static const double topRow = Space.xs + minTouchTarget + Space.s;
  static const thumbHeight = minTouchTarget;

  /// Scrolling faster than this many screens a second, the thumb skips: rows it passes
  /// show placeholders and load nothing. Slower, they load as they pass.
  static const skipAbove = 15.0;

  /// A skipping thumb resting this long counts as stopped: rows there load. Long enough
  /// that a brief pause in a fast drag starts no decodes thrown away a moment later.
  static const restAfter = Duration(milliseconds: 200);

  static const tickEvery = Duration(milliseconds: 60);

  @override
  State<TimelineScrubber> createState() => _TimelineScrubberState();
}

class _TimelineScrubberState extends State<TimelineScrubber> with SingleTickerProviderStateMixin {
  late final _shown = AnimationController(vsync: this, duration: Motion.normal);
  Timer? _fade;
  Timer? _rest;

  DateTime? _lastMonth;
  DateTime _lastTick = DateTime(0);

  double _grab = 0;

  /// Speed is smoothed over about [_smoothing] seconds so one uneven frame doesn't flip
  /// [TimelineScrubber.skipping].
  Duration? _movedAt;
  double _speed = 0;
  static const _smoothing = 0.1;

  @override
  void dispose() {
    _fade?.cancel();
    _rest?.cancel();
    // Gone mid-drag (the timeline reloaded): rows must not wait for it.
    widget.scrubbing.value = false;
    widget.skipping.value = false;
    _shown.dispose();
    super.dispose();
  }

  void _show() {
    _fade?.cancel();
    if (_shown.status != AnimationStatus.forward && !_shown.isCompleted) unawaited(_shown.forward());
    if (!widget.scrubbing.value) _fade = Timer(TimelineScrubber.fadeAfter, () => unawaited(_shown.reverse()));
  }

  bool _onScroll(ScrollNotification notification) {
    if (notification.depth == 0 && notification is ScrollUpdateNotification) _show();
    return false;
  }

  /// A pinch corrects the offset and the extent without a scroll: the thumb follows.
  bool _onMetrics(ScrollMetricsNotification notification) {
    if (notification.depth == 0) setState(() {});
    return false;
  }

  int? _cachedDay;
  String? _cachedLabel;
  int? _cachedYear;

  @override
  void didUpdateWidget(TimelineScrubber old) {
    super.didUpdateWidget(old);
    if (!identical(widget.layout, old.layout)) {
      _cachedDay = null;
      _cachedLabel = null;
    }
  }

  double _track(BoxConstraints constraints, EdgeInsets padding) =>
      constraints.maxHeight - padding.top - TimelineScrubber.topRow - padding.bottom - TimelineScrubber.thumbHeight;

  void _drag(double dy, double track, EdgeInsets padding, Duration? at) {
    final position = widget.controller.position;
    final fraction = ((dy - padding.top - TimelineScrubber.topRow - _grab) / track).clamp(0.0, 1.0);
    final from = position.pixels;
    widget.controller.jumpTo(fraction * position.maxScrollExtent);
    _measure((position.pixels - from).abs() / position.viewportDimension, at);
    final day = _dayAt(widget.controller.offset);
    final month = DateTime.utc(day.year, day.month);
    final now = DateTime.now();
    if (_lastMonth != null && month != _lastMonth && now.difference(_lastTick) >= TimelineScrubber.tickEvery) {
      unawaited(HapticFeedback.selectionClick());
      _lastTick = now;
    }
    _lastMonth = month;
    // Without timestamps the speed can't be told: the thumb counts as skipping.
    final skipping = at == null || _speed > TimelineScrubber.skipAbove;
    widget.skipping.value = skipping;
    _rest?.cancel();
    if (skipping) _rest = Timer(TimelineScrubber.restAfter, () => widget.skipping.value = false);
  }

  void _measure(double screens, Duration? at) {
    final last = _movedAt;
    _movedAt = at;
    if (at == null || last == null) return;
    // Events can share a timestamp; a millisecond floor keeps the speed finite.
    final seconds = math.max((at - last).inMicroseconds / Duration.microsecondsPerSecond, 0.001);
    _speed += (screens / seconds - _speed) * (1 - math.exp(-seconds / _smoothing));
  }

  /// By day, not by segment: with grouping off the whole timeline is one segment.
  int _monthFrom(int step) {
    final days = widget.layout.days;
    final here = _dayIndexAt(widget.controller.offset);
    final day = days[here].day;
    if (step > 0) {
      final start = DateTime.utc(day.year, day.month);
      for (var i = here + 1; i < days.length; i++) {
        if (days[i].day.isBefore(start)) return i;
      }
      return days.length - 1;
    }
    final end = DateTime.utc(day.year, day.month + 1);
    var i = here - 1;
    while (i >= 0 && days[i].day.isBefore(end)) {
      i--;
    }
    if (i < 0) return 0;
    // Days run newest first: the newer month starts at its first day in the list.
    while (i > 0 && LibraryIndex.sameMonth(days[i - 1].day, days[i].day)) {
      i--;
    }
    return i;
  }

  void _jumpTo(int day) {
    final (offset, _) = widget.layout.rowOfItem(widget.layout.index.startOf(day));
    widget.controller.jumpTo(offset.clamp(0.0, widget.controller.position.maxScrollExtent));
  }

  String _label(int day) {
    final year = DateTime.now().year;
    if (_cachedDay == day && _cachedYear == year && _cachedLabel != null) return _cachedLabel!;
    final text = formatWeekday(context.l10n, widget.layout.days[day].day, thisYear: year);
    _cachedDay = day;
    _cachedYear = year;
    _cachedLabel = text;
    return text;
  }

  String _otherLabel(int day) =>
      formatWeekday(context.l10n, widget.layout.days[day].day, thisYear: DateTime.now().year);

  int _dayIndexAt(double offset) => widget.layout.locate(widget.layout.itemAt(0, offset).$1).$1;

  DateTime _dayAt(double offset) => widget.layout.days[_dayIndexAt(offset)].day;

  @override
  Widget build(BuildContext context) {
    final padding = MediaQuery.paddingOf(context);
    final palette = context.palette;
    return NotificationListener<ScrollMetricsNotification>(
      onNotification: _onMetrics,
      child: NotificationListener<ScrollNotification>(
        onNotification: _onScroll,
        child: LayoutBuilder(
          builder: (context, constraints) {
            final track = _track(constraints, padding);
            final controller = widget.controller;
            return Stack(
              children: [
                widget.child,
                if (widget.trailing case final trailing?)
                  Positioned(
                    top: padding.top + Space.xs,
                    right: Space.s,
                    child: widget.pinned ? trailing : _Fading(shown: _shown, child: trailing),
                  ),
                Positioned.fill(
                  child: ListenableBuilder(
                    listenable: controller,
                    builder: (context, _) {
                      // Shown only when the timeline is long enough to need it: three screens or more.
                      final hasDimensions = controller.hasClients && controller.position.hasContentDimensions;
                      final ready =
                          hasDimensions &&
                          controller.position.maxScrollExtent > 2 * controller.position.viewportDimension &&
                          track > 0;
                      final showPill = ready || (widget.pinned && hasDimensions && widget.layout.itemCount > 0);
                      if (!showPill && !ready) return const SizedBox.shrink();
                      final dayIndex = _dayIndexAt(controller.offset);
                      final dayLabel = _label(dayIndex);
                      final fraction = ready
                          ? (controller.offset / controller.position.maxScrollExtent).clamp(0.0, 1.0)
                          : 0.0;
                      return Stack(
                        children: [
                          if (showPill)
                            Positioned(
                              top: padding.top + Space.xs,
                              left: 0,
                              right: 0,
                              child: IgnorePointer(
                                child: FadeTransition(
                                  opacity: widget.pinned ? kAlwaysCompleteAnimation : _shown,
                                  child: Center(child: FloatingPill(label: Text(dayLabel))),
                                ),
                              ),
                            ),
                          if (ready)
                            Positioned(
                              top: padding.top + TimelineScrubber.topRow + fraction * track,
                              right: 0,
                              child: FadeTransition(
                                opacity: _shown,
                                // Faded out, it takes no touches: the right edge belongs to the tiles.
                                child: ListenableBuilder(
                                  listenable: _shown,
                                  builder: (context, child) =>
                                      IgnorePointer(ignoring: _shown.isDismissed, child: child),
                                  child: GestureDetector(
                                    behavior: HitTestBehavior.opaque,
                                    onVerticalDragStart: (details) {
                                      widget.scrubbing.value = true;
                                      _grab = details.localPosition.dy;
                                      _lastMonth = null;
                                      _movedAt = details.sourceTimeStamp;
                                      _speed = 0;
                                      _show();
                                    },
                                    onVerticalDragUpdate: (details) {
                                      final box = context.findRenderObject()! as RenderBox;
                                      _drag(
                                        box.globalToLocal(details.globalPosition).dy,
                                        track,
                                        padding,
                                        details.sourceTimeStamp,
                                      );
                                    },
                                    onVerticalDragEnd: (_) {
                                      _rest?.cancel();
                                      widget.scrubbing.value = false;
                                      widget.skipping.value = false;
                                      _show();
                                    },
                                    onVerticalDragCancel: () {
                                      _rest?.cancel();
                                      widget.scrubbing.value = false;
                                      widget.skipping.value = false;
                                    },
                                    child: Semantics(
                                      label: context.l10n.timelineScrubberLabel,
                                      value: dayLabel,
                                      increasedValue: _otherLabel(_monthFrom(-1)),
                                      decreasedValue: _otherLabel(_monthFrom(1)),
                                      onIncrease: () => _jumpTo(_monthFrom(-1)),
                                      onDecrease: () => _jumpTo(_monthFrom(1)),
                                      child: SizedBox(
                                        width: minTouchTarget,
                                        height: TimelineScrubber.thumbHeight,
                                        child: Align(
                                          alignment: Alignment.centerRight,
                                          child: Container(
                                            width: Space.l,
                                            height: TimelineScrubber.thumbHeight,
                                            decoration: BoxDecoration(
                                              color: palette.raised,
                                              borderRadius: const BorderRadius.horizontal(
                                                left: Radius.circular(Radii.m),
                                              ),
                                            ),
                                            child: Icon(Icons.unfold_more, size: IconSizes.small, color: palette.muted),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            ),
                        ],
                      );
                    },
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }
}

class _Fading extends StatelessWidget {
  const _Fading({required this.shown, required this.child});

  final AnimationController shown;
  final Widget child;

  @override
  Widget build(BuildContext context) => FadeTransition(
    opacity: shown,
    child: ListenableBuilder(
      listenable: shown,
      builder: (context, child) => IgnorePointer(ignoring: shown.isDismissed, child: child),
      child: child,
    ),
  );
}
