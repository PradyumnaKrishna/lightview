// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollCacheExtent;

import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'sliver_timeline.dart';
import 'timeline_layout.dart';
import 'timeline_row.dart';
import 'timeline_thumbnails.dart';

class TimelineList extends StatelessWidget {
  const TimelineList({
    super.key,
    required this.scope,
    required this.layout,
    required this.controller,
    required this.thumbnails,
    required this.arrivals,
  });

  final Scope scope;
  final TimelineLayout layout;
  final ScrollController controller;
  final ThumbnailQueue thumbnails;
  final TimelineArrivals arrivals;

  @override
  Widget build(BuildContext context) {
    final padding = MediaQuery.paddingOf(context);
    final thisYear = DateTime.now().year;
    final background = context.palette.background;
    return Stack(
      children: [
        CustomScrollView(
          controller: controller,
          // Two screens either side are built ahead, so tiles are there before they scroll in.
          physics: const _MomentumScrollPhysics(),
          scrollCacheExtent: const ScrollCacheExtent.viewport(2),
          slivers: [
            SliverPadding(
              padding: EdgeInsets.only(top: padding.top, bottom: padding.bottom),
              sliver: SliverTimeline(
                layout: layout,
                delegate: SliverChildBuilderDelegate(childCount: layout.childCount, (context, index) {
                  final segment = layout.segmentOfIndex(index);
                  if (index == segment.firstIndex) return _Header(layout: layout, segment: segment, thisYear: thisYear);
                  final (first, count) = segment.rowItems(index);
                  return TimelineRow(
                    scope: scope,
                    layout: layout,
                    thumbnails: thumbnails,
                    arrivals: arrivals,
                    first: first,
                    count: count,
                    thisYear: thisYear,
                  );
                }),
              ),
            ),
          ],
        ),
        // No app bar: a soft gradient keeps the status bar readable over the grid. Below an app
        // bar (Search), there is no status bar to keep readable, and it would only fade the first row.
        if (padding.top > 0)
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            height: padding.top + Space.l,
            child: IgnorePointer(
              child: DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [background.withValues(alpha: 0.85), background.withValues(alpha: 0)],
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}

class _Header extends StatelessWidget {
  const _Header({required this.layout, required this.segment, required this.thisYear});

  final TimelineLayout layout;
  final Segment segment;
  final int thisYear;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme;
    final day = layout.days[segment.firstDay].day;
    Widget line(String text, TextStyle? textStyle, double height) => SizedBox(
      height: height * layout.textScale,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(Space.m, 0, Space.m, Space.xs),
        child: Align(
          alignment: Alignment.bottomLeft,
          child: Semantics(header: true, child: Text(text, style: textStyle, maxLines: 1)),
        ),
      ),
    );
    final l10n = context.l10n;
    final month = line(formatMonth(l10n, day), style.titleLarge, TimelineLayout.monthHeaderHeight);
    final dayLine = line(
      formatWeekday(l10n, day, thisYear: thisYear),
      style.titleSmall,
      TimelineLayout.dayHeaderHeight,
    );
    return switch (segment.header) {
      HeaderKind.none => const SizedBox.shrink(),
      HeaderKind.month => month,
      HeaderKind.day => dayLine,
      HeaderKind.monthAndDay => Column(children: [month, dayLine]),
      HeaderKind.label => line(segment.label!, style.titleSmall, TimelineLayout.dayHeaderHeight),
    };
  }
}

/// A fling during a fling adds up, so long libraries cross quickly; small drags start sooner.
class _MomentumScrollPhysics extends ClampingScrollPhysics {
  const _MomentumScrollPhysics({super.parent});

  @override
  _MomentumScrollPhysics applyTo(ScrollPhysics? ancestor) => _MomentumScrollPhysics(parent: buildParent(ancestor));

  @override
  double carriedMomentum(double existingVelocity) =>
      existingVelocity.sign * math.min(0.000816 * math.pow(existingVelocity.abs(), 1.967).toDouble(), 40000.0);

  @override
  double get dragStartDistanceMotionThreshold => 3.5;
}
