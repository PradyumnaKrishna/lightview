// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_strings.dart';
import '../common_strings.dart';
import 'details/details_sheet.dart';
import 'viewer_state.dart';
import 'widgets/asset_page.dart';
import 'widgets/viewer_bars.dart';

/// One item at a time, full screen, swiping through the list it was opened from.
/// Laid out as Immich's asset viewer: this page owns paging, the
/// swipes and the bars; [AssetPage] draws one item; the bars and the details sheet are
/// widgets of their own.
///
/// The route names the item by [id]; [at] is where its list had it, newest first, and
/// where paging starts. If the list changes while open (indexing), the viewer stays on
/// the same item at its new place.
///
/// [ViewerPage.single] opens an item named outside any list (a problem file in Library
/// health): it shows that item alone, built from its details, with nothing to swipe to.
class ViewerPage extends ConsumerStatefulWidget {
  const ViewerPage({super.key, required this.id, required this.at, Scope this.scope = timelineScope});

  /// Item [id] alone; the viewer shows nothing if the library doesn't have it.
  const ViewerPage.single({super.key, required this.id}) : at = 0, scope = null;

  final String id;
  final int at;

  /// The list paged through: the timeline, or the grid it was opened from; null for
  /// [id] alone.
  final Scope? scope;

  /// How far a vertical swipe goes before it closes the viewer or opens the details.
  static const double swipe = 75;

  /// The [Hero] tag that flies item [id] between its grid tile and the viewer.
  static Object heroTag(String id) => 'item:$id';

  @override
  ConsumerState<ViewerPage> createState() => _ViewerPageState();
}

/// Which way a one-finger vertical swipe goes, decided by its first movement.
enum _Swipe { undecided, close, details }

class _ViewerPageState extends ConsumerState<ViewerPage> {
  late final _pages = PageController(initialPage: widget.at);

  late int _current = widget.at;

  late String? _shownId = widget.id;
  DateTime? _shownAt;

  bool _bars = true;
  bool _zoomed = false;

  /// Marks set here, applied when the viewer closes (features 3.12): applied at once, an
  /// item hidden, archived or unfavorited in Favorites would leave the list and the
  /// viewer would jump to the next one. The buttons show them at once, with Undo.
  final Map<(String, Mark), bool> _pending = {};

  /// What applying the marks on close changed, by mark and direction, so an Undo after
  /// close reverses exactly the items whose mark moved.
  final Map<(Mark, bool), Future<Set<String>>> _applied = {};

  /// Read in [initState]: the marks are applied in [dispose], where providers can't be read.
  late final ChoicesClient _choices;

  ModalRoute<void>? _route;

  @override
  void initState() {
    super.initState();
    _choices = ref.read(choicesClientProvider);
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

  @override
  void dispose() {
    _route?.animation?.removeStatusListener(_onRouteStatus);
    final byChange = <(Mark, bool), Set<String>>{};
    for (final MapEntry(key: (id, mark), value: on) in _pending.entries) {
      byChange.putIfAbsent((mark, on), () => {}).add(id);
    }
    for (final MapEntry(key: (mark, on), value: ids) in byChange.entries) {
      _applied[(mark, on)] = _choices.setMark(ids, mark, on: on).then((r) => r.changed);
    }
    _pages.dispose();
    unawaited(SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge));
    super.dispose();
  }

  /// Android's back gesture starts as a sideways swipe from the edge, which slides the
  /// pages part way before it becomes back. As the viewer starts closing, the pages snap
  /// to the one shown, so only that photo flies back and no neighbour shows.
  void _onRouteStatus(AnimationStatus status) {
    if (status == AnimationStatus.reverse && _pages.hasClients && _pages.page != _current) {
      _pages.jumpToPage(_current);
    }
  }

  bool _marked(MediaItem item, Mark mark) =>
      _pending[(item.id, mark)] ??
      switch (mark) {
        Mark.favorite => item.isFavorite,
        Mark.hidden => ref.read(itemDetailsProvider(item.id)).value?.isHidden ?? widget.scope?.kind == ScopeKind.hidden,
        Mark.archived =>
          ref.read(itemDetailsProvider(item.id)).value?.isArchived ?? widget.scope?.kind == ScopeKind.archived,
      };

  void _mark(MediaItem item, Mark mark, {required bool on}) {
    // Nothing keys a choice until its details are read.
    if (!item.isMarkable) return showToast(context, ChoiceStrings.notReady(1));
    setState(() => _pending[(item.id, mark)] = on);
    showToast(
      context,
      ChoiceStrings.marked(mark, on: on, count: 1),
      kind: ToastKind.success,
      action: (CommonStrings.undo, () => _undo(item, mark, on: on)),
    );
  }

