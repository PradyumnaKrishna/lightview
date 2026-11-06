// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollCacheExtent;
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/library_index.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../routing/routes.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/components/icon_action.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../repair/repair_sheet.dart';
import '../repair/repair_strings.dart';
import '../viewer/viewer_page.dart';
import 'selection_strings.dart';
import 'sliver_timeline.dart';
import 'timeline_drag_select.dart';
import 'timeline_layout.dart';
import 'timeline_pinch_zoom.dart';
import 'timeline_scrubber.dart';
import 'timeline_strings.dart';

/// Every visible item by capture day, newest first.
///
/// Day counts load first and fix the whole layout ([TimelineLayout]), which one sliver
/// renders ([SliverTimeline]); items then load a month at a time as their rows show, so
/// 15,600 items cost only what is on screen.
class TimelineView extends ConsumerStatefulWidget {
  const TimelineView({
    super.key,
    this.scope = timelineScope,
    this.emptyTitle = TimelineStrings.empty,
    this.emptyMessage = TimelineStrings.emptyMessage,
  });

  /// Whose items: the timeline, or a grid's scope.
  final Scope scope;

  /// What an empty scope says.
  final String emptyTitle;
  final String? emptyMessage;

  /// The tile side the default column count aims for.
  static const double defaultTile = 110;

  @override
  ConsumerState<TimelineView> createState() => _TimelineViewState();
}

class _TimelineViewState extends ConsumerState<TimelineView> {
  Scope get scope => widget.scope;

  final _scroll = ScrollController();
  final _scrubbing = ValueNotifier(false);
  TimelineLayout? _layout;

  int? _columns;

  ScrollHoldController? _hold;

  /// A drag selection: the item it started on, whether it selects or deselects, and the
  /// selection before it, which each move recomputes the range on top of.
  ({int anchor, bool select, Set<String> base})? _drag;

  /// The item the drag reached last.
  int _dragTo = 0;

  /// Counts drags, so a range finished late never overwrites a newer drag's.
  int _drags = 0;

  @override
  void dispose() {
    _hold?.cancel();
    _scroll.dispose();
    _scrubbing.dispose();
    super.dispose();
  }

  (int, int) _columnRange(double width, double pixelRatio) {
    final fewest = max(1, ((width + Space.gap) / (1.25 * 320 / pixelRatio + Space.gap)).ceil());
    return (fewest, max(fewest, ((width + Space.gap) / (48 + Space.gap)).floor()));
  }

  /// The layout for [index] at [width], made again only when something it depends on changes.
  TimelineLayout _layoutFor(LibraryIndex index, double width, double textScale, (int, int) range) {
    final layout = _layout;
    final columns = (_columns ?? (width / TimelineView.defaultTile).round()).clamp(range.$1, range.$2);
    if (layout != null &&
        identical(layout.index, index) &&
        layout.width == width &&
        layout.columns == columns &&
        layout.textScale == textScale) {
      return layout;
    }
    return _layout = TimelineLayout(index, columns: columns, width: width, groupByDate: true, textScale: textScale);
  }

  /// Switches to [columns], keeping the item under [focalPoint] where it is on screen: the
  /// new layout is made here and the scroll position corrected to it before the frame,
  /// so no frame shows the new columns at the old place.
  void _zoom(int columns, Offset focalPoint) {
    final layout = _layout;
    if (layout == null || !_scroll.hasClients || _scrubbing.value) return;
    final position = _scroll.position;
    final padding = MediaQuery.paddingOf(context);
    final (item, inRow) = layout.itemAt(focalPoint.dx, position.pixels + focalPoint.dy - padding.top);
    final next = _layout = TimelineLayout(
      layout.index,
      columns: columns,
      width: layout.width,
      groupByDate: layout.groupByDate,
      textScale: layout.textScale,
    );
    final (row, extent) = next.rowOfItem(item);
    final end = padding.top + next.extent + padding.bottom - position.viewportDimension;
    position.correctPixels((row + inRow * extent + padding.top - focalPoint.dy).clamp(0.0, max(0.0, end)));
    setState(() => _columns = columns);
  }

