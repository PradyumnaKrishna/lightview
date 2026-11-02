// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:video_player/video_player.dart';

import '../browse/item_details_sheet.dart';
import '../browse/item_tile.dart';
import '../browse/selection.dart';
import '../browse/thumb_hash.dart';
import '../browse/timeline_items.dart';
import '../common/sharing.dart';
import '../common/toast.dart';
import '../engine/engine_api.g.dart';
import '../formatting.dart';

/// The route that opens [page], as Immich opens its viewer: the page fades in over
/// the grid while the tapped tile flies to its place ([itemHero]). The grid stays
/// drawn behind it, so a swipe down shows it through the fading background.
Route<void> viewerRoute(ViewerPage page) => PageRouteBuilder<void>(
  opaque: false,
  pageBuilder: (_, _, _) => page,
  transitionsBuilder: (_, animation, _, child) => FadeTransition(opacity: animation, child: child),
);

/// Full-screen viewer over [items], starting at [initialIndex]: swipe between items
/// (across months, which load as they are reached), pinch to zoom photos, play videos
/// and motion photos, swipe down to close and up for details, and tap to hide the bars.
///
/// Photos show their master preview (about 1440 px). Only the page the user settles
/// on is opened: opening one without a master downloads it once, counted but never
/// blocked by the daily budget, so pages swiped past are never fetched. Zoom stops a
/// little past the master's own resolution; **Original** (in the bottom bar, or
/// offered at full zoom) downloads the original and zooms on up to 4096 px. Motion
/// photos and Live Photos play from the motion icon in the top bar. **Share** sends
/// the master at once or the whole original, as the user picks each time.
class ViewerPage extends StatefulWidget {
  const ViewerPage({
    super.key,
    required this.api,
    required this.items,
    required this.initialIndex,
    this.scope = const LibraryScope(),
  });

  final EngineHostApi api;
  final ViewerItems items;
  final int initialIndex;

  /// The page it was opened from, which decides the menu: Unarchive on Archive, say.
  final SelectionScope scope;

  @override
  State<ViewerPage> createState() => _ViewerPageState();
}

/// What a vertical drag on the viewer turned out to be, decided by its first movement.
enum _DragIntent { undecided, dismiss, details }

class _ViewerPageState extends State<ViewerPage> {
  late final _pages = PageController(initialPage: widget.initialIndex);
  late int _index = widget.initialIndex;

  /// The page the viewer last came to rest on; only it is opened.
  late int _settled = widget.initialIndex;

  /// While a photo is zoomed in, drags pan it instead of changing page or closing.
  bool _zoomed = false;
  bool _chrome = true;

  _DragIntent _dragIntent = _DragIntent.undecided;
  Offset _drag = Offset.zero;
  bool _dragging = false;

  /// A downward drag past this closes the viewer; an upward one shows details.
  static const _dragThreshold = 75.0;

  /// The item whose motion plays; its page plays the clip while it is the one named.
  final _motionFor = ValueNotifier<String?>(null);

  /// Originals asked for, by item. The viewer owns them rather than the pages: a page
  /// rebuilt after being swiped away shows its original again, and the bottom bar
  /// knows which are on screen.
  final _originals = <String, Future<OriginalMessage>>{};

  /// Items whose original is on screen, and those still loading; a failed one may be
  /// asked for again.
  final _originalsShown = <String>{};
  final _originalsLoading = <String>{};

  /// Each item's details once loaded: its place for the title, and whether it is
  /// hidden or archived. Asked for as items come into view; see [_loadDetails].
  final _details = <String, ItemDetailsMessage>{};
  final _detailsAsked = <String>{};

  /// The item on screen. Indexing can add or remove items before it while the viewer
  /// is open, moving it to another position; the viewer follows it there.
  String? _shownId;

  /// The viewer's route, watched so the pages snap back as it starts closing.
  ModalRoute<void>? _route;

  /// Hide and archive changes not applied yet: item → mark → on. See [_toggleMark].
  final _pendingMarks = <String, Map<MarkKind, bool>>{};

  /// The item whose original is being fetched to share; its download shows in a pill.
  String? _sharingFor;

  @override
  void initState() {
    super.initState();
    widget.items.addListener(_onItems);
    _loadDetails();
  }

