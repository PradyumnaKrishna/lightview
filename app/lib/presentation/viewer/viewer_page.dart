// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../providers/viewer_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/image_cache.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_text.dart';
import '../people/people_actions.dart';
import 'details/details_panel.dart';
import 'viewer_state.dart';
import 'viewer_swipe.dart';
import 'widgets/asset_page.dart';
import 'widgets/viewer_bottom_bar.dart';
import 'widgets/viewer_top_bar.dart';

/// One item at a time, full screen, swiping through the list it was opened from.
/// Laid out as Immich's asset viewer: this page owns paging, the
/// marks set here and the bars; [ViewerSwipe] follows the swipes down and up;
/// [AssetPage] draws one item; the bars and the details sheet are widgets of their own.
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

  /// The [Hero] tag that flies item [id] between its grid tile and the viewer.
  static Object heroTag(String id) => 'item:$id';

  @override
  ConsumerState<ViewerPage> createState() => _ViewerPageState();
}

class _ViewerPageState extends ConsumerState<ViewerPage> {
  late final _pages = PageController(initialPage: widget.at);

  late int _current = widget.at;

  late int _heading = widget.at;

  late String? _shownId = widget.id;
  DateTime? _shownAt;

  /// The list paged through and its items read so far, by number. It stays ([_holding]) while
  /// the viewer moves to where a new list has the item shown, and a person's while a change to
  /// them is asked and while it loads again: the engine may drop a group's photos before the
  /// change says where they went (merged into someone).
  LibraryIndex? _list;
  final _listed = <int, MediaItem>{};
  bool _holding = false;

  bool _bars = true;
  bool _zoomed = false;

  bool _details = false;
  bool _faces = false;
  final _panel = DraggableScrollableController();

  final _panelExtent = ValueNotifier<double>(0);

  bool _panelUp = false;

  /// How far up the photo follows the sheet: the Faces sheet's rest until the sheet has gone
  /// back down from it, so the photo doesn't jump as the details come back.
  double _photoStop = DetailsPanel.rest;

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

  /// The app's root overlay, read while mounted: marks applied on close that fail are said
  /// there, after the viewer has gone.
  late OverlayState _overlay;

