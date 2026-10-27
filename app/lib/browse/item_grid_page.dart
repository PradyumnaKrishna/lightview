// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../viewer/viewer_page.dart';
import 'catalog_changes.dart';
import 'drag_select.dart';
import 'item_tile.dart';
import 'selection.dart';
import 'timeline_items.dart';

/// A list of items as a grid: a folder, Favorites, Archive, Hidden, an album or search
/// results. Reloads when indexing or the user's choices change it, reports the items
/// on screen so their previews come first, and selects with a long press and drag.
class ItemGridPage extends StatefulWidget {
  const ItemGridPage({
    super.key,
    required this.api,
    required this.statusStream,
    required this.title,
    required this.load,
    this.scope = const LibraryScope(),
    this.actions = const [],
    this.empty = 'Nothing here yet.',
    this.titleWidget,
    this.header,
  });

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final String title;

  /// Fetches the items, newest first; called again on every change.
  final Future<List<ItemMessage>> Function() load;
  final SelectionScope scope;

  /// App bar actions while nothing is selected.
  final List<Widget> actions;

  /// What an empty page says.
  final String empty;

  /// Shown in the app bar instead of [title] (the search field, say).
  final Widget? titleWidget;

  /// Shown above the grid (search filters, say).
  final Widget? header;

  @override
  State<ItemGridPage> createState() => _ItemGridPageState();
}

class _ItemGridPageState extends State<ItemGridPage> {
  final _scroll = ScrollController();
  final _selection = Selection();
  late Future<List<ItemMessage>> _items = _load();
  StreamSubscription<void>? _changes;
  List<ItemMessage> _loaded = const [];
  double _width = 0;
  String _visibleSignature = '';

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_reportVisible);
    _selection.addListener(_onSelection);
    _changes = catalogChanges(widget.statusStream).listen((_) {
      setState(() {
        _items = _load();
      });
    });
  }

  @override
  void dispose() {
    unawaited(_changes?.cancel());
    _scroll.dispose();
    _selection.dispose();
    unawaited(widget.api.requestVisible(const []));
    super.dispose();
  }

  void _onSelection() => setState(() {});

  Future<List<ItemMessage>> _load() async {
    final items = await widget.load();
    _loaded = items;
    // Items that left the list (unfavorited, say) leave the selection too.
    final ids = {for (final i in items) i.id};
    for (final item in _selection.items.where((i) => !ids.contains(i.id))) {
      _selection.toggle(item);
    }
    WidgetsBinding.instance.addPostFrameCallback((_) => _reportVisible());
    return items;
  }

  void _reportVisible() {
    if (!mounted || !_scroll.hasClients || _width == 0) return;
    final position = _scroll.position;
    final ids = visibleItemIds(_loaded, _width, position.pixels, position.pixels + position.viewportDimension);
    final signature = ids.join(',');
    if (signature == _visibleSignature) return;
    _visibleSignature = signature;
    unawaited(widget.api.requestVisible(ids));
  }

  void _scrollBy(AxisDirection direction) {
    if (!_scroll.hasClients) return;
    final position = _scroll.position;
    final step = direction == AxisDirection.down ? 40.0 : -40.0;
    position.jumpTo(math.max(0, math.min(position.maxScrollExtent, position.pixels + step)));
  }

  @override
  Widget build(BuildContext context) {
    final selecting = !_selection.isEmpty;
    return PopScope(
      // Back clears a selection before it leaves the page.
      canPop: !selecting,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _selection.clear();
      },
      child: Scaffold(
        appBar: selecting
            ? selectionAppBar(context, _selection)
            : AppBar(title: widget.titleWidget ?? Text(widget.title), actions: widget.actions),
        bottomNavigationBar: selecting
            ? SelectionBar(api: widget.api, selection: _selection, scope: widget.scope)
            : null,
        body: Column(
          children: [
            ?widget.header,
            Expanded(child: _grid()),
          ],
        ),
      ),
    );
  }

  Widget _grid() {
    final selecting = !_selection.isEmpty;
    return FutureBuilder<List<ItemMessage>>(
      future: _items,
      builder: (context, snapshot) {
        final items = snapshot.data ?? (snapshot.connectionState == ConnectionState.done ? null : _loadedOrNull);
        if (snapshot.hasError) return Center(child: Text('Could not load this page: ${snapshot.error}'));
        if (items == null) return const Center(child: CircularProgressIndicator());
        if (items.isEmpty) {
          return Center(
            child: Padding(
              padding: const EdgeInsets.all(32),
              child: Text(widget.empty, textAlign: TextAlign.center),
            ),
          );
        }
        return LayoutBuilder(
          builder: (context, constraints) {
            _width = constraints.maxWidth;
            return DragSelectRegion(
              onStart: (index) => _selection.startDrag(index, (i) => i < items.length ? items[i] : null),
              onEnter: _selection.dragTo,
              onScroll: _scrollBy,
              child: GridView.builder(
                controller: _scroll,
                gridDelegate: itemGridDelegate,
                itemCount: items.length,
                itemBuilder: (context, index) => ItemIndex(
                  index: index,
                  child: ItemTile(
                    item: items[index],
                    selected: _selection.contains(items[index].id),
                    onOpen: selecting
                        ? () => _selection.toggle(items[index])
                        : () => Navigator.of(context).push(
                            MaterialPageRoute<void>(
                              builder: (_) => ViewerPage(
                                api: widget.api,
                                items: ListViewerItems(items),
                                initialIndex: index,
                                scope: widget.scope,
                              ),
                            ),
                          ),
                  ),
                ),
              ),
            );
          },
        );
      },
    );
  }

  /// While a reload runs, the previous items stay on screen.
  List<ItemMessage>? get _loadedOrNull => _loaded.isEmpty ? null : _loaded;
}