  @override
  void dispose() {
    widget.items.removeListener(_onItems);
    _route?.animation?.removeStatusListener(_onRouteStatus);
    _applyMarks();
    _pages.dispose();
    _motionFor.dispose();
    unawaited(SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge));
    super.dispose();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final route = ModalRoute.of(context) as ModalRoute<void>?;
    if (route == _route) return;
    _route?.animation?.removeStatusListener(_onRouteStatus);
    _route = route;
    route?.animation?.addStatusListener(_onRouteStatus);
  }

  /// Android's back gesture starts as a sideways swipe from the edge, which slides the
  /// pages part way before it becomes back. As the viewer starts closing, the pages
  /// snap to the one it shows, so only that photo flies back and no neighbour shows.
  void _onRouteStatus(AnimationStatus status) {
    if (status == AnimationStatus.reverse && _pages.hasClients && _pages.page != _index) {
      _pages.jumpToPage(_index);
    }
  }

  void _onItems() {
    _followShown();
    setState(() {});
    _loadDetails();
  }

  /// Moves to where the item on screen now is, if the items changed under it.
  void _followShown() {
    final id = _shownId;
    if (id == null || widget.items[_index]?.id == id) return;
    final moved = widget.items.indexOf(id);
    if (moved == null) return;
    _index = moved;
    _settled = moved;
    if (_pages.hasClients) _pages.jumpToPage(moved);
  }

  void _loadDetails() {
    final item = widget.items[_index];
    if (item != null) _shownId = item.id;
    if (item == null || !_detailsAsked.add(item.id)) return;
    unawaited(
      widget.api
          .itemDetails(item.id)
          .then(
            (details) {
              if (details != null && mounted) setState(() => _details[item.id] = details);
            },
            onError: (Object _) {
              _detailsAsked.remove(item.id); // asked again when next shown
            },
          ),
    );
  }

  void _toggleChrome() {
    setState(() => _chrome = !_chrome);
    unawaited(SystemChrome.setEnabledSystemUIMode(_chrome ? SystemUiMode.edgeToEdge : SystemUiMode.immersiveSticky));
  }

  Future<void> _toggleFavorite(ItemMessage item) async {
    final on = !item.isFavorite;
    final result = await widget.api.setMark([item.id], MarkKind.favorite, on);
    if (!mounted) return;
    if (result.notReady.isNotEmpty) {
      showToast(context, 'This item is still being indexed; try again soon.');
      return;
    }
    setState(() => item.isFavorite = on);
  }

  void _viewOriginal(String id) {
    if (_originalsShown.contains(id) || !_originalsLoading.add(id)) return;
    final original = widget.api.viewOriginal(id);
    setState(() {
      _originals[id] = original;
    });
    unawaited(
      original
          .then(
            (message) {
              if (message.outcome == OriginalOutcome.ready) _originalsShown.add(id);
            },
            onError: (Object _) {}, // the page shows the failure
          )
          .whenComplete(() {
            _originalsLoading.remove(id);
            if (mounted) setState(() {});
          }),
    );
  }

  /// Whether [item] is hidden or archived ([kind]), counting changes not yet applied.
  bool _isMarked(ItemMessage item, MarkKind kind) => _pendingMarks[item.id]?[kind] ?? _markedBefore(item.id, kind);

  /// Whether item [id] is hidden or archived ([kind]) in the catalog: from its
  /// details, or until they load, from the page it was opened from (Hidden, Archive).
  bool _markedBefore(String id, MarkKind kind) {
    final details = _details[id];
    return switch (kind) {
      MarkKind.hidden => details?.isHidden ?? widget.scope is HiddenScope,
      MarkKind.archived => details?.isArchived ?? widget.scope is ArchiveScope,
      _ => false,
    };
  }

  /// Hides or archives the item, or brings it back, staying on it: applied at once, the
  /// item would leave the list under the viewer, so it is applied when the viewer
  /// closes ([_applyMarks]); tapping again undoes it.
  void _toggleMark(ItemMessage item, MarkKind kind, {required String on, required String off}) {
    if (!item.markable) {
      showToast(context, 'This item is still being indexed; try again soon.');
      return;
    }
    final marked = !_isMarked(item, kind);
    setState(() => (_pendingMarks[item.id] ??= {})[kind] = marked);
    showToast(context, marked ? on : off, type: ToastType.success);
  }

  /// Applies hide and archive changes made in the viewer, as it closes.
  void _applyMarks() {
    final changes = <(MarkKind, bool), List<String>>{};
    _pendingMarks.forEach((id, marks) {
      marks.forEach((kind, on) {
        if (on != _markedBefore(id, kind)) (changes[(kind, on)] ??= []).add(id);
      });
    });
    changes.forEach((change, ids) => unawaited(widget.api.setMark(ids, change.$1, change.$2)));
  }

  Future<void> _addToAlbum(ItemMessage item) async {
    final album = await pickAlbum(context, widget.api);
    if (album == null) return;
    final result = await widget.api.addToAlbum(album.id, [item.id]);
    if (!mounted) return;
    if (result.notReady.isNotEmpty) {
      showToast(context, 'This item is still being indexed; try again soon.');
    } else if (result.outcome == AlbumOutcome.done) {
      showToast(context, 'Added to ${album.name}', type: ToastType.success);
    } else {
      showToast(context, 'That album no longer exists.', type: ToastType.error);
    }
  }

  Future<void> _save(ItemMessage item) async {
    showToast(context, 'Saving the original…');
    final result = await widget.api.saveOriginal(item.id);
    if (!mounted) return;
    switch (result.outcome) {
      case SaveOutcome.saved:
        showToast(context, 'Saved to ${result.where}', type: ToastType.success);
      case SaveOutcome.unavailable:
        showToast(context, 'The original cannot be read right now (${result.reason}).', type: ToastType.error);
      case SaveOutcome.failed:
        showToast(context, 'Could not save: ${result.reason}', type: ToastType.error);
    }
  }

  /// Shares the photo's preview at once, or its original after downloading it, as
  /// the user picks; the original's download shows in the pill meanwhile.
  Future<void> _share(ItemMessage item) => shareItems(
    context,
    widget.api,
    [item],
    preparingOriginals: (preparing) {
      if (mounted) setState(() => _sharingFor = preparing ? item.id : null);
    },
  );

  /// The top bar's actions, after Immich's viewer: motion, favorite, and a menu.
  List<Widget> _topActions(ItemMessage item, ThemeData appTheme) {
    final scope = widget.scope;
    final moves = !item.isVideo && (item.isMotionPhoto || item.isLivePhoto);
    return [
      if (moves)
        ValueListenableBuilder<String?>(
          valueListenable: _motionFor,
          builder: (context, playing, _) => IconButton(
            tooltip: playing == item.id ? 'Stop motion' : 'Play motion',
            icon: Icon(playing == item.id ? Icons.motion_photos_pause_outlined : Icons.play_circle_outline_rounded),
            onPressed: () => _motionFor.value = playing == item.id ? null : item.id,
          ),
        ),
      if (scope is! HiddenScope)
        IconButton(
          tooltip: item.isFavorite ? 'Unfavorite' : 'Favorite',
          icon: Icon(item.isFavorite ? Icons.favorite_rounded : Icons.favorite_border_rounded),
          onPressed: () => _toggleFavorite(item),
        ),
      // Immich's viewer menu: a rounded card in the app's own theme, not the viewer's.
      MenuAnchor(
        style: MenuStyle(
          backgroundColor: WidgetStatePropertyAll(appTheme.scaffoldBackgroundColor),
          surfaceTintColor: const WidgetStatePropertyAll(Colors.grey),
          elevation: const WidgetStatePropertyAll(4),
          shape: const WidgetStatePropertyAll(
            RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(12))),
          ),
          padding: const WidgetStatePropertyAll(EdgeInsets.symmetric(vertical: 6)),
        ),
        menuChildren: [
          Theme(
            data: appTheme,
            child: ConstrainedBox(
              constraints: const BoxConstraints(minWidth: 150),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  _MenuItem(icon: Icons.info_outline_rounded, label: 'Info', onPressed: _showDetails),
                  _MenuItem(icon: Icons.sync_rounded, label: 'Sync again', onPressed: () => _syncAgain(item)),
                  // Hidden items are neither added to albums nor saved to Downloads, which other apps can read.
                  if (scope is! HiddenScope) ...[
                    _MenuItem(icon: Icons.add_rounded, label: 'Add to album', onPressed: () => _addToAlbum(item)),
                    _MenuItem(icon: Icons.save_alt_rounded, label: 'Save', onPressed: () => _save(item)),
                  ],
                ],
              ),
            ),
          ),
        ],
        builder: (context, controller, _) => IconButton(
          tooltip: 'More',
          icon: const Icon(Icons.more_vert_rounded),
          onPressed: () => controller.isOpen ? controller.close() : controller.open(),
        ),
      ),
    ];
  }

  /// The bottom bar's labelled actions, after Immich's: share, hide, archive, and the
  /// original. Info is a pull up, or in the menu. Hidden items are not shared, as
  /// they are not saved.
  List<Widget> _bottomActions(ItemMessage item) {
    final scope = widget.scope;
    return [
      if (scope is! HiddenScope)
        _ColumnButton(icon: Icons.share_rounded, label: 'Share', onPressed: () => _share(item)),
      if (_isMarked(item, MarkKind.hidden))
        _ColumnButton(
          icon: Icons.visibility_outlined,
          label: 'Unhide',
          onPressed: () => _toggleMark(item, MarkKind.hidden, on: 'Hidden', off: 'No longer hidden'),
        )
      else
        _ColumnButton(
          icon: Icons.visibility_off_outlined,
          label: 'Hide',
          onPressed: () => _toggleMark(item, MarkKind.hidden, on: 'Hidden', off: 'No longer hidden'),
        ),
      if (scope is! HiddenScope)
        _isMarked(item, MarkKind.archived)
            ? _ColumnButton(
                icon: Icons.unarchive_outlined,
                label: 'Unarchive',
                onPressed: () => _toggleMark(item, MarkKind.archived, on: 'Archived', off: 'Back in the timeline'),
              )
            : _ColumnButton(
                icon: Icons.archive_outlined,
                label: 'Archive',
                onPressed: () => _toggleMark(item, MarkKind.archived, on: 'Archived', off: 'Back in the timeline'),
              ),
      if (!item.isVideo)
        _originalsShown.contains(item.id)
            ? _ColumnButton(
                icon: Icons.hd_rounded,
                label: 'Original',
                color: Theme.of(context).colorScheme.primary,
                onPressed: () {},
              )
            : _ColumnButton(icon: Icons.hd_outlined, label: 'Original', onPressed: () => _viewOriginal(item.id)),
    ];
  }

  /// Reads the item again from the cloud: its details, then its preview.
  Future<void> _syncAgain(ItemMessage item) async {
    final synced = await widget.api.syncAgain([item.id]);
    if (!mounted) return;
    showToast(
      context,
      synced == 0 ? 'It is ignored in Sync issues; stop ignoring it to sync it' : 'Syncing it again from the cloud',
    );
  }

  void _showDetails() {
    final item = widget.items[_index];
    if (item != null) unawaited(showItemDetails(context, widget.api, item.id));
  }

  bool _onPageScroll(ScrollNotification notification) {
    if (notification is ScrollEndNotification && notification.depth == 0) {
      final settled = _pages.page!.round();
      if (settled != _settled) setState(() => _settled = settled);
    }
    return false;
  }

  // Swipes down (close) and up (details) are followed from raw pointer events, not a
  // drag recognizer: a recognizer claimed the first finger as soon as it moved, and a
  // pinch whose second finger landed a moment later never reached the photo's zoom.
  // Pointers take no part in that contest, so the zoom always sees both fingers.

  /// Fingers down on the viewer.
  final _pointers = <int>{};

  /// Where the one finger down started, while a swipe may still begin.
  Offset? _swipeStart;

  /// Two fingers have been down since the first landed: the pages hold still.
  bool _pinching = false;

  void _onPointerDown(PointerDownEvent event) {
    _pointers.add(event.pointer);
    if (_pointers.length == 1) {
      _swipeStart = event.position;
    } else {
      _cancelSwipe(); // a second finger: it is a pinch
      // The pages may have taken the first finger as a swipe before this one landed:
      // they stop, and go back to the photo being zoomed.
      if (!_pinching) setState(() => _pinching = true);
      if (_pages.hasClients && _pages.page != _index.toDouble()) {
        unawaited(_pages.animateToPage(_index, duration: const Duration(milliseconds: 150), curve: Curves.easeOut));
      }
    }
  }

  void _onPointerMove(PointerMoveEvent event) {
    final start = _swipeStart;
    if (start == null || _zoomed || _pointers.length != 1) return;
    final moved = event.position - start;
    if (_dragIntent == _DragIntent.undecided) {
      if (moved.distance < kTouchSlop) return;
      // Mostly sideways: the pages' swipe.
      if (moved.dy.abs() <= moved.dx.abs()) {
        _swipeStart = null;
        return;
      }
      _dragIntent = moved.dy > 0 ? _DragIntent.dismiss : _DragIntent.details;
    }
    setState(() {
      _dragging = true;
      _drag = Offset(0, moved.dy);
    });
  }

  void _onPointerUp(PointerEvent event) {
    _pointers.remove(event.pointer);
    if (_pointers.isNotEmpty) return;
    if (_pinching) setState(() => _pinching = false);
    final swiping = _swipeStart != null && _dragIntent != _DragIntent.undecided;
    _swipeStart = null;
    if (swiping) _onDragEnd();
  }

  void _cancelSwipe() {
    _swipeStart = null;
    if (_dragIntent == _DragIntent.undecided && !_dragging) return;
    _dragIntent = _DragIntent.undecided;
    setState(() {
      _dragging = false;
      _drag = Offset.zero;
    });
  }

  void _onDragEnd() {
    final intent = _dragIntent;
    final distance = _drag.dy;
    _dragIntent = _DragIntent.undecided;
    setState(() {
      _dragging = false;
      _drag = Offset.zero;
    });
    if (intent == _DragIntent.dismiss && distance > _dragThreshold) {
      Navigator.of(context).pop();
    } else if (intent == _DragIntent.details && distance < -_dragThreshold) {
      _showDetails();
    }
  }

  @override
  Widget build(BuildContext context) {
    final item = widget.items[_index];
    // A downward drag shrinks the page by up to a fifth and fades the background.
    final down = _dragIntent == _DragIntent.dismiss ? math.max(0.0, _drag.dy) : 0.0;
    final shrink = (down / (MediaQuery.sizeOf(context).height * 0.5)).clamp(0.0, 0.2);
    final appTheme = Theme.of(context);
    return Theme(
      data: ThemeData.dark(useMaterial3: true),
      child: Scaffold(
        backgroundColor: Colors.black.withValues(alpha: 1 - shrink / 0.2),
        body: Stack(
          fit: StackFit.expand,
          children: [
            Listener(
              onPointerDown: _onPointerDown,
              onPointerMove: _onPointerMove,
              onPointerUp: _onPointerUp,
              onPointerCancel: _onPointerUp,
              child: GestureDetector(
                onTap: _toggleChrome,
                child: AnimatedContainer(
                  duration: _dragging ? Duration.zero : const Duration(milliseconds: 200),
                  curve: Curves.easeOut,
                  transformAlignment: Alignment.center,
                  transform: Matrix4.translationValues(0, down, 0)..scaleByDouble(1 - shrink, 1 - shrink, 1, 1),
                  child: NotificationListener<ScrollNotification>(
                    onNotification: _onPageScroll,
                    child: PageView.builder(
                      controller: _pages,
                      // Still while zoomed (drags pan the photo), pinching, and swiping down or up.
                      physics: _zoomed || _pinching || _dragIntent != _DragIntent.undecided
                          ? const NeverScrollableScrollPhysics()
                          : const PageScrollPhysics(),
                      itemCount: widget.items.length,
                      onPageChanged: (index) {
                        setState(() {
                          _index = index;
                          _zoomed = false;
                          _motionFor.value = null;
                        });
                        _loadDetails();
                      },
                      itemBuilder: (context, index) {
                        final item = widget.items[index];
                        if (item == null) return const Center(child: CircularProgressIndicator());
                        return _ViewerItem(
                          key: ValueKey(item.id),
                          api: widget.api,
                          item: item,
                          active: index == _settled,
                          current: index == _index,
                          original: _originals[item.id],
                          onViewOriginal: () => _viewOriginal(item.id),
                          motionFor: _motionFor,
                          onZoomChanged: (zoomed) {
                            if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
                          },
                        );
                      },
                    ),
                  ),
                ),
              ),
            ),
            if (item != null) ...[
              if (_sharingFor == item.id)
                Positioned(
                  bottom: 112,
                  left: 0,
                  right: 0,
                  child: Center(
                    child: _OriginalLoadingPill(api: widget.api, itemId: item.id),
                  ),
                ),
              Positioned(
                top: 0,
                left: 0,
                right: 0,
                child: _Bar(
                  visible: _chrome && down == 0,
                  top: true,
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      // As iOS Photos lays it out: a round back button, the place and
                      // date centred, and the actions together in a pill.
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                        child: SizedBox(
                          height: 44,
                          child: NavigationToolbar(
                            leading: _Matte(
                              child: IconButton(
                                tooltip: 'Back',
                                icon: const Icon(Icons.arrow_back_ios_new_rounded, size: 20),
                                onPressed: () => Navigator.of(context).pop(),
                              ),
                            ),
                            middle: _Title(item: item, place: _details[item.id]?.place),
                            trailing: _Matte(
                              child: Row(mainAxisSize: MainAxisSize.min, children: _topActions(item, appTheme)),
                            ),
                          ),
                        ),
                      ),
                      _DownloadBar(api: widget.api, itemId: item.id),
                    ],
                  ),
                ),
              ),
              Positioned(
                bottom: 0,
                left: 0,
                right: 0,
                child: _Bar(
                  visible: _chrome && down == 0,
                  top: false,
                  child: Row(mainAxisAlignment: MainAxisAlignment.spaceEvenly, children: _bottomActions(item)),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// One page: the item's thumbnail at once, then, once [active], what
/// [EngineHostApi.openItem] gives.
class _ViewerItem extends StatefulWidget {
  const _ViewerItem({
    super.key,
    required this.api,
    required this.item,
    required this.active,
    required this.current,
    required this.original,
    required this.onViewOriginal,
    required this.motionFor,
    required this.onZoomChanged,
  });

  final EngineHostApi api;
  final ItemMessage item;

  /// The original, once the user asked for it; the viewer keeps it.
  final Future<OriginalMessage>? original;
  final VoidCallback onViewOriginal;

  /// The item whose motion plays; the page plays its clip while it is its item.
  final ValueNotifier<String?> motionFor;

  /// Whether this is the page the viewer rests on. A page is opened the first time
  /// it becomes active and stays open after.
  final bool active;

  /// The page mostly on screen: only it flies to and from the grid. The back gesture
  /// starts as a sideways swipe, which brings a neighbour into view as the viewer
  /// closes, and every page built would otherwise fly back to its tile.
  final bool current;
  final ValueChanged<bool> onZoomChanged;

  @override
  State<_ViewerItem> createState() => _ViewerItemState();
}

/// What opening an item gave, checked once where it crosses the Pigeon bridge.
sealed class _Opened {
  const _Opened();

  factory _Opened.from(OpenItemMessage message) => switch (message.outcome) {
    OpenOutcome.photo => _Photo(
      message.masterPath!,
      message.width!,
      message.height!,
      message.motionClipUri,
      message.originalBytes,
    ),
    OpenOutcome.video => _Video(message.videoUri!, message.posterPath),
    OpenOutcome.undecodable => _Failed('This phone cannot display this file.\n${message.reason ?? ''}'),
    OpenOutcome.unavailable => _Failed(
      'The original cannot be read right now (${message.reason ?? 'unavailable'}).',
      canRetry: true,
    ),
    OpenOutcome.gone => const _Failed('This file is no longer in the library.'),
    OpenOutcome.waitingForWifi => const _Failed(
      'Mobile data is set to download nothing. Connect to Wi-Fi, or change it in Settings › Sync.',
      canRetry: true,
    ),
  };
}

class _Photo extends _Opened {
  const _Photo(this.masterPath, this.width, this.height, this.motionClipUri, this.originalBytes);

  final String masterPath;
  final int width;
  final int height;
  final String? motionClipUri;
  final int? originalBytes;
}

class _Video extends _Opened {
  const _Video(this.uri, this.posterPath);

  final String uri;
  final String? posterPath;
}

class _Failed extends _Opened {
  const _Failed(this.message, {this.canRetry = false});

  final String message;

  /// The failure may pass (offline, for example), so trying again makes sense.
  final bool canRetry;
}

class _ViewerItemState extends State<_ViewerItem> {
  /// Null until the page first becomes active.
  Future<_Opened>? _opened;

  /// The master is zoomed in as far as it goes and the original has more pixels, so
  /// the bottom pill offers it.
  bool _offerOriginal = false;

  @override
  void initState() {
    super.initState();
    if (widget.active) _opened = _open();
  }

  @override
  void didUpdateWidget(_ViewerItem oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && _opened == null) _opened = _open();
  }

  /// Zoomed in as far as the master goes: the pill offers the original, but only when
  /// its metadata says it has more pixels than the master (a small photo's master is
  /// already the whole photo). Zooming back out withdraws the offer.
  void _onAtLimit(bool atLimit, _Photo master) {
    final width = widget.item.width;
    final height = widget.item.height;
    final more =
        width != null && height != null && math.max(width, height) > math.max(master.width, master.height) * 1.1;
    final offer = atLimit && more && widget.original == null;
    if (offer != _offerOriginal) setState(() => _offerOriginal = offer);
  }

  Future<_Opened> _open() async => _Opened.from(await widget.api.openItem(widget.item.id));

  void _retry() => setState(() {
    _opened = _open();
  });

  @override
  Widget build(BuildContext context) {
    // HeroMode rather than leaving the hero out, so the page keeps its state (zoom,
    // video) when it stops or starts being the current one.
    return HeroMode(enabled: widget.current, child: itemHero(widget.item, _content()));
  }

  Widget _content() {
    return FutureBuilder<_Opened>(
      future: _opened,
      builder: (context, snapshot) {
        final opened = snapshot.data;
        if (opened == null) {
          return Stack(
            fit: StackFit.expand,
            children: [
              _Placeholder(item: widget.item),
              if (snapshot.hasError)
                _Notice('Could not open this item: ${snapshot.error}', onRetry: _retry)
              // A photo without a master downloads now (its progress shows under the top
              // bar); a kept one opens before this shows.
              else if (_opened != null)
                const Center(child: CircularProgressIndicator()),
            ],
          );
        }
        return switch (opened) {
          _Photo(:final motionClipUri) => FutureBuilder<OriginalMessage>(
            future: widget.original,
            builder: (context, original) => Stack(
              fit: StackFit.expand,
              children: [
                // One widget for the master and then the original, so the zoom and position
                // carry over: both fit the same box, so the same transform frames the same part.
                // The thumbnail lies under them inside the zoom, until the master fades in.
                switch (original.data) {
                  OriginalMessage(outcome: OriginalOutcome.ready, :final path?, :final width?, :final height?) =>
                    _ZoomablePhoto(
                      path: path,
                      width: width,
                      height: height,
                      placeholder: _Placeholder(item: widget.item, aspect: width / height),
                      onZoomChanged: widget.onZoomChanged,
                    ),
                  _ => _ZoomablePhoto(
                    path: opened.masterPath,
                    width: opened.width,
                    height: opened.height,
                    placeholder: _Placeholder(item: widget.item, aspect: opened.width / opened.height),
                    onZoomChanged: widget.onZoomChanged,
                    onAtLimit: (atLimit) => _onAtLimit(atLimit, opened),
                  ),
                },
                if (motionClipUri != null)
                  ValueListenableBuilder<String?>(
                    valueListenable: widget.motionFor,
                    builder: (context, playing, _) => playing == widget.item.id
                        ? _VideoView(
                            uri: motionClipUri,
                            autoplay: true,
                            onFinished: () => widget.motionFor.value = null,
                          )
                        : const SizedBox.shrink(),
                  ),
                // One small pill at the bottom centre: the offer, the download, or why it failed.
                Positioned(
                  bottom: 112,
                  left: 0,
                  right: 0,
                  child: Center(
                    child: AnimatedSwitcher(
                      duration: const Duration(milliseconds: 200),
                      child: switch (original) {
                        AsyncSnapshot(connectionState: ConnectionState.waiting) => _OriginalLoadingPill(
                          api: widget.api,
                          itemId: widget.item.id,
                        ),
                        AsyncSnapshot(data: OriginalMessage(:final outcome)) when outcome != OriginalOutcome.ready =>
                          _Pill(
                            icon: const Icon(Icons.error_outline, size: 18),
                            label: _originalFailure(original.data!),
                          ),
                        _ when _offerOriginal && widget.original == null => _Pill(
                          icon: const Icon(Icons.hd_outlined, size: 18),
                          label:
                              'View original'
                              '${opened.originalBytes == null ? '' : ' · ${formatBytes(opened.originalBytes!)}'}',
                          onTap: widget.onViewOriginal,
                        ),
                        _ => const SizedBox.shrink(),
                      },
                    ),
                  ),
                ),
              ],
            ),
          ),
          _Video(:final uri, :final posterPath) => _VideoView(uri: uri, posterPath: posterPath),
          _Failed(:final message, :final canRetry) => Stack(
            fit: StackFit.expand,
            children: [
              _Placeholder(item: widget.item),
              _Notice(message, onRetry: canRetry ? _retry : null),
            ],
          ),
        };
      },
    );
  }
}

String _originalFailure(OriginalMessage message) => switch (message.outcome) {
  OriginalOutcome.ready => '',
  OriginalOutcome.unavailable => 'The original cannot be read right now (${message.reason}).',
  OriginalOutcome.undecodable => 'This phone cannot decode the original.',
  OriginalOutcome.gone => 'This file is no longer in the library.',
  OriginalOutcome.waitingForWifi => 'Mobile data is set to download nothing; connect to Wi-Fi.',
};

/// A small pill over the photo at the bottom centre, in Immich's toast style: an icon
/// and a few words, tappable when [onTap] is set.
class _Pill extends StatelessWidget {
  const _Pill({required this.icon, required this.label, this.onTap});

  final Widget icon;
  final String label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) => ToastBox(icon: icon, onTap: onTap, child: Text(label));
}

/// The pill while the original loads: its download's bytes with a ring, from the
/// engine's activity, asked three times a second; then "Preparing" while it decodes.
class _OriginalLoadingPill extends StatefulWidget {
  const _OriginalLoadingPill({required this.api, required this.itemId});

  final EngineHostApi api;
  final String itemId;

  @override
  State<_OriginalLoadingPill> createState() => _OriginalLoadingPillState();
}

class _OriginalLoadingPillState extends State<_OriginalLoadingPill> {
  Timer? _timer;
  WorkItemMessage? _work;

  @override
  void initState() {
    super.initState();
    _timer = Timer.periodic(const Duration(milliseconds: 300), (_) => _poll());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _poll() async {
    final activity = await widget.api.activity();
    final work = activity.inFlight.where((w) => w.id == widget.itemId && w.stage == WorkStage.opening).firstOrNull;
    if (mounted) setState(() => _work = work);
  }

  @override
  Widget build(BuildContext context) {
    final work = _work;
    final total = work?.totalBytes;
    return _Pill(
      icon: SizedBox.square(
        dimension: 16,
        child: CircularProgressIndicator(
          strokeWidth: 2,
          value: work != null && total != null && total > 0 ? (work.bytesRead / total).clamp(0.0, 1.0) : null,
        ),
      ),
      label: switch (work) {
        null => 'Preparing original…',
        _ when total != null => 'Original · ${formatBytes(work.bytesRead)} of ${formatBytes(total)}',
        _ => 'Original · ${formatBytes(work.bytesRead)}',
      },
    );
  }
}

/// A thin progress bar while the engine downloads something the user opened for
/// [itemId] (the photo itself, or its original), from the engine's activity, asked
/// three times a second; nothing otherwise.
class _DownloadBar extends StatefulWidget {
  const _DownloadBar({required this.api, required this.itemId});

  final EngineHostApi api;
  final String itemId;

  @override
  State<_DownloadBar> createState() => _DownloadBarState();
}

class _DownloadBarState extends State<_DownloadBar> {
  Timer? _timer;
  WorkItemMessage? _work;

  @override
  void initState() {
    super.initState();
    _timer = Timer.periodic(const Duration(milliseconds: 300), (_) => _poll());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _poll() async {
    final activity = await widget.api.activity();
    final work = activity.inFlight.where((w) => w.id == widget.itemId && w.stage == WorkStage.opening).firstOrNull;
    if (mounted && (work != null || _work != null)) setState(() => _work = work);
  }

  @override
  Widget build(BuildContext context) {
    final work = _work;
    if (work == null) return const SizedBox(height: 3);
    final total = work.totalBytes;
    return Semantics(
      label: 'Downloading ${formatBytes(work.bytesRead)}${total == null ? '' : ' of ${formatBytes(total)}'}',
      child: LinearProgressIndicator(
        minHeight: 3,
        value: total != null && total > 0 ? (work.bytesRead / total).clamp(0.0, 1.0) : null,
      ),
    );
  }
}

/// A viewer bar over the photo, on a gradient into it, after Immich's: fades out with
/// the controls, and lets taps through while hidden.
class _Bar extends StatelessWidget {
  const _Bar({required this.visible, required this.top, required this.child});

  final bool visible;
  final bool top;
  final Widget child;

  @override
  Widget build(BuildContext context) => IgnorePointer(
    ignoring: !visible,
    child: AnimatedOpacity(
      opacity: visible ? 1 : 0,
      duration: const Duration(milliseconds: 150),
      child: DecoratedBox(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: top ? Alignment.topCenter : Alignment.bottomCenter,
            end: top ? Alignment.bottomCenter : Alignment.topCenter,
            colors: const [Colors.black54, Colors.black12, Colors.transparent],
          ),
        ),
        child: SafeArea(
          top: top,
          bottom: !top,
          child: Padding(
            padding: EdgeInsets.only(bottom: top ? 8 : 4, top: top ? 0 : 16),
            child: child,
          ),
        ),
      ),
    ),
  );
}

/// The capture date over its time, as the viewer's title; the file name is in Info.
/// The viewer's title, as iOS Photos has it: where the photo was taken over its date
/// and time, or without a place, the date over the time.
class _Title extends StatelessWidget {
  const _Title({required this.item, required this.place});

  final ItemMessage item;

  /// Where it was taken, e.g. "Panaji, Goa, India"; the title is its first part.
  final String? place;

  @override
  Widget build(BuildContext context) {
    // Wall-clock capture time, sent as millis read as UTC.
    final taken = DateTime.fromMillisecondsSinceEpoch(item.localDateTimeMillis, isUtc: true);
    final localizations = MaterialLocalizations.of(context);
    final text = Theme.of(context).textTheme;
    // "Fri, Aug 15"; earlier years say which.
    final date = taken.year == DateTime.now().year
        ? localizations.formatMediumDate(taken)
        : '${localizations.formatMediumDate(taken)}, ${localizations.formatYear(taken)}';
    final time = localizations.formatTimeOfDay(TimeOfDay.fromDateTime(taken));
    final city = place?.split(',').first.trim();
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          city ?? date,
          style: text.titleSmall?.copyWith(fontWeight: FontWeight.w600),
          overflow: TextOverflow.ellipsis,
        ),
        Text(
          city == null ? time : '$date · $time',
          style: text.labelSmall?.copyWith(color: Colors.white70),
          overflow: TextOverflow.ellipsis,
        ),
      ],
    );
  }
}