  String? _idOf(TimelineLayout layout, int number) {
    final (day, index) = layout.locate(number);
    final items = ref.read(chunkProvider((scope, layout.chunks[layout.chunkOfDay[day]]))).value?[layout.days[day].day];
    return items != null && index < items.length ? items[index].id : null;
  }

  int _itemAt(TimelineLayout layout, Offset point) =>
      layout.itemAt(point.dx, _scroll.offset + point.dy - MediaQuery.paddingOf(context).top).$1;

  bool _dragStart(Offset point) {
    final layout = _layout;
    // Two fingers pinch and the thumb scrubs: neither selects.
    if (layout == null || _hold != null || _scrubbing.value) return false;
    final item = _itemAt(layout, point);
    final id = _idOf(layout, item);
    if (id == null) return false;
    final selection = ref.read(selectionProvider(scope));
    _drag = (anchor: item, select: !selection.contains(id), base: selection);
    _drags++;
    _dragMove(point);
    unawaited(HapticFeedback.selectionClick());
    return true;
  }

  void _dragMove(Offset point) {
    final layout = _layout;
    final drag = _drag;
    if (layout == null || drag == null) return;
    _dragTo = _itemAt(layout, point);
    _applyDrag(layout, drag);
  }

  void _applyDrag(TimelineLayout layout, ({int anchor, bool select, Set<String> base}) drag) {
    final ids = [for (var n = min(drag.anchor, _dragTo); n <= max(drag.anchor, _dragTo); n++) ?_idOf(layout, n)];
    ref.read(selectionProvider(scope).notifier).apply(drag.base, ids, select: drag.select);
  }

  /// While the finger moves, only items whose month has loaded join the range; at the end
  /// the months it covers load, and the whole range applies.
  Future<void> _dragEnd() async {
    final layout = _layout;
    final drag = _drag;
    _drag = null;
    if (layout == null || drag == null) return;
    final drags = _drags;
    final first = layout.chunkOfDay[layout.locate(min(drag.anchor, _dragTo)).$1];
    final last = layout.chunkOfDay[layout.locate(max(drag.anchor, _dragTo)).$1];
    for (var chunk = first; chunk <= last; chunk++) {
      await ref.read(chunkProvider((scope, layout.chunks[chunk])).future);
    }
    if (mounted && drags == _drags && identical(layout, _layout)) _applyDrag(layout, drag);
  }

  void _pinching(bool pinching) {
    if (pinching && _drag != null) unawaited(_dragEnd());
    _hold?.cancel();
    _hold = pinching && _scroll.hasClients ? _scroll.position.hold(() => _hold = null) : null;
  }

  @override
  Widget build(BuildContext context) => switch (ref.watch(libraryIndexProvider(scope))) {
    AsyncData(value: final index) when index.itemCount == 0 => StateView.empty(
      icon: Icons.photo_outlined,
      title: widget.emptyTitle,
      message: widget.emptyMessage,
    ),
    AsyncData(value: final index) => LayoutBuilder(
      builder: (context, constraints) {
        final media = MediaQuery.of(context);
        final range = _columnRange(constraints.maxWidth, media.devicePixelRatio);
        final layout = _layoutFor(index, constraints.maxWidth, media.textScaler.scale(1), range);
        final selecting = ref.watch(selectionProvider(scope)).isNotEmpty;
        final sheet = selecting ? ActionSheet.heightFor(media.textScaler) : 0.0;
        return PopScope(
          // Back clears a selection before it leaves.
          canPop: !selecting,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop) ref.read(selectionProvider(scope).notifier).clear();
          },
          child: Stack(
            children: [
              MediaQuery(
                data: media.copyWith(padding: media.padding.copyWith(bottom: media.padding.bottom + sheet)),
                child: TimelinePinchZoom(
                  columns: layout.columns,
                  minColumns: range.$1,
                  maxColumns: range.$2,
                  onColumns: _zoom,
                  onPinching: _pinching,
                  child: TimelineScrubbing(
                    notifier: _scrubbing,
                    child: TimelineScrubber(
                      layout: layout,
                      controller: _scroll,
                      scrubbing: _scrubbing,
                      child: TimelineDragSelect(
                        controller: _scroll,
                        insets: EdgeInsets.only(
                          top: media.padding.top + (selecting ? _SelectionCount.height : 0),
                          bottom: media.padding.bottom + sheet,
                        ),
                        onStart: _dragStart,
                        onMove: _dragMove,
                        onEnd: () => unawaited(_dragEnd()),
                        child: _Timeline(scope: scope, layout: layout, controller: _scroll),
                      ),
                    ),
                  ),
                ),
              ),
              // The count and the sheet slide in as selecting starts, and out after (the
              // sliding selection bar).
              Positioned(
                top: 0,
                left: 0,
                right: 0,
                child: _SlideIn(
                  from: const Offset(0, -1),
                  child: selecting ? _SelectionCount(scope: scope) : null,
                ),
              ),
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                child: _SlideIn(
                  from: const Offset(0, 1),
                  child: selecting ? _SelectionSheet(scope: scope) : null,
                ),
              ),
            ],
          ),
        );
      },
    ),
    AsyncError() => StateView.error(
      title: TimelineStrings.loadFailed,
      action: TextButton(
        onPressed: () => ref.invalidate(daysProvider(scope)),
        child: const Text(TimelineStrings.retry),
      ),
    ),
    _ => const StateView.loading(),
  };
}