  Future<void> _undo(MediaItem item, Mark mark, {required bool on}) async {
    if (mounted) return setState(() => _pending[(item.id, mark)] = !on);
    // Closed meanwhile: the mark went to the engine; reverse it only if it moved.
    final changed = await _applied[(mark, on)];
    if (changed != null && changed.contains(item.id)) await _choices.setMark({item.id}, mark, on: !on);
  }

  // --- Bars ---

  /// A tap shows or hides the bars, and the system's with them (immersive while hidden).
  void _toggleBars() {
    setState(() => _bars = !_bars);
    unawaited(SystemChrome.setEnabledSystemUIMode(_bars ? SystemUiMode.edgeToEdge : SystemUiMode.immersiveSticky));
  }

  void _showDetails() {
    final item = _itemAt(_current);
    if (item != null) unawaited(showItemDetails(context, item.id));
  }

  /// Item [number] of what the viewer pages through, once loaded; null until then.
  MediaItem? _itemAt(int number) {
    final scope = widget.scope;
    if (scope == null) return ref.watch(singleItemProvider(widget.id)).value;
    final index = ref.watch(libraryIndexProvider(scope)).value;
    return index == null || !index.contains(number) ? null : viewerItemAt(ref, scope, index, number);
  }

  // --- Swipes ---
  //
  // Swipes down (close) and up (details) are followed from raw pointer events, not a drag
  // recognizer: a recognizer claimed the first finger as soon as it moved, and a pinch
  // whose second finger landed a moment later never reached the photo's zoom. Pointers
  // take no part in that contest, so the zoom always sees both fingers.

  final _pointers = <int>{};

  /// Where the one finger down started, while a swipe may still begin.
  Offset? _swipeStart;
  _Swipe _swipe = _Swipe.undecided;

  /// Two fingers have been down since the first landed: the pages hold still.
  bool _pinching = false;

  /// How far a vertical swipe has come: down is positive.
  double _drag = 0;

  void _onPointerDown(PointerDownEvent event) {
    _pointers.add(event.pointer);
    if (_pointers.length == 1) {
      _swipeStart = event.position;
      return;
    }
    _cancelSwipe(); // a second finger: it is a pinch
    if (!_pinching) setState(() => _pinching = true);
    // The pages may have taken the first finger as a swipe before this one landed:
    // they go back to the photo being zoomed.
    if (_pages.hasClients && _pages.page != _current.toDouble()) {
      unawaited(_pages.animateToPage(_current, duration: Motion.fast, curve: Motion.standard));
    }
  }

  void _onPointerMove(PointerMoveEvent event) {
    final start = _swipeStart;
    if (start == null || _zoomed || _pointers.length != 1) return;
    final moved = event.position - start;
    if (_swipe == _Swipe.undecided) {
      if (moved.distance < kTouchSlop) return;
      // Mostly sideways: the pages' swipe.
      if (moved.dy.abs() <= moved.dx.abs()) {
        _swipeStart = null;
        return;
      }
      _swipe = moved.dy > 0 ? _Swipe.close : _Swipe.details;
    }
    setState(() => _drag = moved.dy);
  }

  void _onPointerUp(PointerEvent event) {
    _pointers.remove(event.pointer);
    if (_pointers.isNotEmpty) return;
    if (_pinching) setState(() => _pinching = false);
    final swiping = _swipeStart != null && _swipe != _Swipe.undecided;
    _swipeStart = null;
    if (swiping) _endSwipe();
  }

  void _cancelSwipe() {
    _swipeStart = null;
    if (_swipe == _Swipe.undecided && _drag == 0) return;
    setState(() {
      _swipe = _Swipe.undecided;
      _drag = 0;
    });
  }

  void _endSwipe() {
    final (swipe, drag) = (_swipe, _drag);
    if (swipe == _Swipe.close && drag > ViewerPage.swipe) {
      // Left where the finger let go, so the photo flies back to the grid from there.
      _swipe = _Swipe.undecided;
      Navigator.of(context).pop();
      return;
    }
    setState(() {
      _swipe = _Swipe.undecided;
      _drag = 0;
    });
    if (swipe == _Swipe.details && drag < -ViewerPage.swipe) _showDetails();
  }

  // --- Following the item ---

