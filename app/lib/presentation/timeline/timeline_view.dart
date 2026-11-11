// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollCacheExtent;
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/library_index.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../routing/routes.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../common_strings.dart';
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
import 'timeline_thumbnails.dart';

/// Every visible item by capture day, newest first.
///
/// Day counts load first and fix the whole layout ([TimelineLayout]), which one sliver
/// renders ([SliverTimeline]); items then load a month at a time as their rows show, so
/// 15,600 items cost only what is on screen.
class TimelineView extends ConsumerStatefulWidget {
  const TimelineView({
    super.key,
    this.scope = timelineScope,
    this.emptyTitle = 'No photos yet',
    this.emptyMessage = 'Add a folder on the Library tab to see your photos here.',
  });

  /// Whose items: the timeline, or a grid's scope.
  final Scope scope;

  /// What an empty scope says.
  final String emptyTitle;
  final String? emptyMessage;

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

  /// Orders thumbnail decodes: on screen first, from the edge the timeline moves towards.
  final _thumbnails = ThumbnailQueue();

  /// Items a month brought when it loaded again, which fade in.
  final _arrivals = _Arrivals();

  final _moving = ValueNotifier(false);
  Timer? _settleTimer;
  double _lastOffset = 0;

  /// Long enough that the pause as a finger lands for the next swipe does not count as
  /// resting, so badges do not flash between swipes.
  static const _settle = Duration(milliseconds: 250);

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_onScroll);
    // Items that leave the scope leave the selection.
    ref.listenManual(daysProvider(scope), (previous, next) {
      if ((previous?.value, next.value) case (final before?, final after?) when !identical(before, after)) {
        unawaited(_pruneSelection(before, after));
      }
    });
  }

  @override
  void dispose() {
    _settleTimer?.cancel();
    _moving.dispose();
    _hold?.cancel();
    _scroll.dispose();
    _scrubbing.dispose();
    super.dispose();
  }

  void _onScroll() {
    final position = _scroll.position;
    final delta = position.pixels - _lastOffset;
    _lastOffset = position.pixels;
    if (delta != 0) _thumbnails.forward = delta > 0;
    _trackVisible();
    if (position.recommendDeferredLoading(context)) {
      _moving.value = true;
      _settleTimer?.cancel();
      _settleTimer = Timer(_settle, () => _moving.value = false);
    }
  }

  /// Tells the thumbnail queue which items are on screen.
  void _trackVisible() {
    final layout = _layout;
    if (layout == null || layout.itemCount == 0 || !_scroll.hasClients) return;
    final position = _scroll.position;
    final top = position.pixels - MediaQuery.paddingOf(context).top;
    _thumbnails.visible = (
      first: layout.itemAt(0, top).$1,
      end: layout.itemAt(layout.width - 1, top + position.viewportDimension).$1 + 1,
    );
  }

  (int, int) _columnRange(double width, double pixelRatio) {
    final fewest = max(1, ((width + Space.gap) / (1.25 * 320 / pixelRatio + Space.gap)).ceil());
    return (fewest, max(fewest, ((width + Space.gap) / (48 + Space.gap)).floor()));
  }

  /// The layout for [index] at [width], made again only when something it depends on
  /// changes. Columns are those pinched this session, else those kept in [settings], else
  /// as many as keep tiles at most [TimelineView.defaultTile] (four on a phone, eight on a
  /// tablet).
  TimelineLayout _layoutFor(
    LibraryIndex index,
    double width,
    double textScale,
    (int, int) range,
    AppSettings? settings,
  ) {
    final layout = _layout;
    final columns = (_columns ?? settings?.timelineColumns ?? (width / (TimelineView.defaultTile + Space.gap)).ceil())
        .clamp(range.$1, range.$2);
    // Only the timeline groups as the user chose; other grids always do.
    final groupByDate = scope != timelineScope || (settings?.groupByDate ?? true);
    if (layout != null &&
        identical(layout.index, index) &&
        layout.width == width &&
        layout.columns == columns &&
        layout.groupByDate == groupByDate &&
        layout.textScale == textScale) {
      return layout;
    }
    // Rows build in this frame and ask for decodes in a microtask: know what is on
    // screen before then.
    scheduleMicrotask(_trackVisible);
    return _layout = TimelineLayout(
      index,
      columns: columns,
      width: width,
      groupByDate: groupByDate,
      textScale: textScale,
    );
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
    _lastOffset = position.pixels;
    _trackVisible();
    setState(() => _columns = columns);
    // Kept across launches.
    unawaited(ref.read(settingsClientProvider).updateSettings(SetTimelineColumns(columns)));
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

  void _dragCancel() {
    final drag = _drag;
    _drag = null;
    if (drag == null) return;
    // A range still loading from this drag must not land afterwards.
    _drags++;
    ref.read(selectionProvider(scope).notifier).apply(drag.base, const [], select: drag.select);
  }

  void _pinching(bool pinching) {
    if (pinching) _dragCancel();
    _hold?.cancel();
    _hold = pinching && _scroll.hasClients ? _scroll.position.hold(() => _hold = null) : null;
  }

  /// Drops selected items that left the scope when its days reload: an item archived or
  /// hidden elsewhere must not stay selected.
  ///
  /// Only a day whose signature moved, or which went, can have lost items, so only the
  /// months holding such days are read again, and only when a selected item was in one.
  /// The months' items before the change come from their loaded chunks; an item can only
  /// be selected from a loaded chunk, though one dropped from the cache since is not
  /// checked.
  Future<void> _pruneSelection(List<LibraryDay> before, List<LibraryDay> after) async {
    final selected = ref.read(selectionProvider(scope));
    if (selected.isEmpty) return;
    final now = {for (final d in after) d.day: d.signature};
    final changed = <DayChunk>{
      for (final d in before)
        if (now[d.day] != d.signature)
          (from: DateTime.utc(d.day.year, d.day.month), until: DateTime.utc(d.day.year, d.day.month + 1)),
    };
    final library = ref.read(libraryClientProvider);
    final gone = <String>{};
    for (final month in changed) {
      final chunk = chunkProvider((scope, month));
      if (!ref.exists(chunk)) continue;
      final were = {
        for (final items in ref.read(chunk).value?.values ?? const <List<MediaItem>>[])
          for (final item in items)
            if (selected.contains(item.id)) item.id,
      };
      if (were.isEmpty) continue;
      final still = {for (final item in await library.itemsBetween(scope, month.from, month.until)) item.id};
      gone.addAll(were.difference(still));
    }
    if (gone.isEmpty || !mounted) return;
    ref.read(selectionProvider(scope).notifier).drop(gone);
    // A drag under way recomputes from its base: the gone items must not come back.
    if (_drag case final drag?) _drag = (anchor: drag.anchor, select: drag.select, base: drag.base.difference(gone));
  }

  // Once shown, the grid stays: a refresh (the library changed) or a failed one keeps the
  // index shown until the next arrives, so the loading and error views come only before
  // the first.
  @override
  Widget build(BuildContext context) => switch (ref.watch(libraryIndexProvider(scope))) {
    AsyncValue(value: final index?) when index.itemCount == 0 => StateView.empty(
      icon: Icons.photo_outlined,
      title: widget.emptyTitle,
      message: widget.emptyMessage,
    ),
    AsyncValue(value: final index?) => LayoutBuilder(
      builder: (context, constraints) {
        final media = MediaQuery.of(context);
        final range = _columnRange(constraints.maxWidth, media.devicePixelRatio);
        final settings = ref.watch(settingsProvider).value;
        final layout = _layoutFor(index, constraints.maxWidth, media.textScaler.scale(1), range, settings);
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
                      trailing: scope == timelineScope ? _TimelineMenu(groupByDate: layout.groupByDate) : null,
                      pinned: selecting,
                      child: TimelineDragSelect(
                        controller: _scroll,
                        insets: EdgeInsets.only(
                          top: media.padding.top + (selecting ? Space.s + _SelectionCount.height : 0),
                          bottom: media.padding.bottom + sheet,
                        ),
                        onStart: _dragStart,
                        onMove: _dragMove,
                        onEnd: () => unawaited(_dragEnd()),
                        onCancel: _dragCancel,
                        child: _Moving(
                          notifier: _moving,
                          child: _Timeline(
                            scope: scope,
                            layout: layout,
                            controller: _scroll,
                            thumbnails: _thumbnails,
                            arrivals: _arrivals,
                          ),
                        ),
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
    AsyncError(:final error) => StateView.error(
      title: scope == timelineScope ? 'Could not load the timeline' : 'Could not load this page',
      message: formatReason(error),
      action: TextButton(
        onPressed: () => ref.invalidate(daysProvider(scope)),
        child: const Text(CommonStrings.tryAgain),
      ),
    ),
    _ => const StateView.loading(),
  };
}

class _Timeline extends StatelessWidget {
  const _Timeline({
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
  final _Arrivals arrivals;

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
                  return _PlaceholdersWhileScrubbing(
                    tileExtent: layout.tileExtent,
                    count: count,
                    child: _TileRow(
                      scope: scope,
                      layout: layout,
                      thumbnails: thumbnails,
                      arrivals: arrivals,
                      first: first,
                      count: count,
                      thisYear: thisYear,
                    ),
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
        padding: const EdgeInsets.fromLTRB(Space.m, 0, Space.m, 6),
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
/// and decodes only where it stops. Meanwhile the row draws [count] plain placeholder
/// tiles, so the grid never empties and the images fade in over
/// tiles already there. A fling shows real tiles all the way;
/// their thumbnails are small files on the phone, decoded at tile size.
class _PlaceholdersWhileScrubbing extends StatefulWidget {
  const _PlaceholdersWhileScrubbing({required this.tileExtent, required this.count, required this.child});

  final double tileExtent;
  final int count;
  final Widget child;

  @override
  State<_PlaceholdersWhileScrubbing> createState() => _PlaceholdersWhileScrubbingState();
}

class _PlaceholdersWhileScrubbingState extends State<_PlaceholdersWhileScrubbing> {
  bool _ready = false;

  @override
  Widget build(BuildContext context) {
    // Depending on the scrubbing flag rebuilds this row when the thumb stops.
    final scrubbing = TimelineScrubbing.of(context);
    if (_ready || !scrubbing) {
      _ready = true;
      return widget.child;
    }
    final tile = SizedBox.square(
      dimension: widget.tileExtent,
      child: ColoredBox(color: context.palette.placeholder),
    );
    // The sliver gives the row its height; tiles sit at its top, the gap below them.
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      spacing: Space.gap,
      children: List.filled(widget.count, tile),
    );
  }
}

/// "✕ N" floating at the top left while selecting, level with the date pill, as the
/// selection's count; tapping it clears the selection.
class _SelectionCount extends ConsumerWidget {
  const _SelectionCount({required this.scope});

  final Scope scope;

  static const double height = 36;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(selectionProvider(scope)).length;
    return Align(
      alignment: Alignment.topLeft,
      child: Padding(
        padding: EdgeInsets.fromLTRB(Space.m, MediaQuery.paddingOf(context).top + Space.s, 0, 0),
        child: Material(
          color: context.palette.raised,
          shape: const StadiumBorder(),
          elevation: 2,
          child: Tooltip(
            message: 'Clear selection',
            child: InkWell(
              customBorder: const StadiumBorder(),
              onTap: ref.read(selectionProvider(scope).notifier).clear,
              child: Container(
                height: height,
                padding: const EdgeInsets.fromLTRB(10, 0, 14, 0),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  spacing: Space.s,
                  children: [
                    const Icon(Icons.close_rounded, size: IconSizes.small),
                    Text(
                      '$count',
                      semanticsLabel: SelectionStrings.count(count),
                      style: Theme.of(context).textTheme.titleSmall,
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// The selection sheet: every action in one row, and a line
/// on what the selection holds. Each action applies to the whole selection, then clears it.
class _SelectionSheet extends ConsumerWidget {
  const _SelectionSheet({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final summary = ref.watch(selectionSummaryProvider(scope)).value;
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
        // Hidden items are neither shared nor saved to Downloads, which other apps can read.
        if (!hidden) ...[
          (
            icon: Icons.share_outlined,
            label: 'Share',
            onPressed: act((ids) => shareItems(context, ref, ids, originalBytes: summary?.bytes)),
          ),
          (icon: Icons.download_rounded, label: 'Save', onPressed: act((ids) => saveItems(context, ref, ids))),
          // Sets, not toggles (features 3.13): all favorites already, it unfavorites them.
          (
            icon: allFavorites ? Icons.favorite : Icons.favorite_border,
            label: allFavorites ? 'Unfavorite' : 'Favorite',
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.favorite, on: !allFavorites)),
          ),
          if (scope.kind == ScopeKind.album)
            (
              icon: Icons.remove_circle_outline,
              label: 'Remove',
              onPressed: act((ids) => removeFromAlbum(context, ref, scope.key!, ids)),
            )
          else
            (icon: Icons.library_add_outlined, label: 'Album', onPressed: act((ids) => addToAlbum(context, ref, ids))),
        ],
        (
          icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
          label: hidden ? 'Unhide' : 'Hide',
          onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.hidden, on: !hidden)),
        ),
        // Last but Repair, as in Google Photos.
        if (!hidden)
          (
            icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
            label: archived ? 'Unarchive' : 'Archive',
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.archived, on: !archived)),
          ),
        (
          icon: Icons.sync_rounded,
          label: 'Repair…',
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
      summary: summary == null ? null : SelectionStrings.summary(summary),
    );
  }
}

/// One row of tiles; each shows its item once that item's month has loaded.
///
/// Tiles are keyed by item, so when a month loads again an item that stayed in its place
/// keeps its tile as it was, and one that moved shows its cached thumbnail at once; only
/// items new to the month fade in ([_Arrivals]).
class _TileRow extends ConsumerWidget {
  const _TileRow({
    required this.scope,
    required this.layout,
    required this.thumbnails,
    required this.arrivals,
    required this.first,
    required this.count,
    required this.thisYear,
  });

  final Scope scope;
  final TimelineLayout layout;
  final ThumbnailQueue thumbnails;
  final _Arrivals arrivals;
  final int first;
  final int count;
  final int thisYear;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final selection = ref.watch(selectionProvider(scope));
    final selecting = selection.isNotEmpty;
    final moving = _Moving.of(context);
    final pixelRatio = MediaQuery.devicePixelRatioOf(context);
    final tiles = <Widget>[];
    // A row is within one segment, so its items walk forward through a few days at most.
    var (day, index) = layout.locate(first);
    for (var i = 0; i < count; i++, index++) {
      final number = first + i;
      while (index >= layout.days[day].count) {
        day++;
        index = 0;
      }
      final chunk = layout.chunks[layout.chunkOfDay[day]];
      final loaded = ref.watch(chunkProvider((scope, chunk))).value;
      if (loaded != null) arrivals.see(chunk, loaded);
      final items = loaded?[layout.days[day].day];
      final item = items != null && index < items.length ? items[index] : null;
      if (tiles.isNotEmpty) tiles.add(const SizedBox(width: Space.gap));
      tiles.add(
        SizedBox.square(
          dimension: layout.tileExtent,
          child: item == null
              ? Semantics(
                  label: 'Loading',
                  child: ColoredBox(color: context.palette.placeholder),
                )
              : _FadeIn(
                  key: ValueKey(item.id),
                  fresh: arrivals.take(item.id),
                  child: Semantics(
                    // A screen reader's long press starts selecting, as a finger's does.
                    onLongPress: () => ref.read(selectionProvider(scope).notifier).toggle(item.id),
                    child: QueuedThumbnail(
                      queue: thumbnails,
                      order: number,
                      image: tileThumbnail(item, layout.tileExtent, pixelRatio),
                      builder: (context, image, waiting) => MediaTile(
                        image: image,
                        waiting: waiting,
                        badges: !moving,
                        label: TimelineStrings.tile(
                          video: item.kind == MediaKind.video,
                          at: item.capturedAt,
                          thisYear: thisYear,
                        ),
                        video: item.kind == MediaKind.video,
                        // A length not read yet (0) shows nothing rather than "0:00".
                        duration: switch (item.duration) {
                          final d? when d > Duration.zero => TimelineStrings.duration(d),
                          _ => null,
                        },
                        // A Live Photo's video is its own item.
                        badge: item.isMotionPhoto
                            ? Icons.motion_photos_on_outlined
                            : item.isLivePhoto && item.kind != MediaKind.video
                            ? Icons.motion_photos_auto_outlined
                            : null,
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

/// The items each month brought since the grid last showed it: when a month loads again
/// (an item added, re-dated or let back in), its new items fade in once, while the
/// items that stayed show as they were. A month's first load brings nothing new: its
/// tiles replace placeholders, and their thumbnails fade in as they decode.
class _Arrivals {
  /// Each month's items as the grid last showed them.
  final _shown = <DayChunk, Map<DateTime, List<MediaItem>>>{};

  /// Items that arrived and have not faded in yet.
  final _fresh = <String>{};

  /// Notes [items], the month [chunk] as a row shows it; what is new since the last
  /// value shown becomes fresh. The same value again costs a comparison.
  void see(DayChunk chunk, Map<DateTime, List<MediaItem>> items) {
    final before = _shown[chunk];
    if (identical(before, items)) return;
    _shown[chunk] = items;
    if (before == null) return;
    final had = {
      for (final day in before.values)
        for (final item in day) item.id,
    };
    for (final day in items.values) {
      for (final item in day) {
        if (!had.contains(item.id)) _fresh.add(item.id);
      }
    }
  }

  /// Whether item [id] arrived and has not faded in; asking takes it, so it fades once.
  bool take(String id) => _fresh.remove(id);
}

/// Fades [child] in when it first shows, if [fresh]; otherwise, and when animations are
/// off, shows it as it is. Later builds keep what the first chose.
class _FadeIn extends StatefulWidget {
  const _FadeIn({super.key, required this.fresh, required this.child});

  final bool fresh;
  final Widget child;

  @override
  State<_FadeIn> createState() => _FadeInState();
}

class _FadeInState extends State<_FadeIn> with SingleTickerProviderStateMixin {
  late final AnimationController? _fade = widget.fresh
      ? AnimationController(vsync: this, duration: Motion.normal)
      : null;
  late final Animation<double>? _opacity = switch (_fade) {
    final fade? => CurvedAnimation(parent: fade, curve: Curves.easeOut),
    null => null,
  };

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final fade = _fade;
    if (fade == null || fade.isAnimating || fade.isCompleted) return;
    if (MediaQuery.disableAnimationsOf(context)) {
      fade.value = 1;
    } else {
      unawaited(fade.forward());
    }
  }

  @override
  void dispose() {
    _fade?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => switch (_opacity) {
    final opacity? => FadeTransition(opacity: opacity, child: widget.child),
    null => widget.child,
  };
}

/// The timeline's menu, at the end of the date pill's row:
/// grouping by date or not. Not modal: a touch anywhere else closes it and still scrolls,
/// where a popup route's barrier would hold the timeline still.
class _TimelineMenu extends ConsumerWidget {
  const _TimelineMenu({required this.groupByDate});

  final bool groupByDate;

  static const double size = 36;

  @override
  Widget build(BuildContext context, WidgetRef ref) => MenuAnchor(
    menuChildren: [
      CheckboxMenuButton(
        value: groupByDate,
        onChanged: (on) => unawaited(ref.read(settingsClientProvider).updateSettings(SetGroupByDate(on ?? false))),
        child: const Text('Group by date'),
      ),
    ],
    builder: (context, controller, _) => Material(
      color: context.palette.raised,
      shape: const CircleBorder(),
      elevation: 2,
      child: IconButton(
        tooltip: 'Timeline options',
        iconSize: 22,
        padding: EdgeInsets.zero,
        // Shrink-wrapped: the default 48 px target made the circle larger than the pills.
        style: IconButton.styleFrom(
          minimumSize: const Size.square(size),
          fixedSize: const Size.square(size),
          tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        ),
        icon: const Icon(Icons.more_vert),
        onPressed: () => controller.isOpen ? controller.close() : controller.open(),
      ),
    ),
  );
}

/// Whether the timeline flings fast: rows depend on it to leave out badges until it rests.
class _Moving extends InheritedNotifier<ValueNotifier<bool>> {
  const _Moving({required ValueNotifier<bool> super.notifier, required super.child});

  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<_Moving>()?.notifier?.value ?? false;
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
