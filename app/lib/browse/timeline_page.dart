// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../viewer/viewer_page.dart';
import 'catalog_changes.dart';
import 'item_tile.dart';

/// All media grouped by month of capture, newest first.
///
/// Only month sizes are fetched up front. Every month's height follows from its
/// item count, so the page works out which months are near the viewport and loads
/// only those; the grid scrolls and scrubs at full library size without loading
/// every item.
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
  List<MonthMessage>? _months;
  Object? _error;
  final _items = <String, List<ItemMessage>>{};
  final _loading = <String>{};
  final _reloadAfterLoad = <String>{};
  StreamSubscription<void>? _changes;

  /// Month top offsets and the content width they were computed for.
  List<double> _monthTops = const [];
  double _layoutWidth = 0;
  int _columns = 1;
  double _rowExtent = 1;

  /// Item IDs last reported as on screen, so unchanged sets are not resent.
  String _visibleSignature = '';

  static const _headerHeight = 44.0;

  /// Content within this distance of the viewport is loaded ahead of scrolling.
  static const _preloadDistance = 1500.0;

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_loadVisible);
    unawaited(_reload());
    _changes = catalogChanges(widget.statusStream).listen((_) => unawaited(_reload()));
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
    _scroll.dispose();
    super.dispose();
  }

  static String _key(MonthMessage m) => '${m.year}-${m.month}';

  /// Refreshes month sizes and any months already shown, keeping current tiles
  /// visible until replacements arrive.
  Future<void> _reload() async {
    try {
      final months = await widget.api.timelineMonths(null);
      if (!mounted) return;
      final keys = months.map(_key).toSet();
      setState(() {
        _months = months;
        _monthTops = const [];
        _error = null;
        _items.removeWhere((key, _) => !keys.contains(key));
      });
      for (final month in months.where((m) => _items.containsKey(_key(m)))) {
        unawaited(_load(month, force: true));
      }
    } catch (error) {
      if (mounted) setState(() => _error = error);
    }
  }

  /// Recomputes where each month starts for [width], mirroring [itemGridDelegate].
  void _layout(double width) {
    final months = _months ?? const [];
    final columns = (width / (itemGridDelegate.maxCrossAxisExtent + itemGridDelegate.crossAxisSpacing)).ceil();
    final tile = (width - itemGridDelegate.crossAxisSpacing * (columns - 1)) / columns;
    _columns = columns;
    _rowExtent = tile + itemGridDelegate.mainAxisSpacing;
    var top = 0.0;
    _monthTops = [
      for (final month in months)
        () {
          final start = top;
          final rows = (month.count / columns).ceil();
          top += _headerHeight + rows * tile + (rows - 1) * itemGridDelegate.mainAxisSpacing;
          return start;
        }(),
      top,
    ];
    _layoutWidth = width;
  }

  /// Loads every month that intersects the viewport, widened by [_preloadDistance].
  void _loadVisible() {
    final months = _months;
    if (months == null || _monthTops.length != months.length + 1 || !_scroll.hasClients) return;
    final position = _scroll.position;
    final from = position.pixels - _preloadDistance;
    final to = position.pixels + position.viewportDimension + _preloadDistance;
    for (var i = 0; i < months.length; i++) {
      if (_monthTops[i + 1] >= from && _monthTops[i] <= to) unawaited(_load(months[i]));
    }
    _reportVisible(position.pixels, position.pixels + position.viewportDimension);
  }

  /// Tells the engine which loaded items are on screen, so their previews come first.
  void _reportVisible(double top, double bottom) {
    if (!widget.active) return;
    final months = _months!;
    final ids = <String>[];
    for (var i = 0; i < months.length; i++) {
      final gridTop = _monthTops[i] + _headerHeight;
      if (_monthTops[i + 1] < top || gridTop > bottom) continue;
      final items = _items[_key(months[i])];
      if (items == null) continue;
      final firstRow = math.max(0, ((top - gridTop) / _rowExtent).floor());
      final lastRow = ((bottom - gridTop) / _rowExtent).ceil();
      final end = math.min(items.length, lastRow * _columns);
      for (var j = firstRow * _columns; j < end; j++) {
        ids.add(items[j].id);
      }
    }
    final signature = ids.join(',');
    if (signature == _visibleSignature) return;
    _visibleSignature = signature;
    unawaited(widget.api.requestVisible(ids));
  }

  /// Loads one month's items. A forced reload requested while that month is
  /// already loading runs again afterwards, so a catalog change is never missed.
  Future<void> _load(MonthMessage month, {bool force = false}) async {
    final key = _key(month);
    if (_loading.contains(key)) {
      if (force) _reloadAfterLoad.add(key);
      return;
    }
    if (!force && _items.containsKey(key)) return;
    _loading.add(key);
    try {
      final items = await widget.api.timelineMonth(month.year, month.month, null);
      if (mounted) {
        setState(() => _items[key] = items);
        WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
      }
    } finally {
      _loading.remove(key);
    }
    if (_reloadAfterLoad.remove(key) && mounted) await _load(month, force: true);
  }

  @override
  Widget build(BuildContext context) {
    final months = _months;
    return Scaffold(
      appBar: AppBar(title: const Text('Timeline')),
      body: switch (months) {
        null when _error != null => Center(child: Text('Could not load the timeline: $_error')),
        null => const Center(child: CircularProgressIndicator()),
        [] => const _EmptyTimeline(),
        _ => LayoutBuilder(
          builder: (context, constraints) {
            if (constraints.maxWidth != _layoutWidth || _monthTops.length != months.length + 1) {
              _layout(constraints.maxWidth);
            }
            WidgetsBinding.instance.addPostFrameCallback((_) => _loadVisible());
            return Scrollbar(
              controller: _scroll,
              interactive: true,
              thickness: 8,
              child: CustomScrollView(
                controller: _scroll,
                slivers: [for (final month in months) ..._monthSlivers(context, month)],
              ),
            );
          },
        ),
      },
    );
  }

  List<Widget> _monthSlivers(BuildContext context, MonthMessage month) {
    final items = _items[_key(month)];
    final title = MaterialLocalizations.of(context).formatMonthYear(DateTime(month.year, month.month));
    return [
      // Fixed height so month offsets can be computed without layout.
      SliverToBoxAdapter(
        child: SizedBox(
          height: _headerHeight,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 8),
            child: Align(
              alignment: Alignment.bottomLeft,
              child: Text('$title · ${month.count}', style: Theme.of(context).textTheme.titleSmall),
            ),
          ),
        ),
      ),
      // Tiles are placeholders until their month loads (see _loadVisible).
      SliverGrid(
        gridDelegate: itemGridDelegate,
        delegate: SliverChildBuilderDelegate(
          (context, index) => ItemTile(
            item: items != null && index < items.length ? items[index] : null,
            api: widget.api,
            onOpen: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => ViewerPage(api: widget.api, items: items!, initialIndex: index),
              ),
            ),
          ),
          childCount: month.count,
        ),
      ),
    ];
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
