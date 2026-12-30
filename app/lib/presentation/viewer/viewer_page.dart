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
import '../../l10n/l10n.dart';
import '../../providers/viewer_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/image_cache.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../people/people_actions.dart';
import 'details/details_panel.dart';
import 'viewer_state.dart';
import 'viewer_swipe.dart';
import 'widgets/asset_page.dart';
import 'widgets/viewer_bottom_bar.dart';
import 'widgets/viewer_top_bar.dart';

class ViewerPage extends ConsumerStatefulWidget {
  const ViewerPage({super.key, required this.id, required this.at, Scope this.scope = timelineScope});

  const ViewerPage.single({super.key, required this.id}) : at = 0, scope = null;

  final String id;
  final int at;

  final Scope? scope;

  static Object heroTag(String id) => 'item:$id';

  @override
  ConsumerState<ViewerPage> createState() => _ViewerPageState();
}

class _ViewerPageState extends ConsumerState<ViewerPage> {
  late final _visit = ViewerVisit(id: widget.id, at: widget.at, scope: widget.scope, onMarksFailed: _marksFailed);
  late final _pages = PageController(initialPage: widget.at);

  late int _heading = widget.at;

  bool _following = false;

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

  ModalRoute<void>? _route;

  /// The app's root overlay, read while mounted: marks applied on close that fail are said
  /// there, after the viewer has gone.
  late OverlayState _overlay;

  late AppLocalizations _l10n;

  void _marksFailed() {
    if (_overlay.mounted) showToastOver(_overlay, _l10n.viewerSaveFailed, kind: ToastKind.error);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _overlay = Overlay.of(context, rootOverlay: true);
    _l10n = context.l10n;
    final route = ModalRoute.of(context) as ModalRoute<void>?;
    if (route == _route) return;
    _route?.animation?.removeStatusListener(_onRouteStatus);
    _route = route;
    route?.animation?.addStatusListener(_onRouteStatus);
  }

  @override
  void dispose() {
    _route?.animation?.removeStatusListener(_onRouteStatus);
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

  int get _current => widget.scope == null ? 0 : ref.read(viewerListingProvider(_visit)).at;

  /// Hidden and archived come from its details once read, and until then from the list.
  bool _markedBefore(MediaItem item, Mark mark) => switch (mark) {
    Mark.favorite => item.isFavorite,
    Mark.hidden => ref.read(viewerItemProvider(item.id)).value?.details?.isHidden ?? widget.scope is HiddenScope,
    Mark.archived => ref.read(viewerItemProvider(item.id)).value?.details?.isArchived ?? item.isArchived,
  };

  void _mark(MediaItem item, Mark mark, {required bool on}) {
    final l10n = context.l10n;
    if (!item.isMarkable) return showToast(context, l10n.choicesNotReady(1));
    final marks = ref.read(viewerMarksProvider(_visit).notifier)..mark(item.id, mark, on: on);
    showToast(
      context,
      markedText(l10n, mark, on: on, count: 1),
      kind: ToastKind.success,
      action: (l10n.commonUndo, () => unawaited(marks.undo(item.id, mark, on: on))),
    );
  }

  void _toggleBars() {
    setState(() => _bars = !_bars);
    unawaited(SystemChrome.setEnabledSystemUIMode(_bars ? SystemUiMode.edgeToEdge : SystemUiMode.immersiveSticky));
  }

  /// The window has room for the details beside the photo; otherwise they come up over it.
  bool get _wide => MediaQuery.sizeOf(context).width >= Breakpoints.expanded;

  void _showDetails() {
    final item = _shownItem();
    // The catalog tells nothing more of what is in the trash.
    if (_details || item == null || item.trashedUntil != null) return;
    setState(() => _details = true);
    WidgetsBinding.instance.addPostFrameCallback((_) => _toRest());
  }

  void _toRest() {
    if (!mounted) return;
    if (_wide) {
      // As if up, for a window turned upright with the details open.
      _panelUp = true;
      _panelExtent.value = _rest;
    } else if (_panel.isAttached) {
      unawaited(_panel.animateTo(_rest, duration: Motion.normal, curve: Motion.enter));
    }
  }

  void _closeDetails() {
    if (_panel.isAttached) {
      unawaited(_panel.animateTo(0, duration: Motion.normal, curve: Motion.exit));
    } else {
      _onPanelClosed();
    }
  }

  double get _rest => _faces ? DetailsPanel.facesRest : DetailsPanel.rest;

  void _dragDetails(double down) {
    if (_panel.isAttached) _panel.jumpTo(math.max(0, _rest - down / MediaQuery.sizeOf(context).height));
  }

  void _endDetailsDrag({required bool close}) {
    if (close) return _closeDetails();
    if (_panel.isAttached) unawaited(_panel.animateTo(_rest, duration: Motion.fast, curve: Motion.standard));
  }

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
    _toRest();
  }