/// A soft charcoal pill over the photo for the header's buttons, with a light shadow
/// so it reads as a smooth, raised surface; a single button in it makes a circle.
class _Matte extends StatelessWidget {
  const _Matte({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) => Material(
    color: const Color(0xFF333333),
    elevation: 2,
    shadowColor: Colors.black,
    shape: const StadiumBorder(),
    clipBehavior: Clip.antiAlias,
    child: child,
  );
}

/// A labelled bottom-bar action in Immich's style: an icon over a short label, in a
/// rounded button about a quarter of the screen wide.
class _ColumnButton extends StatelessWidget {
  const _ColumnButton({required this.icon, required this.label, required this.onPressed, this.color});

  final IconData icon;
  final String label;
  final VoidCallback onPressed;

  /// The icon's and label's colour; white by default.
  final Color? color;

  @override
  Widget build(BuildContext context) => ConstrainedBox(
    constraints: const BoxConstraints(maxWidth: 90),
    child: MaterialButton(
      padding: const EdgeInsets.all(10),
      shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(20))),
      textColor: color ?? Colors.white,
      minWidth: MediaQuery.sizeOf(context).width / 4.5,
      onPressed: onPressed,
      child: Column(
        children: [
          Icon(icon, size: 24, color: color ?? Colors.white),
          const SizedBox(height: 8),
          Text(
            label,
            style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w500),
            maxLines: 3,
            textAlign: TextAlign.center,
          ),
        ],
      ),
    ),
  );
}

