// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollCacheExtent;

import '../common/nav_pill.dart';
import '../engine/engine_api.g.dart';
import '../viewer/viewer_page.dart';
import 'catalog_changes.dart';
import 'drag_select.dart';
import 'grid_pinch_zoom.dart';
import 'item_tile.dart';
import 'selection.dart';
import 'sliver_timeline.dart';
import 'thumbnail_queue.dart';
import 'timeline_items.dart';
import 'timeline_layout.dart';
import 'timeline_scrubber.dart';

/// All media by day of capture, newest first.
///
/// Only day sizes are fetched up front. Every group's height follows from its item
/// count, so the page works out which items are near the viewport and loads only
/// those; the grid scrolls and scrubs at full library size without loading every
/// item. Pinching changes the column count, and with it the grouping: by day while
/// tiles are large, by month as they shrink, then one unbroken grid.
///
/// The page itself rebuilds only when the layout changes. Each row follows its own
/// items and their selection, so items arriving or being selected rebuild just the
/// rows that show them.
class TimelinePage extends StatefulWidget {
  const TimelinePage({
    super.key,
    required this.api,
    required this.statusStream,
    this.active = true,
    this.onSelectingChanged,
  });

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  /// Whether the page is the shown tab. A hidden page stays built (to keep its scroll
  /// position) but must not report items as on screen: they would be downloaded.
  final bool active;

  /// Told when selecting starts and ends, so the page around it can give way to the
  /// selection's actions (the navigation pill hides while they show).
  final ValueChanged<bool>? onSelectingChanged;

  @override
  State<TimelinePage> createState() => _TimelinePageState();
}

class _TimelinePageState extends State<TimelinePage> {
  final _scroll = ScrollController();
  final _selection = Selection();
  late final _timeline = TimelineItems(widget.api);
  StreamSubscription<void>? _changes;
  StreamSubscription<StatusMessage>? _settings;

  /// The user's choice to group by day and month, from settings.
  bool _groupByDate = true;
  bool _selecting = false;

  /// Chosen by pinching, now or before (from settings); null for the default at the
  /// current width.
  int? _chosenColumns;
  TimelineLayout? _layout;
  ({double width, int columns, List<TimelineDay> days, bool groupByDate, double top, double bottom})? _layoutFor;
  List<({DateTime month, double offset})> _monthStarts = const [];

  /// Each day's end among all items (its count added to those before), for [_dateAt].
  List<int> _dayEnds = const [];

  /// What the page last built from, so changes elsewhere in the timeline leave it be.
  List<TimelineDay>? _shownDays;
  Object? _shownError;

  /// The scrubber is being dragged.
  bool _scrubbing = false;

  /// The timeline moves fast (a fling, or the scrubber dragged) and has not rested for
  /// [_settle]: only the items on screen load, none are reported as on screen, and
  /// tiles leave out their badges ([GridMotion]). Resting, even with a finger still on
  /// the scrubber, preloads around what is there.
  final _moving = ValueNotifier(false);

  /// Orders thumbnail decodes: on screen and top to bottom first.
  final _thumbnails = ThumbnailQueue();
  Timer? _settleTimer;

  /// The on-screen items last reported, so unchanged sets are not resent.
  ({int first, int end, int loaded})? _reported;

  /// Content within this distance of the viewport is loaded ahead of scrolling.
  static const _preloadDistance = 1500.0;

  /// Long enough that the pause as a finger lands for the next swipe does not count
  /// as resting: loading then, over items not loaded yet, rebuilt their rows in one
  /// heavy frame and the next swipe started with a hitch.
  static const _settle = Duration(milliseconds: 250);

  static double _headerExtent(TimelineHeader header) => switch (header) {
    TimelineHeader.none => 0,
    TimelineHeader.day => 36,
    TimelineHeader.month => 56,
    TimelineHeader.monthAndDay => 88,
  };

  @override
  void initState() {
    super.initState();
    _timeline.addListener(_onTimelineChanged);
    unawaited(_timeline.reload());
    _changes = catalogChanges(widget.statusStream).listen((_) => unawaited(_timeline.reload()));
    _settings = widget.statusStream.listen((status) {
      final columns = _chosenColumns ?? status.timelineColumns;
      if (status.groupByDate != _groupByDate || columns != _chosenColumns) {
        setState(() {
          _groupByDate = status.groupByDate;
          _chosenColumns = columns;
        });
      }
    });
    _selection.addListener(_onSelection);
  }

