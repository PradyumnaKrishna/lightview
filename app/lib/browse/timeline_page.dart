// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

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

/// All media grouped by month of capture, newest first.
///
/// Only month sizes are fetched up front. Every month's height follows from its
/// item count, so the page works out which months are near the viewport and loads
/// only those; the grid scrolls and scrubs at full library size without loading
/// every item. Pinching changes the column count.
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
  ({double width, int columns, List<MonthMessage> months})? _layoutFor;

  /// While the scrubber is dragged, months passed through are neither loaded nor
  /// reported as on screen.
  bool _scrubbing = false;

  /// Item IDs last reported as on screen, so unchanged sets are not resent.
  String _visibleSignature = '';

  static const _headerHeight = 44.0;

  /// Content within this distance of the viewport is loaded ahead of scrolling.
  static const _preloadDistance = 1500.0;

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_loadVisible);
    _timeline.addListener(_onTimelineChanged);
    _selection.addListener(_onSelection);
    unawaited(_timeline.reload());
    _changes = catalogChanges(widget.statusStream).listen((_) => unawaited(_timeline.reload()));
  }

  @override
  void didUpdateWidget(TimelinePage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active == oldWidget.active) return;
    _visibleSignature = '';
    if (widget.active) {
      WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
    } else {
      unawaited(widget.api.requestVisible(const []));
    }
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    _timeline.dispose();
    _selection.dispose();
    _scroll.dispose();
    super.dispose();
  }

  void _onSelection() => setState(() {});

  void _scrollBy(AxisDirection direction) {
    if (!_scroll.hasClients) return;
    final position = _scroll.position;
    final step = direction == AxisDirection.down ? 40.0 : -40.0;
    position.jumpTo(math.max(0, math.min(position.maxScrollExtent, position.pixels + step)));
  }

  void _onTimelineChanged() {
    setState(() {});
    WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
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

  TimelineLayout _layoutAt(double width, int columns, List<MonthMessage> months) {
    final key = _layoutFor;
    if (_layout == null ||
        key == null ||
        key.width != width ||
        key.columns != columns ||
        !identical(key.months, months)) {
      _layout = TimelineLayout(
        [for (final month in months) month.count],
        width: width,
        columns: columns,
        headerExtent: _headerHeight,
      );
      _layoutFor = (width: width, columns: columns, months: months);
    }
    return _layout!;
  }

  /// Loads every month that intersects the viewport, widened by [_preloadDistance].
  void _loadVisible() {
    final months = _timeline.months;
    final layout = _layout;
    if (_scrubbing || months == null || layout == null || layout.segments.isEmpty || !_scroll.hasClients) return;
    final position = _scroll.position;
    final from = position.pixels - _preloadDistance;
    final to = position.pixels + position.viewportDimension + _preloadDistance;
    for (var i = layout.segmentAtOffset(math.max(0, from)).index; i < months.length; i++) {
      if (layout.segments[i].startOffset > to) break;
      unawaited(_timeline.load(months[i]));
    }
    _reportVisible(layout, position.pixels, position.pixels + position.viewportDimension);
  }

  /// Tells the engine which loaded items are on screen, so their previews come first.
  void _reportVisible(TimelineLayout layout, double top, double bottom) {
    if (!widget.active) return;
    final ids = <String>[];
    for (final index in layout.itemsBetween(top, bottom)) {
      final item = _timeline.loadedAt(index);
      if (item != null) ids.add(item.id);
    }
    final signature = ids.join(',');
    if (signature == _visibleSignature) return;
    _visibleSignature = signature;
    unawaited(widget.api.requestVisible(ids));
  }

  void _setScrubbing(bool scrubbing) {
    _scrubbing = scrubbing;
    if (!scrubbing) _loadVisible();
  }

  /// Changes the column count, keeping the first item on screen in place.
  void _setColumns(int columns) {
    final layout = _layout;
    final anchor = layout == null || !_scroll.hasClients
        ? null
        : layout.itemsBetween(_scroll.offset, _scroll.offset + 1).firstOrNull;
    setState(() => _chosenColumns = columns);
    if (anchor == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final layout = _layout;
      if (layout == null || !_scroll.hasClients || anchor >= layout.itemCount) return;
      _scroll.jumpTo(layout.itemOffset(anchor).clamp(0.0, _scroll.position.maxScrollExtent));
    });
  }

  @override
  Widget build(BuildContext context) {
    final months = _timeline.months;
    final error = _timeline.error;
    final selecting = !_selection.isEmpty;
    return PopScope(
      // Back clears a selection before it leaves the app.
      canPop: !selecting,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _selection.clear();
      },
      child: Scaffold(
        appBar: selecting ? selectionAppBar(context, _selection) : AppBar(title: const Text('Timeline')),
        bottomNavigationBar: selecting
            ? SelectionBar(api: widget.api, selection: _selection, scope: const LibraryScope())
            : null,
        body: switch (months) {
          null when error != null => Center(child: Text('Could not load the timeline: $error')),
          null => const Center(child: CircularProgressIndicator()),
          [] => const _EmptyTimeline(),
          _ => LayoutBuilder(
            builder: (context, constraints) {
              final range = _columnRange(constraints.maxWidth);
              final columns = (_chosenColumns ?? range.initial).clamp(range.min, range.max);
              final layout = _layoutAt(constraints.maxWidth, columns, months);
              WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
              return GridPinchZoom(
                columns: columns,
                minColumns: range.min,
                maxColumns: range.max,
                onColumnsChanged: _setColumns,
                child: TimelineScrubber(
                  controller: _scroll,
                  layout: layout,
                  months: [for (final month in months) DateTime(month.year, month.month)],
                  onScrubbing: _setScrubbing,
                  child: DragSelectRegion(
                    onStart: (index) => _selection.startDrag(index, _timeline.loadedAt),
                    onEnter: _selection.dragTo,
                    onScroll: _scrollBy,
                    child: CustomScrollView(
                      controller: _scroll,
                      slivers: [
                        SliverTimeline(
                          layout: layout,
                          delegate: SliverChildBuilderDelegate(
                            (context, index) => _child(context, layout, months, index),
                            childCount: layout.childCount,
                          ),
                        ),
                      ],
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

  /// One tile: opens the viewer over the whole timeline, or toggles while selecting.
  Widget _tile(ItemMessage? item, int index, double extent) => ItemTile(
    item: item,
    extent: extent,
    selected: item != null && _selection.contains(item.id),
    onOpen: item == null
        ? () {}
        : !_selection.isEmpty
        ? () => _selection.toggle(item)
        : () => Navigator.of(context).push(
            MaterialPageRoute<void>(
              builder: (_) => ViewerPage(api: widget.api, items: _timeline, initialIndex: index),
            ),
          ),
  );

  /// A month header or a row of tiles; tiles are placeholders until their month loads.
  Widget _child(BuildContext context, TimelineLayout layout, List<MonthMessage> months, int index) {
    final segment = layout.segmentOfChild(index);
    final month = months[segment.index];
    if (index == segment.firstChild) {
      final title = MaterialLocalizations.of(context).formatMonthYear(DateTime(month.year, month.month));
      return SizedBox(
        height: layout.headerExtent,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 8),
          child: Align(
            alignment: Alignment.bottomLeft,
            child: Text('$title · ${month.count}', style: Theme.of(context).textTheme.titleSmall),
          ),
        ),
      );
    }
    final items = _timeline.itemsOf(month);
    final first = (index - segment.firstChild - 1) * layout.columns;
    final end = math.min(segment.count, first + layout.columns);
    return SizedBox(
      height: layout.tileExtent,
      child: Row(
        children: [
          for (var i = first; i < end; i++) ...[
            if (i > first) SizedBox(width: layout.spacing),
            SizedBox(
              width: layout.tileExtent,
              child: ItemIndex(
                index: segment.firstItem + i,
                child: _tile(
                  items != null && i < items.length ? items[i] : null,
                  segment.firstItem + i,
                  layout.tileExtent,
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