/// An item of the viewer's menu, as Immich draws them.
class _MenuItem extends StatelessWidget {
  const _MenuItem({required this.icon, required this.label, required this.onPressed});

  final IconData icon;
  final String label;
  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) => MenuItemButton(
    style: MenuItemButton.styleFrom(
      alignment: Alignment.centerLeft,
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
    ),
    leadingIcon: Icon(icon, size: 20),
    onPressed: onPressed,
    child: Text(label, style: const TextStyle(fontSize: 15)),
  );
}

/// The grid thumbnail (or its ThumbHash), scaled to fit, while the master loads. It
/// uses the grid's image provider, so a thumbnail already on screen shows at once.
///
/// It is laid out at the photo's own shape from its metadata: an embedded thumbnail
/// can be cropped differently from the photo, and fitted by its own shape it would
/// fill the screen, then shrink when the master arrives.
class _Placeholder extends StatelessWidget {
  const _Placeholder({required this.item, this.aspect});

  final ItemMessage item;

  /// The photo's shape when already known for sure (from its decoded preview);
  /// otherwise taken from its metadata, which a file's stale orientation tag can
  /// turn the wrong way.
  final double? aspect;

  @override
  Widget build(BuildContext context) {
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context));
    final hash = item.thumbHash;
    final image = thumbnail ?? (hash == null ? null : ThumbHashImage(hash));
    if (image == null) return const SizedBox.expand();
    final aspect = this.aspect ?? displayAspect(item);
    if (aspect == null) return Image(image: image, fit: BoxFit.contain, gaplessPlayback: true);
    return Center(
      child: AspectRatio(
        aspectRatio: aspect,
        child: Image(image: image, fit: BoxFit.cover, gaplessPlayback: true),
      ),
    );
  }
}