  @override
  void initState() {
    super.initState();
    _choices = ref.read(choicesClientProvider);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _overlay = Overlay.of(context, rootOverlay: true);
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
      _applied[(mark, on)] = _choices
          .setMark(ids, mark, on: on)
          .then(
            (r) => r.changed,
            onError: (Object _) {
              if (_overlay.mounted) showToastOver(_overlay, 'Couldn\'t save your changes', kind: ToastKind.error);
              return <String>{};
            },
          );
    }
    if (PaintingBinding.instance.imageCache case final SplitImageCache cache) cache.clearViewer();
    _pages.dispose();
    _panel.dispose();
    _panelExtent.dispose();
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
        Mark.hidden =>
          ref.read(viewerItemProvider(item.id)).value?.details?.isHidden ?? widget.scope?.kind == ScopeKind.hidden,
        Mark.archived =>
          ref.read(viewerItemProvider(item.id)).value?.details?.isArchived ?? widget.scope?.kind == ScopeKind.archived,
      };

  void _mark(MediaItem item, Mark mark, {required bool on}) {
    // Nothing keys a choice until its details are read.
    if (!item.isMarkable) return showToast(context, notReadyText(1));
    setState(() => _pending[(item.id, mark)] = on);
    showToast(
      context,
      markedText(mark, on: on, count: 1),
      kind: ToastKind.success,
      action: ('Undo', () => _undo(item, mark, on: on)),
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
    if (_details || _itemAt(_current) == null) return;
    setState(() => _details = true);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (_panel.isAttached) {
        unawaited(_panel.animateTo(DetailsPanel.rest, duration: Motion.normal, curve: Motion.enter));
      }
    });
  }

  void _closeDetails() {
    if (_panel.isAttached) {
      unawaited(_panel.animateTo(0, duration: Motion.normal, curve: Motion.exit));
    } else {
      _onPanelClosed();
    }
  }

  double get _rest => _faces ? DetailsPanel.facesRest : DetailsPanel.rest;

  void _onPanelExtent(double extent) {
    if (!_faces && extent <= DetailsPanel.rest + 0.01) _photoStop = DetailsPanel.rest;
    _panelExtent.value = math.min(extent, _photoStop);
    if (extent >= DetailsPanel.rest - 0.01) _panelUp = true;
    if (_panelUp && extent < 0.01) _onPanelClosed();
  }

  void _onPanelClosed() {
    ref.read(selectedFaceProvider.notifier).clear();
    _panelUp = false;
    _photoStop = DetailsPanel.rest;
    _panelExtent.value = 0;
    if (mounted) {
      setState(() {
        _details = false;
        _faces = false;
      });
    }
  }

  void _showFaces(FaceInItem? face) {
    final select = ref.read(selectedFaceProvider.notifier);
    face == null ? select.clear() : select.select(face.face);
    _photoStop = DetailsPanel.facesRest;
    setState(() => _faces = true);
    if (_panel.isAttached) {
      unawaited(_panel.animateTo(DetailsPanel.facesRest, duration: Motion.normal, curve: Motion.enter));
    }
  }

  /// Back from the Faces sheet to the details.
  void _closeFaces() {
    ref.read(selectedFaceProvider.notifier).clear();
    setState(() => _faces = false);
    if (_panel.isAttached) {
      unawaited(_panel.animateTo(DetailsPanel.rest, duration: Motion.normal, curve: Motion.standard));
    }
  }

  void _onFace(FaceInItem? face) {
    if (!_faces || face == null) return _showFaces(face);
    if (ref.read(selectedFaceProvider)?.key == face.face.key) return openFace(context, face);
    ref.read(selectedFaceProvider.notifier).select(face.face);
  }

  void _onPhotoTap() {
    if (_details) {
      ref.read(selectedFaceProvider.notifier).clear();
    } else {
      _toggleBars();
    }
  }

  void _back() {
    final shown = _shownId;
    if (shown != null && ref.read(selectedFaceInItemProvider(shown)) != null) {
      return ref.read(selectedFaceProvider.notifier).clear();
    }
    _faces ? _closeFaces() : _closeDetails();
  }

  /// Item [number] of what the viewer pages through, once loaded; null until then.
  MediaItem? _itemAt(int number) {
    final scope = widget.scope;
    if (scope == null) return ref.watch(singleItemProvider(widget.id)).value;
    if (_holding) return _listed[number];
    final index = _list;
    if (index == null || !index.contains(number)) return null;
    final item = viewerItemAt(ref, scope, index, number);
    if (item != null) _listed[number] = item;
    return item;
  }

  /// A second finger landed: the pages may have taken the first as a swipe before it,
  /// and go back to the photo being zoomed.
  void _onPinch() {
    if (_pages.hasClients && _pages.page != _current.toDouble()) {
      unawaited(_pages.animateToPage(_current, duration: Motion.fast, curve: Motion.standard));
    }
  }

  /// True until the viewer is on the item's new place: while those months load, and while it moves.
  bool _follow(Scope scope, LibraryIndex index) {
    final shownId = _shownId;
    if (shownId == null) return false;
    if (index.contains(_current) && viewerItemAt(ref, scope, index, _current)?.id == shownId) return false;
    final at = _shownAt;
    final chunks = {
      if (index.contains(_current)) index.chunkOf(_current),
      if (at != null) ...index.chunks.where((c) => !at.isBefore(c.from) && at.isBefore(c.until)),
    };
    var loading = false;
    for (final chunk in chunks) {
      final byDay = ref.watch(chunkProvider((scope, chunk))).value;
      if (byDay == null) {
        loading = true;
        continue;
      }
      for (final MapEntry(key: day, value: items) in byDay.entries) {
        final within = items.indexWhere((i) => i.id == shownId);
        final dayIndex = index.days.indexWhere((d) => d.day == day);
        if (within < 0 || dayIndex < 0) continue;
        final moved = index.startOf(dayIndex) + within;
        if (moved == _current) return false;
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (!mounted) return;
          setState(() => _current = moved);
          // Not jumpToPage: measured against the list still laid out, a place past its end
          // springs back to its last page.
          if (_pages.hasClients) _pages.position.correctPixels(moved * _pages.position.viewportDimension);
        });
        return true;
      }
    }
    return loading;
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
      final listed = ref.watch(libraryIndexProvider(scope));
      final waiting = _list != null && scope.kind == ScopeKind.person && listed.isLoading;
      final index = listed.value;
      if (!waiting && index == null) return const Scaffold(body: StateView.loading());
      // Until the viewer has moved to the item's new place, the list stays as it was: the new
      // one may have nothing, or another item, where the viewer is.
      _holding = waiting || (_follow(scope, index!) && _list != null);
      if (!_holding && index != _list) {
        _list = index;
        _listed.clear();
      }
      count = _list!.itemCount;
    }
    if (_current < 0 || _current >= count) return const Scaffold(body: SizedBox.shrink());
    final item = _itemAt(_current);
    if (item != null && (_shownId ?? item.id) == item.id) {
      _shownId = item.id;
      _shownAt = item.capturedAt;
    }
    if (item != null) {
      ref.watch(viewerItemProvider(item.id).select((i) => (i.value?.details?.isHidden, i.value?.details?.isArchived)));
    }
    final swipe = ViewerSwipe(
      zoomed: _zoomed,
      vertical: !_details,
      onTap: _onPhotoTap,
      onClose: () => Navigator.of(context).pop(),
      onDetails: _showDetails,
      onPinch: _onPinch,
      pages: (context, swipe) => NotificationListener<ScrollEndNotification>(
        onNotification: (notification) {
          final page = _pages.page?.round();
          if (notification.depth == 0 && page != null && page != _current) {
            setState(() {
              _current = page;
              _zoomed = false;
              _shownId = null;
            });
            ref.read(motionPlayingProvider.notifier).stop();
            ref.read(selectedFaceProvider.notifier).clear();
          }
          return false;
        },
        child: PageView.builder(
          controller: _pages,
          itemCount: count,
          // The pages either side are built while off screen, so their photos are ready.
          allowImplicitScrolling: true,
          onPageChanged: (page) => setState(() => _heading = page),
          physics: _zoomed || swipe.holdPages ? const NeverScrollableScrollPhysics() : null,
          itemBuilder: (context, n) {
            final item = _itemAt(n);
            if (item == null) return Semantics(label: 'Loading', child: const SizedBox.expand());
            return AssetPage(
              key: ValueKey(item.id),
              item: item,
              settled: n == _current,
              prepared: (n - _current).abs() == 1 || (n - _heading).abs() == 1,
              barsVisible: _bars && !swipe.dragging,
              facesOpen: _faces,
              onFace: _details ? _onFace : null,
              onZoomChanged: (zoomed) {
                if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
              },
              onInfo: _showDetails,
            );
          },
        ),
      ),
      overlay: (context, swipe) => Stack(
        children: [
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            child: _Fade(
              visible: _bars && !swipe.dragging,
              child: ViewerTopBar(
                item: item,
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
              visible: _bars && !swipe.dragging && !_details,
              child: ViewerBottomBar(item: item, marked: _marked, onMark: _mark),
            ),
          ),
        ],
      ),
    );
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: PopScope(
        canPop: !_details,
        onPopInvokedWithResult: (didPop, _) {
          if (!didPop) _back();
        },
        child: Scaffold(
          backgroundColor: Colors.transparent,
          body: LayoutBuilder(
            builder: (context, space) => Stack(
              children: [
                if (_details) Positioned.fill(child: ColoredBox(color: context.palette.mediaBackground)),
                // The photo fits above the sheet as it comes up, as far as its resting place. Keyed:
                // the background put in before it as the sheet opens would otherwise rebuild the
                // pages, which start again at the page the viewer opened on.
                Positioned.fill(
                  key: const ValueKey('pages'),
                  child: ValueListenableBuilder(
                    valueListenable: _panelExtent,
                    builder: (context, extent, child) => Padding(
                      padding: EdgeInsets.only(bottom: extent * space.maxHeight),
                      child: child,
                    ),
                    child: swipe,
                  ),
                ),
                if (_details && item != null)
                  Positioned.fill(
                    child: DetailsPanel(
                      id: item.id,
                      controller: _panel,
                      onExtent: _onPanelExtent,
                      faces: _faces,
                      onFace: _onFace,
                      onDone: _closeFaces,
                      // Built again after the list was loading, it stays where it was.
                      initialExtent: _panelUp ? _rest : 0,
                    ),
                  ),
              ],
            ),
          ),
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