class _Timeline extends StatelessWidget {
  const _Timeline({required this.scope, required this.layout, required this.controller});

  final Scope scope;
  final TimelineLayout layout;
  final ScrollController controller;

  @override
  Widget build(BuildContext context) {
    final padding = MediaQuery.paddingOf(context);
    final thisYear = DateTime.now().year;
    final background = context.palette.background;
    return Stack(
      children: [
        CustomScrollView(
          controller: controller,
          // Flings add up, and two screens either side
          // are built ahead, so tiles are there before they scroll in.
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
                  return _DeferredWhileFlinging(
                    height: segment.rowExtent,
                    child: _TileRow(scope: scope, layout: layout, first: first, count: count, thisYear: thisYear),
                  );
                }),
              ),
            ),
          ],
        ),
        // No app bar: a soft gradient keeps the status bar readable over the grid.
        Positioned(
          top: 0,
          left: 0,
          right: 0,
          height: padding.top + Space.xl,
          child: IgnorePointer(
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [background, background.withValues(alpha: 0.8), background.withValues(alpha: 0)],
                ),
              ),
            ),
          ),
        ),
      ],
    );
  }
}

/// A segment's header: its month, its day, or both, one above the other.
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
        padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.xs),
        child: Align(
          alignment: Alignment.bottomLeft,
          child: Semantics(header: true, child: Text(text, style: textStyle, maxLines: 1)),
        ),
      ),
    );
    final month = line(TimelineStrings.month(day), style.titleLarge, TimelineLayout.monthHeaderHeight);
    final dayLine = line(
      TimelineStrings.day(day, thisYear: thisYear),
      style.titleSmall,
      TimelineLayout.dayHeaderHeight,
    );
    return switch (segment.header) {
      HeaderKind.none => const SizedBox.shrink(),
      HeaderKind.month => month,
      HeaderKind.day => dayLine,
      HeaderKind.monthAndDay => Column(children: [month, dayLine]),
    };
  }
}

/// Shows [child] unless the scrubber's thumb is being dragged: a drag across years loads
/// only where it stops. A fling shows tiles all the way; their
/// thumbnails are small files on the phone, decoded at tile size.
class _DeferredWhileFlinging extends StatefulWidget {
  const _DeferredWhileFlinging({required this.height, required this.child});

  /// The row's height: the sliver lets children size themselves, so a placeholder must
  /// take exactly the height the layout gave the row.
  final double height;
  final Widget child;

  @override
  State<_DeferredWhileFlinging> createState() => _DeferredWhileFlingingState();
}

class _DeferredWhileFlingingState extends State<_DeferredWhileFlinging> {
  bool _ready = false;