class _Notice extends StatelessWidget {
  const _Notice(this.message, {this.onRetry});

  final String message;

  /// Shown as a Retry button when set.
  final VoidCallback? onRetry;

  @override
  Widget build(BuildContext context) {
    final onRetry = this.onRetry;
    return Center(
      child: Container(
        margin: const EdgeInsets.all(24),
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(8)),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(message, textAlign: TextAlign.center),
            if (onRetry != null) ...[
              const SizedBox(height: 12),
              FilledButton.tonal(onPressed: onRetry, child: const Text('Retry')),
            ],
          ],
        ),
      ),
    );
  }
}

/// A photo with pinch and double-tap zoom, up to a little past 1:1 pixels.
class _ZoomablePhoto extends StatefulWidget {
  const _ZoomablePhoto({
    required this.path,
    required this.width,
    required this.height,
    required this.placeholder,
    required this.onZoomChanged,
    this.onAtLimit,
  });

  final String path;
  final int width;
  final int height;

  /// Shown under the photo until its first image fades in. It zooms with the photo:
  /// outside the zoom, it showed at the whole-photo size behind a zoomed one.
  final Widget placeholder;
  final ValueChanged<bool> onZoomChanged;

  /// Told whether the photo is zoomed as far as it goes, after each gesture.
  final ValueChanged<bool>? onAtLimit;

