// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollCacheExtent;

import '../engine/engine_api.g.dart';
import '../viewer/viewer_page.dart';
import 'catalog_changes.dart';
import 'drag_select.dart';
import 'grid_pinch_zoom.dart';
import 'item_tile.dart';
import 'selection.dart';
import 'sliver_timeline.dart';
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
  const TimelinePage({super.key, required this.api, required this.statusStream, this.active = true});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  /// Whether the page is the shown tab. A hidden page stays built (to keep its scroll
  /// position) but must not report items as on screen: they would be downloaded.
  final bool active;

  @override
  State<TimelinePage> createState() => _TimelinePageState();
}

class _TimelinePageState extends State<TimelinePage> {
  final _scroll = ScrollController();
  final _selection = Selection();
  late final _timeline = TimelineItems(widget.api);
  StreamSubscription<void>? _changes;

  /// Chosen by pinching; null until then, for the default at the current width.
  int? _chosenColumns;
  TimelineLayout? _layout;
  ({double width, int columns, List<TimelineDay> days})? _layoutFor;
  List<({DateTime month, double offset})> _monthStarts = const [];

  /// Each day's end among all items (its count added to those before), for [_dateAt].
  List<int> _dayEnds = const [];

  /// What the page last built from, so changes elsewhere in the timeline leave it be.
  List<TimelineDay>? _shownDays;
  Object? _shownError;

  /// The scrubber is being dragged.
  bool _scrubbing = false;

  /// The timeline moves fast (a fling, or the scrubber dragged) and has not rested for
  /// [_settle]: items passed through are neither loaded nor reported as on screen.
  /// Resting, even with a finger still on the scrubber, loads what is there.
  bool _moving = false;
  Timer? _settleTimer;

  /// The on-screen items last reported, so unchanged sets are not resent.
  ({int first, int end, int loaded})? _reported;

  /// Content within this distance of the viewport is loaded ahead of scrolling.
  static const _preloadDistance = 1500.0;
  static const _settle = Duration(milliseconds: 100);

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
    _settleTimer?.cancel();
    _timeline.dispose();
    _selection.dispose();
    _scroll.dispose();
    super.dispose();
  }

  void _scrollBy(AxisDirection direction) {
    if (!_scroll.hasClients) return;
    final position = _scroll.position;
    final step = direction == AxisDirection.down ? 40.0 : -40.0;
    position.jumpTo(math.max(0, math.min(position.maxScrollExtent, position.pixels + step)));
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

  TimelineLayout _layoutAt(double width, int columns, List<TimelineDay> days) {
    final key = _layoutFor;
    final layout = _layout;
    if (layout != null && key != null && key.width == width && key.columns == columns && identical(key.days, days)) {
      return layout;
    }
    const spacing = 2.0;
    final tile = (width - spacing * (columns - 1)) / columns;
    final fresh = TimelineLayout(
      groupDays(days, TimelineGrouping.forTile(tile)),
      width: width,
      columns: columns,
      headerExtent: _headerExtent,
      spacing: spacing,
    );
    _layout = fresh;
    _layoutFor = (width: width, columns: columns, days: days);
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
      _moving = true;
      _settleTimer?.cancel();
      _settleTimer = Timer(_settle, () {
        _moving = false;
        _loadVisible();
      });
    }
    _loadVisible();
    return false;
  }

  /// Loads the items near the viewport, within [_preloadDistance], and reports those
  /// on screen.
  void _loadVisible() {
    final layout = _layout;
    if (_moving || layout == null || layout.itemCount == 0 || !_scroll.hasClients) return;
    final position = _scroll.position;
    final top = position.pixels;
    final bottom = top + position.viewportDimension;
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
      child: Scaffold(
        appBar: _TimelineAppBar(selection: _selection),
        bottomNavigationBar: ListenableBuilder(
          listenable: _selection,
          builder: (context, _) => _selection.isEmpty
              ? const SizedBox.shrink()
              : SelectionBar(api: widget.api, selection: _selection, scope: const LibraryScope()),
        ),
        body: switch (days) {
          null when error != null => Center(child: Text('Could not load the timeline: $error')),
          null => const Center(child: CircularProgressIndicator()),
          [] => const _EmptyTimeline(),
          _ => LayoutBuilder(
            builder: (context, constraints) {
              final range = _columnRange(constraints.maxWidth);
              final columns = (_chosenColumns ?? range.initial).clamp(range.min, range.max);
              final layout = _layoutAt(constraints.maxWidth, columns, days);
              return GridPinchZoom(
                columns: columns,
                minColumns: range.min,
                maxColumns: range.max,
                onColumnsChanged: _setColumns,
                child: TimelineScrubber(
                  controller: _scroll,
                  months: _monthStarts,
                  extent: layout.extent,
                  onScrubbing: _setScrubbing,
                  dateAt: _dateAt,
                  child: DragSelectRegion(
                    onStart: (index) => _selection.startDrag(index, _timeline.loadedAt),
                    onEnter: _selection.dragTo,
                    onScroll: _scrollBy,
                    child: NotificationListener<ScrollUpdateNotification>(
                      onNotification: _onScrollUpdate,
                      child: CustomScrollView(
                        controller: _scroll,
                        // Rows a screen ahead are built, so their thumbnails decode
                        // before they scroll into view.
                        scrollCacheExtent: const ScrollCacheExtent.viewport(1),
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
              );
            },
          ),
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

/// The title, or the selection's count and a way out while items are selected.
class _TimelineAppBar extends StatelessWidget implements PreferredSizeWidget {
  const _TimelineAppBar({required this.selection});

  final Selection selection;

  @override
  Size get preferredSize => const Size.fromHeight(kToolbarHeight);

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: selection,
    builder: (context, _) =>
        selection.isEmpty ? AppBar(title: const Text('Timeline')) : selectionAppBar(context, selection),
  );
}

/// A group's header: the month in large type, the day beneath it, or both.
class _GroupHeader extends StatelessWidget {
  const _GroupHeader({required this.group, required this.extent});

  final TimelineGroup group;
  final double extent;

  @override
  Widget build(BuildContext context) {
    if (group.header == TimelineHeader.none) return const SizedBox.shrink();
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
  }

  void _onChanged() {
    final items = _items;
    final selected = _selected;
    _read();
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