  @override
  Widget build(BuildContext context) {
    // Depending on the scrubbing flag rebuilds this row when the thumb stops.
    final scrubbing = TimelineScrubbing.of(context);
    if (_ready || !scrubbing) {
      _ready = true;
      return widget.child;
    }
    return SizedBox(height: widget.height);
  }
}

/// The contextual top bar while selecting: close, which clears the selection, and how
/// many are selected; over the content under the status bar.
class _SelectionCount extends ConsumerWidget {
  const _SelectionCount({required this.scope});

  final Scope scope;

  static const double height = minTouchTarget + Space.s;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(selectionProvider(scope)).length;
    return ColoredBox(
      color: context.palette.background,
      child: Padding(
        padding: EdgeInsets.only(top: MediaQuery.paddingOf(context).top),
        child: SizedBox(
          height: height,
          child: Row(
            children: [
              const SizedBox(width: Space.xs),
              IconButton(
                icon: const Icon(Icons.close),
                tooltip: SelectionStrings.clear,
                onPressed: ref.read(selectionProvider(scope).notifier).clear,
              ),
              const SizedBox(width: Space.xs),
              Text(SelectionStrings.count(count), style: Theme.of(context).textTheme.titleMedium),
            ],
          ),
        ),
      ),
    );
  }
}

/// The docked selection sheet: every action in one row, and what the selection holds.
/// Each action applies to the whole selection, then clears it.
class _SelectionSheet extends ConsumerWidget {
  const _SelectionSheet({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final summary = ref.watch(selectionSummaryProvider(scope)).value;
    final text = Theme.of(context).textTheme;
    final hidden = scope.kind == ScopeKind.hidden;
    final archived = scope.kind == ScopeKind.archived;
    final allFavorites = summary != null && summary.count > 0 && summary.favorites == summary.count;
    // Applies to what is selected now, then clears the selection.
    VoidCallback act(Future<void> Function(Set<String> ids) action) => () async {
      final selection = ref.read(selectionProvider(scope).notifier);
      await action(ref.read(selectionProvider(scope)));
      if (context.mounted) selection.clear();
    };
    return ActionSheet(
      actions: [
        if (!hidden) ...[
          IconAction(
            icon: Icons.share_outlined,
            label: SelectionStrings.share,
            onPressed: act((ids) => shareItems(context, ref, ids)),
          ),
          // Sets, not toggles (features 3.13): all favorites already, it unfavorites them.
          IconAction(
            icon: allFavorites ? Icons.heart_broken_outlined : Icons.favorite_border,
            label: allFavorites ? SelectionStrings.unfavorite : SelectionStrings.favorite,
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.favorite, on: !allFavorites)),
          ),
          IconAction(
            icon: Icons.library_add_outlined,
            label: SelectionStrings.addToAlbum,
            onPressed: act((ids) => addToAlbum(context, ref, ids)),
          ),
          if (scope.kind == ScopeKind.album)
            IconAction(
              icon: Icons.playlist_remove,
              label: SelectionStrings.removeFromAlbum,
              onPressed: act((ids) => removeFromAlbum(context, ref, scope.key!, ids)),
            ),
          IconAction(
            icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
            label: archived ? SelectionStrings.unarchive : SelectionStrings.archive,
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.archived, on: !archived)),
          ),
        ],
        IconAction(
          icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
          label: hidden ? SelectionStrings.unhide : SelectionStrings.hide,
          onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.hidden, on: !hidden)),
        ),
        if (!hidden)
          IconAction(
            icon: Icons.download_outlined,
            label: SelectionStrings.save,
            onPressed: act((ids) => saveItems(context, ref, ids)),
          ),
        IconAction(
          icon: Icons.build_outlined,
          label: SelectionStrings.repair,
          onPressed: () async {
            final selection = ref.read(selectionProvider(scope).notifier);
            await showRepairSheet(
              context,
              target: ItemsTarget(ref.read(selectionProvider(scope))),
              title: RepairStrings.repair,
            );
            if (context.mounted) selection.clear();
          },
        ),
      ],
      summary: summary == null
          ? const SizedBox.shrink()
          : Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(SelectionStrings.counts(summary), style: text.bodyLarge),
                Text(SelectionStrings.sizeAndDays(summary), style: text.bodyMedium),
              ],
            ),
    );
  }
}