  @override
  State<_ZoomablePhoto> createState() => _ZoomablePhotoState();
}

class _ZoomablePhotoState extends State<_ZoomablePhoto> with SingleTickerProviderStateMixin {
  final _transform = TransformationController();
  late final _zoom = AnimationController(vsync: this, duration: const Duration(milliseconds: 250));
  Animation<Matrix4>? _zoomTween;
  TapDownDetails? _doubleTap;

  /// The zoom limit for the current layout, kept for the double-tap animation's end.
  double _maxScale = 1;

  /// An image has been painted. Changing [path] (the original replacing the master)
  /// resets the image's frame, which faded the master out until the original decoded,
  /// showing the thumbnail beneath; once painted, the old image stays until the new
  /// one's first frame (gapless) and only the first image fades in. Set while
  /// building, as the image reports its frames; it changes nothing on screen itself.
  bool _painted = false;

  /// The placeholder is gone, once the first image has faded in over it.
  bool _placeholderGone = false;

  @override
  void initState() {
    super.initState();
    _zoom.addListener(() => _transform.value = _zoomTween!.value);
    _zoom.addStatusListener((status) {
      if (status == AnimationStatus.completed) _settled();
    });
  }

  @override
  void dispose() {
    _zoom.dispose();
    _transform.dispose();
    super.dispose();
  }