  void _closeFaces() {
    ref.read(selectedFaceProvider.notifier).clear();
    setState(() => _faces = false);
    _toRest();
  }

  void _onFace(FaceInItem? face) {
    if (!_faces || face == null) return _showFaces(face);
    if (ref.read(selectedFaceProvider)?.key == face.face.key) return openFace(context, ref, face);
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
    final shown = widget.scope == null ? widget.id : ref.read(viewerListingProvider(_visit)).shownId;
    if (shown != null && ref.read(selectedFaceInItemProvider(shown)) != null) {
      return ref.read(selectedFaceProvider.notifier).clear();
    }
    _faces ? _closeFaces() : _closeDetails();
  }

  /// Item [number] of [index], watched through [ref]: a page's builder runs after this build.
  MediaItem? _itemAt(WidgetRef ref, LibraryIndex? index, int number) => switch (widget.scope) {
    null => ref.watch(singleItemProvider(widget.id)).value,
    final scope => index == null ? null : ref.watch(listedItemProvider((scope, index, number))),
  };

  MediaItem? _shownItem() {
    final scope = widget.scope;
    if (scope == null) return ref.read(singleItemProvider(widget.id)).value;
    final listing = ref.read(viewerListingProvider(_visit));
    final index = listing.index;
    return index == null ? null : ref.read(listedItemProvider((scope, index, listing.at)));
  }

  void _onPinch() {
    if (_pages.hasClients && _pages.page != _current.toDouble()) {
      unawaited(_pages.animateToPage(_current, duration: Motion.fast, curve: Motion.standard));
    }
  }

