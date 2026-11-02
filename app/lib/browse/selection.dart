// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../common/sharing.dart';
import '../common/toast.dart';
import '../engine/engine_api.g.dart';

/// Which page a selection is made on; it decides which actions apply.
sealed class SelectionScope {
  const SelectionScope();
}

/// The timeline, a folder, search results or Favorites.
class LibraryScope extends SelectionScope {
  const LibraryScope();
}

class ArchiveScope extends SelectionScope {
  const ArchiveScope();
}

class HiddenScope extends SelectionScope {
  const HiddenScope();
}

class AlbumScope extends SelectionScope {
  const AlbumScope(this.albumId);

  final String albumId;
}

/// The items selected on one page, in the order they were selected.
///
/// A long press starts a drag that selects (or, starting on a selected item,
/// deselects) every item between the first and the one under the finger.
class Selection extends ChangeNotifier {
  final _items = <String, ItemMessage>{};

  /// What was selected when the current drag began, and what the drag does.
  Map<String, ItemMessage>? _beforeDrag;
  int _anchor = 0;
  bool _dragSelects = true;
  ItemMessage? Function(int index)? _itemAt;

  bool get isEmpty => _items.isEmpty;
  int get length => _items.length;
  List<ItemMessage> get items => List.unmodifiable(_items.values);
  bool contains(String id) => _items.containsKey(id);

  void toggle(ItemMessage item) {
    if (_items.remove(item.id) == null) _items[item.id] = item;
    notifyListeners();
  }

  void clear() {
    if (_items.isEmpty) return;
    _items.clear();
    notifyListeners();
  }

  /// Starts a drag at [index]; [itemAt] finds items by index (null while loading).
  void startDrag(int index, ItemMessage? Function(int index) itemAt) {
    final anchor = itemAt(index);
    if (anchor == null) return;
    _beforeDrag = Map.of(_items);
    _anchor = index;
    _itemAt = itemAt;
    _dragSelects = !_items.containsKey(anchor.id);
    dragTo(index);
  }

  /// Applies the drag to every item from its start to [index].
  void dragTo(int index) {
    final before = _beforeDrag;
    final itemAt = _itemAt;
    if (before == null || itemAt == null) return;
    _items
      ..clear()
      ..addAll(before);
    final (from, to) = index < _anchor ? (index, _anchor) : (_anchor, index);
    for (var i = from; i <= to; i++) {
      final item = itemAt(i);
      if (item == null) continue;
      if (_dragSelects) {
        _items[item.id] = item;
      } else {
        _items.remove(item.id);
      }
    }
    notifyListeners();
  }
}

/// The app bar shown while items are selected: how many, and a way out.
PreferredSizeWidget selectionAppBar(BuildContext context, Selection selection) => AppBar(
  leading: IconButton(tooltip: 'Clear selection', icon: const Icon(Icons.close), onPressed: selection.clear),
  title: Text('${selection.length} selected'),
);

/// The [SelectionBar] sliding up from the bottom as selecting starts and back down
/// as it ends; it takes no room while hidden.
class SlidingSelectionBar extends StatefulWidget {
  const SlidingSelectionBar({super.key, required this.api, required this.selection, required this.scope});

  final EngineHostApi api;
  final Selection selection;
  final SelectionScope scope;

  /// How long the sheet takes to slide in or out.
  static const duration = Duration(milliseconds: 250);

  @override
  State<SlidingSelectionBar> createState() => _SlidingSelectionBarState();
}

class _SlidingSelectionBarState extends State<SlidingSelectionBar> with SingleTickerProviderStateMixin {
  late final _slide = AnimationController(
    vsync: this,
    duration: SlidingSelectionBar.duration,
    value: widget.selection.isEmpty ? 0 : 1,
  );
  late final _curve = CurvedAnimation(parent: _slide, curve: Curves.easeOutCubic, reverseCurve: Curves.easeInCubic);

  @override
  void initState() {
    super.initState();
    widget.selection.addListener(_onSelection);
  }

  @override
  void dispose() {
    widget.selection.removeListener(_onSelection);
    _slide.dispose();
    super.dispose();
  }

  void _onSelection() {
    if (widget.selection.isEmpty) {
      _slide.reverse();
    } else {
      _slide.forward();
    }
  }

  @override
  Widget build(BuildContext context) => SizeTransition(
    sizeFactor: _curve,
    // The sheet's top shows first, so it rises from the bottom edge.
    alignment: Alignment.topCenter,
    child: SelectionBar(api: widget.api, selection: widget.selection, scope: widget.scope),
  );
}

/// Actions for the selected items, for the bottom of a page.
class SelectionBar extends StatelessWidget {
  const SelectionBar({super.key, required this.api, required this.selection, required this.scope});

  final EngineHostApi api;
  final Selection selection;
  final SelectionScope scope;