  /// Moves to where the item on screen now is, if the list changed under it: looks in
  /// the month on screen and the month it was taken in, whichever have loaded.
  void _follow(Scope scope, LibraryIndex index) {
    final shownId = _shownId;
    if (shownId == null || viewerItemAt(ref, scope, index, _current)?.id == shownId) return;
    final at = _shownAt;
    final chunks = {
      if (index.contains(_current)) index.chunkOf(_current),
      if (at != null) ...index.chunks.where((c) => !at.isBefore(c.from) && at.isBefore(c.until)),
    };
    for (final chunk in chunks) {
      final byDay = ref.read(chunkProvider((scope, chunk))).value;
      if (byDay == null) continue;
      for (final MapEntry(key: day, value: items) in byDay.entries) {
        final within = items.indexWhere((i) => i.id == shownId);
        final dayIndex = index.days.indexWhere((d) => d.day == day);
        if (within < 0 || dayIndex < 0) continue;
        final moved = index.startOf(dayIndex) + within;
        if (moved == _current) return;
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (!mounted) return;
          setState(() => _current = moved);
          if (_pages.hasClients) _pages.jumpToPage(moved);
        });
        return;
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final scope = widget.scope;
    final int count;
    if (scope == null) {
      final single = ref.watch(singleItemProvider(widget.id));
      if (single.isLoading && !single.hasValue) return const Scaffold(body: StateView.loading());
      count = single.value == null ? 0 : 1;
    } else {
      final index = ref.watch(libraryIndexProvider(scope)).value;
      if (index == null) return const Scaffold(body: StateView.loading());
      _follow(scope, index);
      count = index.itemCount;
    }
    if (_current < 0 || _current >= count) return const Scaffold(body: SizedBox.shrink());
    final item = _itemAt(_current);
    if (item != null && (_shownId ?? item.id) == item.id) {
      _shownId = item.id;
      _shownAt = item.capturedAt;
    }
    // The bars read hidden and archived from it once read.
    if (item != null) ref.watch(itemDetailsProvider(item.id));
    final pull = (_swipe == _Swipe.close ? math.max(0.0, _drag) : 0.0) / MediaQuery.sizeOf(context).height;
    final shrink = (pull * 2).clamp(0.0, 0.2);
    // Released short, the page and the black behind it spring back; following the finger, they don't lag.
    final settle = _swipe == _Swipe.undecided ? Motion.normal : Duration.zero;
    final bars = _bars && _drag == 0;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: Scaffold(
        backgroundColor: Colors.transparent,
        body: Stack(
          children: [
            // The grid shows through as the page is pulled down.
            Positioned.fill(
              child: AnimatedContainer(
                duration: settle,
                curve: Motion.standard,
                color: context.palette.mediaBackground.withValues(alpha: 1 - shrink / 0.2),
              ),
            ),
            Listener(
              onPointerDown: _onPointerDown,
              onPointerMove: _onPointerMove,
              onPointerUp: _onPointerUp,
              onPointerCancel: _onPointerUp,
              child: GestureDetector(
                onTap: _toggleBars,
                child: AnimatedContainer(
                  duration: settle,
                  curve: Motion.standard,
                  transformAlignment: Alignment.center,
                  // Pulled down, the page follows the finger and shrinks by up to a fifth.
                  transform: Matrix4.translationValues(0, _swipe == _Swipe.close ? math.max(0, _drag) : 0, 0)
                    ..scaleByDouble(1 - shrink, 1 - shrink, 1, 1),
                  child: NotificationListener<ScrollEndNotification>(
                    onNotification: (notification) {
                      final page = _pages.page?.round();
                      if (notification.depth == 0 && page != null && page != _current) {
                        setState(() {
                          _current = page;
                          _zoomed = false;
                          _shownId = null;
                        });
                        ref.read(motionPlayingProvider.notifier).stop();
                      }
                      return false;
                    },
                    child: PageView.builder(
                      controller: _pages,
                      itemCount: count,
                      // Still while zoomed (drags pan the photo), pinching, and swiping down or up.
                      physics: _zoomed || _pinching || _swipe != _Swipe.undecided
                          ? const NeverScrollableScrollPhysics()
                          : null,
                      itemBuilder: (context, n) {
                        final item = _itemAt(n);
                        if (item == null) return Semantics(label: 'Loading', child: const SizedBox.expand());
                        return AssetPage(
                          key: ValueKey(item.id),
                          item: item,
                          settled: n == _current,
                          barsVisible: bars,
                          onZoomChanged: (zoomed) {
                            if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
                          },
                          onInfo: _showDetails,
                        );
                      },
                    ),
                  ),
                ),
              ),
            ),
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              child: _Fade(
                visible: bars,
                child: ViewerTopBar(
                  item: item,
                  // Opened from Hidden, or alone and hidden: nothing to share or add to albums.
                  hidden: scope == null ? item != null && _marked(item, Mark.hidden) : scope.kind == ScopeKind.hidden,
                  marked: _marked,
                  onMark: _mark,
                  onInfo: _showDetails,
                ),
              ),
            ),
            Positioned(
              left: 0,
              right: 0,
              bottom: 0,
              child: _Fade(
                visible: bars,
                child: ViewerBottomBar(item: item, marked: _marked, onMark: _mark),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _Fade extends StatelessWidget {
  const _Fade({required this.visible, required this.child});

  final bool visible;
  final Widget child;

  @override
  Widget build(BuildContext context) => IgnorePointer(
    ignoring: !visible,
    child: AnimatedOpacity(opacity: visible ? 1 : 0, duration: Motion.fast, child: child),
  );
}