/// One row of tiles; each shows its item once that item's month has loaded.
class _TileRow extends ConsumerWidget {
  const _TileRow({
    required this.scope,
    required this.layout,
    required this.first,
    required this.count,
    required this.thisYear,
  });

  final Scope scope;
  final TimelineLayout layout;
  final int first;
  final int count;
  final int thisYear;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final selection = ref.watch(selectionProvider(scope));
    final selecting = selection.isNotEmpty;
    final tiles = <Widget>[];
    // A row is within one segment, so its items walk forward through a few days at most.
    var (day, index) = layout.locate(first);
    for (var i = 0; i < count; i++, index++) {
      final number = first + i;
      while (index >= layout.days[day].count) {
        day++;
        index = 0;
      }
      final loaded = ref.watch(chunkProvider((scope, layout.chunks[layout.chunkOfDay[day]]))).value;
      final items = loaded?[layout.days[day].day];
      final item = items != null && index < items.length ? items[index] : null;
      if (tiles.isNotEmpty) tiles.add(const SizedBox(width: Space.gap));
      tiles.add(
        SizedBox.square(
          dimension: layout.tileExtent,
          child: item == null
              ? Semantics(
                  label: TimelineStrings.loading,
                  child: ColoredBox(color: context.palette.placeholder),
                )
              : Semantics(
                  // A screen reader's long press starts selecting, as a finger's does.
                  onLongPress: () => ref.read(selectionProvider(scope).notifier).toggle(item.id),
                  child: MediaTile(
                    image: item.thumbnailPath == null
                        ? null
                        : _thumbnail(item.thumbnailPath!, layout.tileExtent, context),
                    label: TimelineStrings.tile(
                      video: item.kind == MediaKind.video,
                      at: item.capturedAt,
                      thisYear: thisYear,
                    ),
                    badge: item.kind == MediaKind.video ? Icons.play_circle_outline : null,
                    // A length not read yet (0) shows nothing rather than "0:00".
                    duration: switch (item.duration) {
                      final d? when d > Duration.zero => TimelineStrings.duration(d),
                      _ => null,
                    },
                    favorite: item.isFavorite,
                    selecting: selecting,
                    selected: selection.contains(item.id),
                    heroTag: ViewerPage.heroTag(item.id),
                    // While selecting, a tap toggles; otherwise it opens the viewer there.
                    onTap: selecting
                        ? () => ref.read(selectionProvider(scope).notifier).toggle(item.id)
                        : () => context.push(Routes.viewerOf(item.id, number, scope)),
                  ),
                ),
        ),
      );
    }
    return Padding(
      padding: const EdgeInsets.only(bottom: Space.gap),
      child: Row(children: tiles),
    );
  }
}

/// A tile's thumbnail decoded at the tile's size, rounded up to 64 px so pinching between
/// column counts reuses decodes: a full-size decode per tile costs memory and frames.
ImageProvider _thumbnail(String path, double extent, BuildContext context) {
  final pixels = (extent * MediaQuery.devicePixelRatioOf(context) / 64).ceil() * 64;
  return ResizeImage(FileImage(File(path)), width: pixels, height: pixels, policy: ResizeImagePolicy.fit);
}

/// A fling during a fling adds up, so long
/// libraries cross quickly; small drags start sooner.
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

/// Slides [child] in from [from] (a fraction of its size) when it appears, and out when
/// it goes; nothing when there is none.
class _SlideIn extends StatelessWidget {
  const _SlideIn({required this.from, required this.child});

  final Offset from;
  final Widget? child;

  @override
  Widget build(BuildContext context) => AnimatedSwitcher(
    duration: Motion.normal,
    switchInCurve: Curves.easeOutCubic,
    switchOutCurve: Curves.easeInCubic,
    transitionBuilder: (child, animation) => SlideTransition(
      position: Tween(begin: from, end: Offset.zero).animate(animation),
      child: child,
    ),
    child: child ?? const SizedBox.shrink(),
  );
}