  // Rebuilt on every change to the selection, not only when the page rebuilds: the
  // timeline rebuilds only as selecting starts and ends, and the actions must apply
  // to everything selected since.
  @override
  Widget build(BuildContext context) =>
      ListenableBuilder(listenable: selection, builder: (context, _) => _sheet(context));

  Widget _sheet(BuildContext context) {
    final items = selection.items;
    final allFavorite = items.every((i) => i.isFavorite);
    final ids = [for (final i in items) i.id];
    final scope = this.scope;
    final colors = Theme.of(context).colorScheme;
    // A sheet rising from the bottom, as Google Photos shows its selection actions:
    // a handle, then the actions in a row that scrolls when they do not fit.
    return Container(
      margin: const EdgeInsets.symmetric(horizontal: 8),
      decoration: BoxDecoration(
        color: colors.surfaceContainerHigh,
        borderRadius: const BorderRadius.vertical(top: Radius.circular(24)),
      ),
      child: SafeArea(
        top: false,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Container(
              margin: const EdgeInsets.only(top: 10, bottom: 6),
              width: 32,
              height: 4,
              decoration: BoxDecoration(
                color: colors.onSurfaceVariant.withValues(alpha: 0.4),
                borderRadius: BorderRadius.circular(2),
              ),
            ),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.fromLTRB(8, 0, 8, 12),
              child: Row(
                children: [
                  // Hidden items are neither shared nor saved to Downloads, which other apps can read.
                  if (scope is! HiddenScope) ...[
                    _Action(
                      icon: Icons.share_outlined,
                      label: 'Share',
                      onPressed: () => shareItems(context, api, items),
                    ),
                    _Action(icon: Icons.download_rounded, label: 'Save', onPressed: () => _save(context, items)),
                  ],
                  if (scope is! HiddenScope)
                    _Action(
                      icon: allFavorite ? Icons.favorite : Icons.favorite_border,
                      label: allFavorite ? 'Unfavorite' : 'Favorite',
                      onPressed: () => _mark(
                        context,
                        ids,
                        MarkKind.favorite,
                        !allFavorite,
                        allFavorite ? 'Removed from favorites' : 'Added to favorites',
                      ),
                    ),
                  if (scope is AlbumScope) ...[
                    _Action(
                      icon: Icons.remove_circle_outline,
                      label: 'Remove',
                      onPressed: () => _removeFromAlbum(context, scope.albumId, ids),
                    ),
                    if (items.length == 1)
                      _Action(
                        icon: Icons.image_outlined,
                        label: 'Cover',
                        onPressed: () => _setCover(context, scope.albumId, ids.single),
                      ),
                  ] else if (scope is! HiddenScope)
                    _Action(
                      icon: Icons.library_add_outlined,
                      label: 'Album',
                      onPressed: () => _addToAlbum(context, ids),
                    ),
                  if (scope is HiddenScope)
                    _Action(
                      icon: Icons.visibility_outlined,
                      label: 'Unhide',
                      onPressed: () => _mark(context, ids, MarkKind.hidden, false, 'No longer hidden'),
                    )
                  else
                    _Action(
                      icon: Icons.visibility_off_outlined,
                      label: 'Hide',
                      onPressed: () => _mark(context, ids, MarkKind.hidden, true, 'Hidden'),
                    ),
                  // Last, at the far end, as in Google Photos.
                  if (scope is ArchiveScope)
                    _Action(
                      icon: Icons.unarchive_outlined,
                      label: 'Unarchive',
                      onPressed: () => _mark(context, ids, MarkKind.archived, false, 'Back in the timeline'),
                    )
                  else if (scope is! HiddenScope)
                    _Action(
                      icon: Icons.archive_outlined,
                      label: 'Archive',
                      onPressed: () => _mark(context, ids, MarkKind.archived, true, 'Archived'),
                    ),
                  _Action(icon: Icons.sync_rounded, label: 'Sync again', onPressed: () => _syncAgain(context, ids)),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// Saves each item's original to Downloads/Light View, one after another, saying
  /// how it went once all are done.
  Future<void> _save(BuildContext context, List<ItemMessage> items) async {
    final messenger = ScaffoldMessenger.of(context);
    showToast(context, items.length == 1 ? 'Saving the original…' : 'Saving ${items.length} originals…');
    var saved = 0;
    String? failure;
    for (final item in items) {
      final result = await api.saveOriginal(item.id);
      if (result.outcome == SaveOutcome.saved) {
        saved++;
      } else {
        failure ??= result.reason;
      }
    }
    selection.clear();
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          failure == null
              ? 'Saved $saved to Downloads/Light View'
              : 'Saved $saved of ${items.length} to Downloads/Light View; the rest failed: $failure',
        ),
      ),
    );
  }

  Future<void> _mark(BuildContext context, List<String> ids, MarkKind kind, bool on, String done) async {
    final messenger = ScaffoldMessenger.of(context);
    final result = await api.setMark(ids, kind, on);
    selection.clear();
    messenger.showSnackBar(SnackBar(content: Text(_summary(done, result.notReady.length))));
  }

  /// Reads the items again from the cloud: their details, then their previews.
  Future<void> _syncAgain(BuildContext context, List<String> ids) async {
    final messenger = ScaffoldMessenger.of(context);
    final synced = await api.syncAgain(ids);
    selection.clear();
    final left = ids.length - synced;
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          [
            if (synced > 0) synced == 1 ? 'Syncing 1 item again' : 'Syncing $synced items again',
            if (left > 0)
              left == 1 ? '1 ignored in Sync issues is left out' : '$left ignored in Sync issues are left out',
          ].join('. '),
        ),
      ),
    );
  }

  Future<void> _addToAlbum(BuildContext context, List<String> ids) async {
    final messenger = ScaffoldMessenger.of(context);
    final album = await pickAlbum(context, api);
    if (album == null) return;
    final result = await api.addToAlbum(album.id, ids);
    selection.clear();
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          result.outcome == AlbumOutcome.done
              ? _summary('Added to ${album.name}', result.notReady.length)
              : 'That album no longer exists.',
        ),
      ),
    );
  }

  Future<void> _removeFromAlbum(BuildContext context, String albumId, List<String> ids) async {
    final messenger = ScaffoldMessenger.of(context);
    final result = await api.removeFromAlbum(albumId, ids);
    selection.clear();
    messenger.showSnackBar(SnackBar(content: Text(_summary('Removed from the album', result.notReady.length))));
  }

  Future<void> _setCover(BuildContext context, String albumId, String id) async {
    final messenger = ScaffoldMessenger.of(context);
    final outcome = await api.setAlbumCover(albumId, id);
    selection.clear();
    messenger.showSnackBar(
      SnackBar(content: Text(outcome == AlbumOutcome.done ? 'Album cover set' : 'That item cannot be the cover yet.')),
    );
  }

  static String _summary(String done, int notReady) =>
      notReady == 0 ? done : '$done. $notReady still being indexed were left out; try again once indexing is done.';
}

