// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/widgets/timeline/scrubber.widget.dart. Changed: dragging is
// continuous, never snapped to months; one date pill at the top centre names the day;
// a haptic tick marks each new month; and rows wait while the thumb moves, so only where
// it stops loads ([TimelineScrubbing]).
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'timeline_layout.dart';
import 'timeline_strings.dart';

/// Whether the scrubber's thumb is being dragged: rows wait for it to stop before loading.
class TimelineScrubbing extends InheritedNotifier<ValueNotifier<bool>> {
  const TimelineScrubbing({super.key, required ValueNotifier<bool> super.notifier, required super.child});

  /// True while the thumb moves; the caller rebuilds when that changes.
  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<TimelineScrubbing>()?.notifier?.value ?? false;
}

/// A thumb on the right edge of [child] to drag anywhere in the timeline, and a pill
/// naming the day on screen; both show while scrolling and fade [fadeAfter] after it stops.
class TimelineScrubber extends StatefulWidget {
  const TimelineScrubber({
    super.key,
    required this.layout,
    required this.controller,
    required this.scrubbing,
    required this.child,
  });

  final TimelineLayout layout;
  final ScrollController controller;
  final ValueNotifier<bool> scrubbing;
  final Widget child;

  static const fadeAfter = Duration(milliseconds: 2500);
  static const thumbHeight = 48.0;

  /// A thumb resting this long counts as stopped: rows there load.
  static const restAfter = Duration(milliseconds: 100);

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

  @override
  void dispose() {
    _fade?.cancel();
    _rest?.cancel();
    // Gone mid-drag (the timeline reloaded): rows must not wait for it.
    widget.scrubbing.value = false;
    _shown.dispose();
    super.dispose();
  }

  void _show() {
    _fade?.cancel();
    if (_shown.status != AnimationStatus.forward && !_shown.isCompleted) unawaited(_shown.forward());
    if (!widget.scrubbing.value) _fade = Timer(TimelineScrubber.fadeAfter, () => unawaited(_shown.reverse()));
  }

  bool _onScroll(ScrollNotification notification) {
    if (notification.depth == 0 && notification is ScrollUpdateNotification) {
      _show();
      setState(() {});
    }
    return false;
  }

  /// A pinch corrects the offset and the extent without a scroll: the thumb follows.
  bool _onMetrics(ScrollMetricsNotification notification) {
    if (notification.depth == 0) setState(() {});
    return false;
  }

  /// The height the thumb travels: the view, less the insets and the thumb itself.
  double _track(BoxConstraints constraints, EdgeInsets padding) =>
      constraints.maxHeight - padding.top - padding.bottom - TimelineScrubber.thumbHeight;

  void _drag(double dy, double track, EdgeInsets padding) {
    final position = widget.controller.position;
    final fraction = ((dy - padding.top - _grab) / track).clamp(0.0, 1.0);
    widget.controller.jumpTo(fraction * position.maxScrollExtent);
    final day = _dayAt(widget.controller.offset);
    final month = DateTime.utc(day.year, day.month);
    final now = DateTime.now();
    if (_lastMonth != null && month != _lastMonth && now.difference(_lastTick) >= TimelineScrubber.tickEvery) {
      unawaited(HapticFeedback.selectionClick());
      _lastTick = now;
    }
    _lastMonth = month;
    // Moving: rows wait; resting a moment: they load where the thumb is.
    widget.scrubbing.value = true;
    _rest?.cancel();
    _rest = Timer(TimelineScrubber.restAfter, () => widget.scrubbing.value = false);
  }

  /// The segment starting the next ([step] 1) or previous (-1) month from here: where the
  /// screen reader's steps move the thumb.
  Segment _monthFrom(int step) {
    final layout = widget.layout;
    final day = _dayAt(widget.controller.offset);
    final start = DateTime.utc(day.year, day.month);
    final end = DateTime.utc(day.year, day.month + 1);
    final next = layout.segments.where((s) {
      final d = layout.days[s.firstDay].day;
      return step > 0 ? d.isBefore(start) : !d.isBefore(end);
    });
    return step > 0 ? (next.firstOrNull ?? layout.segments.last) : (next.lastOrNull ?? layout.segments.first);
  }

  void _jumpTo(Segment segment) =>
      widget.controller.jumpTo(segment.startOffset.clamp(0.0, widget.controller.position.maxScrollExtent));

  String _label(Segment segment) =>
      TimelineStrings.pill(widget.layout.days[segment.firstDay].day, thisYear: DateTime.now().year);

  DateTime _dayAt(double offset) => widget.layout.days[widget.layout.segmentAtOffset(offset).firstDay].day;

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
            // Shown only when the timeline is long enough to need it: three screens or more.
            final ready =
                controller.hasClients &&
                controller.position.maxScrollExtent > 2 * controller.position.viewportDimension &&
                track > 0;
            final fraction = ready ? (controller.offset / controller.position.maxScrollExtent).clamp(0.0, 1.0) : 0.0;
            return Stack(
              children: [
                widget.child,
                if (ready) ...[
                  Positioned(
                    top: padding.top + Space.s,
                    left: 0,
                    right: 0,
                    child: IgnorePointer(
                      child: FadeTransition(
                        opacity: _shown,
                        child: Center(
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              color: palette.raised,
                              borderRadius: BorderRadius.circular(Radii.pill),
                            ),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: Space.m, vertical: Space.xs),
                              child: Text(
                                TimelineStrings.pill(_dayAt(controller.offset), thisYear: DateTime.now().year),
                                style: Theme.of(context).textTheme.labelLarge,
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                  Positioned(
                    top: padding.top + fraction * track,
                    right: 0,
                    child: FadeTransition(
                      opacity: _shown,
                      // Faded out, it takes no touches: the right edge belongs to the tiles.
                      child: ListenableBuilder(
                        listenable: _shown,
                        builder: (context, child) => IgnorePointer(ignoring: _shown.isDismissed, child: child),
                        child: GestureDetector(
                          behavior: HitTestBehavior.opaque,
                          onVerticalDragStart: (details) {
                            widget.scrubbing.value = true;
                            _grab = details.localPosition.dy;
                            _lastMonth = null;
                            _show();
                          },
                          onVerticalDragUpdate: (details) {
                            final box = context.findRenderObject()! as RenderBox;
                            _drag(box.globalToLocal(details.globalPosition).dy, track, padding);
                          },
                          onVerticalDragEnd: (_) {
                            _rest?.cancel();
                            widget.scrubbing.value = false;
                            _show();
                          },
                          onVerticalDragCancel: () {
                            _rest?.cancel();
                            widget.scrubbing.value = false;
                          },
                          child: Semantics(
                            label: TimelineStrings.scrubber,
                            value: TimelineStrings.pill(_dayAt(controller.offset), thisYear: DateTime.now().year),
                            increasedValue: _label(_monthFrom(-1)),
                            decreasedValue: _label(_monthFrom(1)),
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
                                    borderRadius: const BorderRadius.horizontal(left: Radius.circular(Radii.m)),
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
              ],
            );
          },
        ),
      ),
    );
  }
}