  void _onSelection() {
    final selecting = !_selection.isEmpty;
    if (selecting == _selecting) return;
    setState(() => _selecting = selecting);
    if (selecting) {
      widget.onSelectingChanged?.call(true);
    } else {
      // The navigation comes back once the actions have slid away.
      Future<void>.delayed(SlidingSelectionBar.duration, () {
        if (mounted && !_selecting) widget.onSelectingChanged?.call(false);
      });
    }
  }

  @override
  void didUpdateWidget(TimelinePage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active == oldWidget.active) return;
    _reported = null;
    if (widget.active) {
      WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
    } else {
      unawaited(widget.api.requestVisible(const []));
    }
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    unawaited(_settings?.cancel());
    _settleTimer?.cancel();
    _moving.dispose();
    _timeline.dispose();
    _selection.dispose();
    _scroll.dispose();
    super.dispose();
  }

  void _scrollBy(double delta) {
    if (!_scroll.hasClients) return;
    final position = _scroll.position;
    position.jumpTo((position.pixels + delta).clamp(0.0, position.maxScrollExtent));
  }

  /// Rebuilds when day sizes change; otherwise items arrived, which the rows show
  /// themselves, and only what is on screen needs reporting again.
  void _onTimelineChanged() {
    final days = _timeline.days;
    if (!identical(days, _shownDays) || (days == null && _timeline.error != _shownError)) {
      setState(() {
        _shownDays = days;
        _shownError = _timeline.error;
      });
    } else {
      _loadVisible();
    }
  }

  /// Column choices at [width]: never fewer than the thumbnails can fill sharply,
  /// so a tile is at most 1.25× the thumbnails' 320 px short side, and never tiles
  /// smaller than 48 px.
  ({int min, int initial, int max}) _columnRange(double width) {
    final pixels = width * MediaQuery.devicePixelRatioOf(context);
    final min = math.max(1, (pixels / (thumbnailShortSide * 1.25)).ceil());
    final initial = math.max(min, itemGridMetrics(width).columns);
    return (min: min, initial: initial, max: math.max(initial, (width / 48).floor()));
  }

  /// The layout for the page's size, columns, days and grouping, with room above for
  /// the status bar and below for the floating navigation; kept while those hold.
  TimelineLayout _layoutAt(
    double width,
    int columns,
    List<TimelineDay> days, {
    required double top,
    required double bottom,
  }) {
    final key = _layoutFor;
    final layout = _layout;
    if (layout != null &&
        key != null &&
        key.width == width &&
        key.columns == columns &&
        identical(key.days, days) &&
        key.groupByDate == _groupByDate &&
        key.top == top &&
        key.bottom == bottom) {
      return layout;
    }
    const spacing = 2.0;
    final tile = (width - spacing * (columns - 1)) / columns;
    final fresh = TimelineLayout(
      groupDays(days, _groupByDate ? TimelineGrouping.forTile(tile) : TimelineGrouping.none),
      width: width,
      columns: columns,
      headerExtent: _headerExtent,
      spacing: spacing,
      leading: top,
      trailing: bottom,
    );
    _layout = fresh;
    _layoutFor = (width: width, columns: columns, days: days, groupByDate: _groupByDate, top: top, bottom: bottom);
    _monthStarts = fresh.monthStarts(days);
    var total = 0;
    _dayEnds = [for (final day in days) total += day.count];
    WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
    return fresh;
  }

  /// The day of the first item at scroll [offset] (or of the group whose header is
  /// there), for the date pill.
  DateTime? _dateAt(double offset) {
    final layout = _layout;
    final days = _layoutFor?.days;
    if (layout == null || days == null || layout.itemCount == 0 || _dayEnds.length != days.length) return null;
    final onScreen = layout.itemRange(offset, offset + 1);
    final item = onScreen.end > onScreen.first ? onScreen.first : layout.segmentAtOffset(offset).firstItem;
    var low = 0;
    var high = _dayEnds.length - 1;
    while (low < high) {
      final middle = (low + high) >> 1;
      if (_dayEnds[middle] > item) {
        high = middle;
      } else {
        low = middle + 1;
      }
    }
    return days[low].date;
  }

  bool _onScrollUpdate(ScrollUpdateNotification notification) {
    if (notification.depth != 0 || !_scroll.hasClients) return false;
    if (_scrubbing || _scroll.position.recommendDeferredLoading(context)) {
      _moving.value = true;
      _settleTimer?.cancel();
      _settleTimer = Timer(_settle, () {
        _moving.value = false;
        _loadVisible();
      });
    }
    _loadVisible();
    return false;
  }

  /// Loads the items on screen and, once resting, those within [_preloadDistance] of
  /// it, and reports those on screen. During a fling only the screen loads, so its
  /// tiles fill in as they pass without a preload's work on every frame.
  void _loadVisible() {
    final layout = _layout;
    if (layout == null || layout.itemCount == 0 || !_scroll.hasClients) return;
    final position = _scroll.position;
    final top = position.pixels;
    final bottom = top + position.viewportDimension;
    final visible = layout.itemRange(top, bottom);
    _thumbnails.visible = visible;
    if (_moving.value) {
      // A fling shows what it passes; the scrubber jumps across months, so only where
      // it stops loads, not every month on the way.
      if (!_scrubbing) unawaited(_timeline.loadRange(visible.first, visible.end));
      return;
    }
    final near = layout.itemRange(math.max(0, top - _preloadDistance), bottom + _preloadDistance);
    unawaited(_timeline.loadRange(near.first, near.end));
    _reportVisible(layout, top, bottom);
  }

  /// Tells the engine which loaded items are on screen, so their previews come first.
  void _reportVisible(TimelineLayout layout, double top, double bottom) {
    if (!widget.active) return;
    final (:first, :end) = layout.itemRange(top, bottom);
    var loaded = 0;
    for (var i = first; i < end; i++) {
      if (_timeline.loadedAt(i) != null) loaded++;
    }
    final report = (first: first, end: end, loaded: loaded);
    if (report == _reported) return;
    _reported = report;
    unawaited(widget.api.requestVisible([for (var i = first; i < end; i++) ?_timeline.loadedAt(i)?.id]));
  }

  void _setScrubbing(bool scrubbing) {
    _scrubbing = scrubbing;
    if (!scrubbing) _loadVisible();
  }

  /// Changes the column count, keeping the first item on screen in place.
  void _setColumns(int columns) {
    final layout = _layout;
    final onScreen = layout == null || !_scroll.hasClients
        ? null
        : layout.itemRange(_scroll.offset, _scroll.offset + 1);
    setState(() => _chosenColumns = columns);
    unawaited(widget.api.setTimelineColumns(columns));
    if (onScreen == null || onScreen.end <= onScreen.first) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final layout = _layout;
      if (layout == null || !_scroll.hasClients || onScreen.first >= layout.itemCount) return;
      _scroll.jumpTo(layout.itemOffset(onScreen.first).clamp(0.0, _scroll.position.maxScrollExtent));
    });
  }

  /// Opens the item in the viewer over the whole timeline, or toggles it while selecting.
  void _open(int index) {
    final item = _timeline.loadedAt(index);
    if (item == null) return;
    if (!_selection.isEmpty) {
      _selection.toggle(item);
      return;
    }
    unawaited(
      Navigator.of(context).push(viewerRoute(ViewerPage(api: widget.api, items: _timeline, initialIndex: index))),
    );
  }

  @override
  Widget build(BuildContext context) {
    final days = _timeline.days;
    final error = _timeline.error;
    return ListenableBuilder(
      listenable: _selection,
      // Back clears a selection before it leaves the app.
      builder: (context, child) => PopScope(
        canPop: _selection.isEmpty,
        onPopInvokedWithResult: (didPop, _) {
          if (!didPop) _selection.clear();
        },
        child: child!,
      ),
      child: Builder(
        builder: (context) {
          final padding = MediaQuery.paddingOf(context);
          // Just below the status bar: headings carry their own space above their text,
          // where the row of pills (date, menu) floats while scrolling.
          final top = padding.top + 8;
          final bottom = NavPill.space + padding.bottom;
          final colors = Theme.of(context).colorScheme;
          return Scaffold(
            body: Stack(
              children: [
                switch (days) {
                  null when error != null => Center(child: Text('Could not load the timeline: $error')),
                  null => const Center(child: CircularProgressIndicator()),
                  [] => const _EmptyTimeline(),
                  _ => LayoutBuilder(
                    builder: (context, constraints) {
                      final range = _columnRange(constraints.maxWidth);
                      final columns = (_chosenColumns ?? range.initial).clamp(range.min, range.max);
                      final layout = _layoutAt(constraints.maxWidth, columns, days, top: top, bottom: bottom);
                      return GridPinchZoom(
                        columns: columns,
                        minColumns: range.min,
                        maxColumns: range.max,
                        onColumnsChanged: _setColumns,
                        controller: _scroll,
                        child: TimelineScrubber(
                          controller: _scroll,
                          months: _monthStarts,
                          extent: layout.extent,
                          onScrubbing: _setScrubbing,
                          dateAt: _dateAt,
                          topInset: padding.top,
                          bottomInset: bottom,
                          pinned: _selecting,
                          leading: _selecting ? _SelectedCount(selection: _selection) : null,
                          trailing: _TimelineMenu(
                            groupByDate: _groupByDate,
                            onGroupByDate: (on) => unawaited(widget.api.setGroupByDate(on)),
                          ),
                          child: DragSelectRegion(
                            onStart: (index) => _selection.startDrag(index, _timeline.loadedAt),
                            onEnter: _selection.dragTo,
                            onScroll: _scrollBy,
                            // Edges where dragging scrolls: just inside what floats over the grid.
                            topInset: padding.top + 56,
                            bottomInset: _selecting ? 140 + padding.bottom : bottom,
                            child: NotificationListener<ScrollUpdateNotification>(
                              onNotification: _onScrollUpdate,
                              child: GridMotion(
                                moving: _moving,
                                queue: _thumbnails,
                                child: CustomScrollView(
                                  controller: _scroll,
                                  physics: const _MomentumScrollPhysics(),
                                  // Rows two screens ahead are built (as Immich does), so once
                                  // the timeline rests their thumbnails decode before they
                                  // scroll into view.
                                  scrollCacheExtent: const ScrollCacheExtent.viewport(2),
                                  slivers: [
                                    SliverTimeline(
                                      layout: layout,
                                      delegate: SliverChildBuilderDelegate(
                                        (context, index) => _child(layout, index),
                                        childCount: layout.childCount,
                                        addAutomaticKeepAlives: false,
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        ),
                      );
                    },
                  ),
                },
                // No header: a soft fade keeps the status bar readable over photos.
                Positioned(
                  top: 0,
                  left: 0,
                  right: 0,
                  child: IgnorePointer(
                    child: Container(
                      height: padding.top + 16,
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          begin: Alignment.topCenter,
                          end: Alignment.bottomCenter,
                          colors: [colors.surface.withValues(alpha: 0.85), colors.surface.withValues(alpha: 0)],
                        ),
                      ),
                    ),
                  ),
                ),
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  child: SlidingSelectionBar(api: widget.api, selection: _selection, scope: const LibraryScope()),
                ),
              ],
            ),
          );
        },
      ),
    );
  }

  /// A group's header or a row of its tiles.
  Widget _child(TimelineLayout layout, int index) {
    final segment = layout.segmentOfChild(index);
    final row = index - segment.firstChild - 1;
    if (row < 0) {
      return _GroupHeader(group: layout.groups[segment.index], extent: segment.gridOffset - segment.startOffset);
    }
    final first = row * layout.columns;
    return _TimelineRow(
      timeline: _timeline,
      selection: _selection,
      first: segment.firstItem + first,
      count: math.min(layout.columns, segment.count - first),
      tileExtent: layout.tileExtent,
      spacing: layout.spacing,
      onOpen: _open,
    );
  }
}

/// The count of selected items with a way out, at the start of the top row while
/// selecting, as Google Photos shows it.
class _SelectedCount extends StatelessWidget {
  const _SelectedCount({required this.selection});

  final Selection selection;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Material(
      color: colors.surfaceContainerHigh,
      shape: const StadiumBorder(),
      elevation: 2,
      child: InkWell(
        customBorder: const StadiumBorder(),
        onTap: selection.clear,
        child: Container(
          height: topPillHeight,
          padding: const EdgeInsets.fromLTRB(10, 0, 14, 0),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(Icons.close_rounded, size: 18, semanticLabel: 'Clear selection'),
              const SizedBox(width: 8),
              ListenableBuilder(
                listenable: selection,
                builder: (context, _) => Text('${selection.length}', style: Theme.of(context).textTheme.titleSmall),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// The timeline's menu, at the end of the top row: grouping by date or not.
class _TimelineMenu extends StatelessWidget {
  const _TimelineMenu({required this.groupByDate, required this.onGroupByDate});

  final bool groupByDate;
  final ValueChanged<bool> onGroupByDate;

  @override
  Widget build(BuildContext context) => Material(
    color: Theme.of(context).colorScheme.surfaceContainerHigh,
    shape: const CircleBorder(),
    elevation: 2,
    child: PopupMenuButton<bool>(
      tooltip: 'Timeline options',
      // The plain glyph a size up: its dots read heavier, as Google Photos' do.
      iconSize: 22,
      padding: EdgeInsets.zero,
      constraints: const BoxConstraints(),
      // Shrink-wrapped: the default 48 px tap target made the circle larger than the pills.
      style: IconButton.styleFrom(
        minimumSize: const Size.square(topPillHeight),
        fixedSize: const Size.square(topPillHeight),
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
      ),
      icon: const Icon(Icons.more_vert),
      onSelected: onGroupByDate,
      itemBuilder: (context) => [
        CheckedPopupMenuItem(value: !groupByDate, checked: groupByDate, child: const Text('Group by date')),
      ],
    ),
  );
}

/// A group's header: the month in large type, the day beneath it, or both.
class _GroupHeader extends StatelessWidget {
  const _GroupHeader({required this.group, required this.extent});

  final TimelineGroup group;
  final double extent;

  @override
  Widget build(BuildContext context) {
    if (group.header == TimelineHeader.none) return SizedBox(height: extent);
    final localizations = MaterialLocalizations.of(context);
    final text = Theme.of(context).textTheme;
    final header = group.header;
    return SizedBox(
      height: extent,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 6),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.end,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (header == TimelineHeader.month || header == TimelineHeader.monthAndDay)
              Text(localizations.formatMonthYear(group.date), style: text.titleLarge),
            if (header == TimelineHeader.day || header == TimelineHeader.monthAndDay)
              Text(localizations.formatMediumDate(group.date), style: text.titleSmall),
          ],
        ),
      ),
    );
  }
}

/// One row of tiles: items [first] to [first] + [count]. Placeholders show until
/// they load.
///
/// The row listens to the timeline and the selection itself and rebuilds only when
/// one of its own items arrives or changes selection.
class _TimelineRow extends StatefulWidget {
  const _TimelineRow({
    required this.timeline,
    required this.selection,
    required this.first,
    required this.count,
    required this.tileExtent,
    required this.spacing,
    required this.onOpen,
  });

  final TimelineItems timeline;
  final Selection selection;
  final int first;
  final int count;
  final double tileExtent;
  final double spacing;

  /// Called with the tapped item's index.
  final ValueChanged<int> onOpen;

  @override
  State<_TimelineRow> createState() => _TimelineRowState();
}

class _TimelineRowState extends State<_TimelineRow> {
  late List<ItemMessage?> _items;
  late List<bool> _selected;

  /// Something is selected, so every tile shows its circle.
  late bool _selecting;

  @override
  void initState() {
    super.initState();
    _read();
    widget.timeline.addListener(_onChanged);
    widget.selection.addListener(_onChanged);
  }

  @override
  void didUpdateWidget(_TimelineRow oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.timeline, widget.timeline)) {
      oldWidget.timeline.removeListener(_onChanged);
      widget.timeline.addListener(_onChanged);
    }
    if (!identical(oldWidget.selection, widget.selection)) {
      oldWidget.selection.removeListener(_onChanged);
      widget.selection.addListener(_onChanged);
    }
    _read();
  }

  @override
  void dispose() {
    widget.timeline.removeListener(_onChanged);
    widget.selection.removeListener(_onChanged);
    super.dispose();
  }

  void _read() {
    _items = [for (var i = 0; i < widget.count; i++) widget.timeline.loadedAt(widget.first + i)];
    _selected = [for (final item in _items) item != null && widget.selection.contains(item.id)];
    _selecting = !widget.selection.isEmpty;
  }

  void _onChanged() {
    final items = _items;
    final selected = _selected;
    final selecting = _selecting;
    _read();
    if (selecting != _selecting) {
      setState(() {});
      return;
    }
    for (var i = 0; i < items.length; i++) {
      if (!identical(items[i], _items[i]) || selected[i] != _selected[i]) {
        setState(() {});
        return;
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: widget.tileExtent,
      child: Row(
        children: [
          for (var i = 0; i < _items.length; i++) ...[
            if (i > 0) SizedBox(width: widget.spacing),
            SizedBox(
              width: widget.tileExtent,
              child: ItemIndex(
                index: widget.first + i,
                child: ItemTile(
                  item: _items[i],
                  extent: widget.tileExtent,
                  selected: _selected[i],
                  selecting: _selecting,
                  order: widget.first + i,
                  onOpen: () => widget.onOpen(widget.first + i),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _EmptyTimeline extends StatelessWidget {
  const _EmptyTimeline();

  @override
  Widget build(BuildContext context) {
    return const Center(
      child: Padding(
        padding: EdgeInsets.all(32),
        child: Text(
          'No photos yet. Add a folder on the Library tab; photos appear here as it is indexed.',
          textAlign: TextAlign.center,
        ),
      ),
    );
  }
}

/// Android's scrolling, but a swipe during a fling adds to its speed instead of
/// starting from rest, as on iOS and in Google Photos; and a new drag mid-fling is
/// picked up after a smaller move. Both are Flutter's iOS physics' values.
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