class _Action extends StatelessWidget {
  const _Action({required this.icon, required this.label, required this.onPressed});

  final IconData icon;
  final String label;
  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SizedBox(
      width: 84,
      child: InkWell(
        onTap: onPressed,
        borderRadius: BorderRadius.circular(16),
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 10),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(icon, color: theme.colorScheme.onSurface),
              const SizedBox(height: 8),
              Text(label, style: theme.textTheme.labelLarge, textAlign: TextAlign.center, maxLines: 2),
            ],
          ),
        ),
      ),
    );
  }
}

/// Lets the user choose an album, or create one; null if they back out.
Future<AlbumMessage?> pickAlbum(BuildContext context, EngineHostApi api) async {
  final albums = await api.albums();
  if (!context.mounted) return null;
  final picked = await showModalBottomSheet<AlbumMessage?>(
    context: context,
    builder: (context) => SafeArea(
      child: ListView(
        shrinkWrap: true,
        children: [
          ListTile(
            leading: const Icon(Icons.add),
            title: const Text('New album'),
            onTap: () async {
              final created = await createAlbumDialog(context, api);
              if (context.mounted) Navigator.of(context).pop(created);
            },
          ),
          for (final album in albums)
            ListTile(
              leading: const Icon(Icons.photo_album_outlined),
              title: Text(album.name),
              subtitle: Text('${album.count}'),
              onTap: () => Navigator.of(context).pop(album),
            ),
        ],
      ),
    ),
  );
  return picked;
}

/// Asks for a name and creates the album; null if cancelled.
Future<AlbumMessage?> createAlbumDialog(BuildContext context, EngineHostApi api) async {
  final name = await askAlbumName(context, title: 'New album', action: 'Create');
  if (name == null) return null;
  final created = await api.createAlbum(name);
  final id = created.albumId;
  return id == null ? null : AlbumMessage(id: id, name: name.trim(), count: 0);
}

/// Asks for an album name (1–100 characters); null if cancelled.
Future<String?> askAlbumName(
  BuildContext context, {
  required String title,
  required String action,
  String initial = '',
}) {
  final controller = TextEditingController(text: initial);
  return showDialog<String>(
    context: context,
    builder: (context) => StatefulBuilder(
      builder: (context, setState) {
        final valid = controller.text.trim().isNotEmpty && controller.text.trim().length <= 100;
        return AlertDialog(
          title: Text(title),
          content: TextField(
            controller: controller,
            autofocus: true,
            maxLength: 100,
            decoration: const InputDecoration(labelText: 'Name'),
            onChanged: (_) => setState(() {}),
            onSubmitted: valid ? (text) => Navigator.of(context).pop(text) : null,
          ),
          actions: [
            TextButton(onPressed: () => Navigator.of(context).pop(), child: const Text('Cancel')),
            FilledButton(
              onPressed: valid ? () => Navigator.of(context).pop(controller.text) : null,
              child: Text(action),
            ),
          ],
        );
      },
    ),
  ).whenComplete(controller.dispose);
}