  @override
  Widget build(BuildContext context) {
    // Watched first, as long as the viewer is open: the marks are applied once it closes.
    final marks = ref.watch(viewerMarksProvider(_visit));
    final scope = widget.scope;
    final int count;
    final LibraryIndex? index;
    final int current;
    if (scope == null) {
      final single = ref.watch(singleItemProvider(widget.id));
      if (single.isLoading && !single.hasValue) return const Scaffold(body: StateView.loading());
      (index, current, count) = (null, 0, single.value == null ? 0 : 1);
    } else {
      final listing = ref.watch(viewerListingProvider(_visit));
      // Moved to where a changed list has the item shown: the pages follow. While still, a
      // corrected offset alone isn't laid out (the pages are rebuilt in place), so the pages
      // jump; their scroll end, measured against the list still laid out, is not a page turn.
      // Mid-swipe, a jump would drop the finger's drag; its next move lays the offset out.
      ref.listen(viewerListingProvider(_visit).select((l) => l.at), (_, at) {
        if (!_pages.hasClients || _pages.page?.round() == at) return;
        final position = _pages.position;
        if (position.isScrollingNotifier.value) return position.correctPixels(at * position.viewportDimension);
        _following = true;
        _pages.jumpToPage(at);
        _following = false;
      });
      if (listing.index == null) return const Scaffold(body: StateView.loading());
      (index, current, count) = (listing.index, listing.at, listing.index!.itemCount);
    }
    if (current < 0 || current >= count) return const Scaffold(body: SizedBox.shrink());
    bool marked(MediaItem item, Mark mark) => marks[(item.id, mark)] ?? _markedBefore(item, mark);
    final item = _itemAt(ref, index, current);
    if (item != null) {
      ref.watch(viewerItemProvider(item.id).select((i) => (i.value?.details?.isHidden, i.value?.details?.isArchived)));
    }
    final wide = _wide;
    final swipe = ViewerSwipe(
      zoomed: _zoomed,
      beside: wide && _details ? DetailsSide.width : 0,
      details: _details,
      onTap: _onPhotoTap,
      onClose: () => Navigator.of(context).pop(),
      onDetails: _showDetails,
      onDetailsDrag: _dragDetails,
      onDetailsDragEnd: _endDetailsDrag,
      onPinch: _onPinch,
      // The photo fits between the top bar and the sheet as it comes up, as far as its resting
      // place, so the bar's title never lies over it. The bars stay where they are, over it all.
      pages: (context, swipe) => LayoutBuilder(
        builder: (context, space) => ValueListenableBuilder(
          valueListenable: _panelExtent,
          builder: (context, extent, child) => Padding(
            padding: wide
                ? EdgeInsets.zero
                : EdgeInsets.only(
                    top: _bars
                        ? (extent / DetailsPanel.rest).clamp(0.0, 1.0) *
                              (MediaQuery.paddingOf(context).top + ViewerTopBar.height)
                        : 0,
                    bottom: extent * space.maxHeight,
                  ),
            child: child,
          ),
          child: NotificationListener<ScrollEndNotification>(
            onNotification: (notification) {
              final page = _pages.page?.round();
              if (!_following && notification.depth == 0 && page != null && page != current) {
                setState(() => _zoomed = false);
                ref.read(viewerListingProvider(_visit).notifier).paged(page);
                ref.read(motionPlayingProvider.notifier).stop();
                ref.read(selectedFaceProvider.notifier).clear();
                if (_details && _shownItem()?.trashedUntil != null) _closeDetails();
              }
              return false;
            },
            child: PageView.builder(
              controller: _pages,
              itemCount: count,
              allowImplicitScrolling: true,
              onPageChanged: (page) => setState(() => _heading = page),
              physics: _zoomed || swipe.holdPages ? const NeverScrollableScrollPhysics() : null,
              itemBuilder: (context, n) => Consumer(
                builder: (context, ref, _) {
                  final item = _itemAt(ref, index, n);
                  if (item == null) return Semantics(label: context.l10n.commonLoading, child: const SizedBox.expand());
                  return AssetPage(
                    key: ValueKey(item.id),
                    item: item,
                    settled: n == current,
                    prepared: (n - current).abs() == 1 || (n - _heading).abs() == 1,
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
          ),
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
                hidden: scope == null ? item != null && marked(item, Mark.hidden) : scope is HiddenScope,
                marked: marked,
                onMark: _mark,
              ),
            ),
          ),
          Positioned(
            left: 0,
            right: 0,
            bottom: 0,
            child: _Fade(
              visible: _bars && !swipe.dragging && (wide || !_details),
              child: ViewerBottomBar(
                item: item,
                marked: marked,
                onMark: _mark,
                onInfo: _details ? _closeDetails : _showDetails,
              ),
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
          body: Stack(
            children: [
              if (_details) Positioned.fill(child: ColoredBox(color: context.palette.mediaBackground)),
              // Keyed: the background put in before it as the sheet opens would otherwise rebuild
              // the pages, which start again at the page the viewer opened on.
              Positioned.fill(key: const ValueKey('pages'), child: swipe),
              if (wide)
                Positioned(
                  top: 0,
                  right: 0,
                  bottom: 0,
                  child: AnimatedSwitcher(
                    duration: Motion.normal,
                    switchInCurve: Motion.enter,
                    switchOutCurve: Motion.exit,
                    transitionBuilder: (panel, animation) => SlideTransition(
                      position: Tween(begin: const Offset(1, 0), end: Offset.zero).animate(animation),
                      child: panel,
                    ),
                    child: _details
                        ? DetailsSide(
                            id: item?.id,
                            faces: _faces,
                            onFace: _onFace,
                            onDone: _closeFaces,
                            onClose: _onPanelClosed,
                          )
                        : const SizedBox.shrink(),
                  ),
                )
              else if (_details && item != null)
                Positioned.fill(
                  child: DetailsPanel(
                    id: item.id,
                    controller: _panel,
                    onExtent: _onPanelExtent,
                    faces: _faces,
                    onFace: _onFace,
                    onDone: _closeFaces,
                    initialExtent: _panelUp ? _rest : 0,
                  ),
                ),
            ],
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