  bool get _zoomed => _transform.value.getMaxScaleOnAxis() > 1.01;

  /// After a gesture or the double-tap animation: tells the page the zoom state, and
  /// whether the photo is zoomed in as far as it goes.
  void _settled() {
    setState(() {});
    widget.onZoomChanged(_zoomed);
    widget.onAtLimit?.call(_zoomed && _transform.value.getMaxScaleOnAxis() >= _maxScale * 0.95);
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        // Zoom on to where one image pixel covers 1.5 screen pixels, and at least 2.5×,
        // as Immich allows, even for a small photo.
        final dpr = MediaQuery.devicePixelRatioOf(context);
        final fitted = math.min(constraints.maxWidth / widget.width, constraints.maxHeight / widget.height) * dpr;
        _maxScale = math.max(2.5, 1.5 / fitted);
        final size = constraints.biggest;
        return GestureDetector(
          onDoubleTapDown: (details) => _doubleTap = details,
          onDoubleTap: _toggleZoom,
          child: RawGestureDetector(
            gestures: {
              _EagerScaleGestureRecognizer: GestureRecognizerFactoryWithHandlers<_EagerScaleGestureRecognizer>(
                _EagerScaleGestureRecognizer.new,
                (recognizer) {
                  recognizer.onStart = _onScaleStart;
                  recognizer.onUpdate = (details) => _onScaleUpdate(details, size);
                  recognizer.onEnd = (_) => _onScaleEnd();
                },
              ),
            },
            child: ClipRect(
              child: ValueListenableBuilder(
                valueListenable: _transform,
                builder: (context, matrix, child) => Transform(transform: matrix, child: child),
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    if (!_placeholderGone) widget.placeholder,
                    Image.file(
                      File(widget.path),
                      fit: BoxFit.contain,
                      gaplessPlayback: true,
                      frameBuilder: (context, child, frame, synchronous) {
                        final visible = synchronous || frame != null || _painted;
                        if ((synchronous || frame != null) && !_painted) {
                          _painted = true;
                          // Drop the placeholder once the fade has finished.
                          Future<void>.delayed(const Duration(milliseconds: 250), () {
                            if (mounted) setState(() => _placeholderGone = true);
                          });
                        }
                        return synchronous
                            ? child
                            : AnimatedOpacity(
                                opacity: visible ? 1 : 0,
                                duration: const Duration(milliseconds: 250),
                                curve: Curves.easeOut,
                                child: child,
                              );
                      },
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }

  /// The transform as a gesture started, and the point under its focal point in the
  /// photo's own coordinates, which stays under the fingers as they move.
  Matrix4 _gestureStart = Matrix4.identity();
  Offset _anchor = Offset.zero;

  /// The photo was zoomed as the gesture started: one finger then pans it; otherwise
  /// one finger is the pages' swipe, or the swipes down and up.
  bool _panning = false;

  void _onScaleStart(ScaleStartDetails details) {
    _zoom.stop();
    _gestureStart = _transform.value.clone();
    _anchor = MatrixUtils.transformPoint(Matrix4.inverted(_gestureStart), details.localFocalPoint);
    _panning = _zoomed;
  }

  void _onScaleUpdate(ScaleUpdateDetails details, Size size) {
    if (details.pointerCount < 2 && !_panning) return;
    final scale = (_gestureStart.getMaxScaleOnAxis() * details.scale).clamp(1.0, _maxScale);
    // Keep the photo covering the page: no edge pulled in past the page's.
    final dx = (details.localFocalPoint.dx - _anchor.dx * scale).clamp(size.width * (1 - scale), 0.0);
    final dy = (details.localFocalPoint.dy - _anchor.dy * scale).clamp(size.height * (1 - scale), 0.0);
    _transform.value = Matrix4.identity()
      ..translateByDouble(dx, dy, 0, 1)
      ..scaleByDouble(scale, scale, 1, 1);
  }

  void _onScaleEnd() {
    if (!_zoomed) _transform.value = Matrix4.identity();
    _settled();
  }

  /// Animates to 2.5× around the tapped point, or back to the whole photo.
  void _toggleZoom() {
    final Matrix4 target;
    if (_zoomed) {
      target = Matrix4.identity();
    } else {
      final at = _doubleTap?.localPosition ?? Offset.zero;
      final scale = math.min(2.5, _maxScale);
      target = Matrix4.identity()
        ..translateByDouble(-at.dx * (scale - 1), -at.dy * (scale - 1), 0, 1)
        ..scaleByDouble(scale, scale, 1, 1);
    }
    _zoomTween = Matrix4Tween(
      begin: _transform.value,
      end: target,
    ).animate(CurvedAnimation(parent: _zoom, curve: Curves.easeOutCubic));
    _zoom.forward(from: 0);
  }
}

/// Plays a video or motion clip from the engine's read-only content URI, with
/// play/pause and a seek bar. Seeking reads only the blocks near the target.
class _VideoView extends StatefulWidget {
  const _VideoView({required this.uri, this.posterPath, this.autoplay = false, this.onFinished});

  final String uri;
  final String? posterPath;
  final bool autoplay;

  /// Called when playback reaches the end (motion clips close themselves).
  final VoidCallback? onFinished;

  @override
  State<_VideoView> createState() => _VideoViewState();
}

class _VideoViewState extends State<_VideoView> {
  late final _controller = VideoPlayerController.contentUri(Uri.parse(widget.uri));
  Object? _error;
  bool _finished = false;

  @override
  void initState() {
    super.initState();
    _controller.addListener(_onChange);
    _controller.initialize().then((_) {
      if (!mounted) return;
      setState(() {});
      if (widget.autoplay) unawaited(_controller.play());
    }, onError: (Object error) => mounted ? setState(() => _error = error) : null);
  }

  void _onChange() {
    final value = _controller.value;
    if (!_finished && value.isInitialized && !value.isPlaying && value.position >= value.duration) {
      _finished = true;
      widget.onFinished?.call();
    }
    if (value.hasError && _error == null && mounted) setState(() => _error = value.errorDescription);
  }

  @override
  void dispose() {
    _controller.removeListener(_onChange);
    unawaited(_controller.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final value = _controller.value;
    final poster = widget.posterPath;
    return Stack(
      fit: StackFit.expand,
      children: [
        if (!value.isInitialized && poster != null) Image.file(File(poster), fit: BoxFit.contain),
        if (value.isInitialized)
          Center(
            child: AspectRatio(aspectRatio: value.aspectRatio, child: VideoPlayer(_controller)),
          ),
        if (_error != null)
          const _Notice('This video cannot be played right now. Check the connection and try again.')
        else if (!value.isInitialized)
          const Center(child: CircularProgressIndicator())
        else if (widget.onFinished == null)
          // Above the viewer's bottom bar.
          Positioned(left: 0, right: 0, bottom: 96, child: _VideoControls(controller: _controller)),
      ],
    );
  }
}

class _VideoControls extends StatelessWidget {
  const _VideoControls({required this.controller});

  final VideoPlayerController controller;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<VideoPlayerValue>(
      valueListenable: controller,
      builder: (context, value, _) => Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: Row(
          children: [
            IconButton(
              tooltip: value.isPlaying ? 'Pause' : 'Play',
              icon: Icon(value.isPlaying ? Icons.pause : Icons.play_arrow),
              onPressed: value.isPlaying ? controller.pause : controller.play,
            ),
            Text(formatDuration(value.position)),
            const SizedBox(width: 8),
            Expanded(
              child: Semantics(
                label: 'Seek',
                child: VideoProgressIndicator(controller, allowScrubbing: true, padding: const EdgeInsets.all(8)),
              ),
            ),
            const SizedBox(width: 8),
            Text(formatDuration(value.duration)),
          ],
        ),
      ),
    );
  }
}

/// Keeps following a pinch after the pages' swipe has taken the first finger: a second
/// finger landing a moment late still zooms the photo instead of sliding the pages.
class _EagerScaleGestureRecognizer extends ScaleGestureRecognizer {
  @override
  void rejectGesture(int pointer) => acceptGesture(pointer);
}
