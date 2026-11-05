// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/icon_action.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import '../repair/repair_sheet.dart';
import '../repair/repair_strings.dart';
import '../timeline/timeline_strings.dart';
import 'viewer_strings.dart';

/// Item [number] of [index], once its month has loaded; null until then.
MediaItem? _itemAt(WidgetRef ref, Scope scope, LibraryIndex index, int number) {
  final (day, at) = index.locate(number);
  final items = ref.watch(chunkProvider((scope, index.chunks[index.chunkOfDay[day]]))).value?[index.days[day].day];
  return items != null && at < items.length ? items[at] : null;
}

/// One item at a time, full screen, swiping through the timeline.
///
/// The route names the item by [id]; [at] is where the timeline had it, newest first, and
/// where paging starts. Following the item when the list changes while open comes with
/// the change feed.
class ViewerPage extends ConsumerStatefulWidget {
  const ViewerPage({super.key, required this.id, required this.at, this.scope = timelineScope});

  final String id;
  final int at;

  /// The list paged through: the timeline, or the grid it was opened from.
  final Scope scope;

  /// How far a vertical swipe goes before it closes the viewer or opens the details.
  static const double swipe = 75;

  @override
  ConsumerState<ViewerPage> createState() => _ViewerPageState();
}

class _ViewerPageState extends ConsumerState<ViewerPage> {
  late final _pages = PageController(initialPage: widget.at);

  late int _current = widget.at;
  bool _bars = true;
  bool _zoomed = false;

  /// Fingers down: paging and the vertical swipe stop while two pinch.
  int _fingers = 0;

  /// How far a vertical swipe has come: down is positive.
  double _drag = 0;

  @override
  void dispose() {
    _pages.dispose();
    super.dispose();
  }

  void _finger(int change) {
    final before = _fingers;
    _fingers = (_fingers + change).clamp(0, 10);
    // Rebuild only when a pinch starts or ends, not on every finger.
    if ((before > 1) != (_fingers > 1)) {
      setState(() {});
      // A pinch that interrupted a swipe leaves the pages between two: settle on one.
      if (_fingers <= 1 && _pages.hasClients) {
        final page = _pages.page!.round();
        if (page != _pages.page) _pages.animateToPage(page, duration: Motion.fast, curve: Curves.easeOut);
      }
    }
  }

  void _dragEnd(LibraryIndex index) {
    final drag = _drag;
    setState(() => _drag = 0);
    if (drag > ViewerPage.swipe) {
      Navigator.of(context).pop();
    } else if (drag < -ViewerPage.swipe) {
      final item = _itemAt(ref, widget.scope, index, _current);
      if (item == null) return;
      showModalBottomSheet<void>(
        context: context,
        isScrollControlled: true,
        showDragHandle: true,
        builder: (_) => DraggableScrollableSheet(
          expand: false,
          initialChildSize: 0.6,
          minChildSize: 0.6,
          maxChildSize: 0.95,
          builder: (context, scroll) => _Details(item: item, scroll: scroll),
        ),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final index = ref.watch(libraryIndexProvider(widget.scope)).value;
    if (index == null) return const Scaffold(body: StateView.loading());
    if (!index.contains(widget.at)) return const Scaffold(body: SizedBox.shrink());
    final item = _itemAt(ref, widget.scope, index, _current);
    final pull = (_drag / MediaQuery.sizeOf(context).height).clamp(0.0, 1.0);
    final swiping = !_zoomed && _fingers <= 1;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: Scaffold(
        backgroundColor: Colors.black.withValues(alpha: 1 - pull),
        body: Stack(
          children: [
            Listener(
              onPointerDown: (_) => _finger(1),
              onPointerUp: (_) => _finger(-1),
              onPointerCancel: (_) => _finger(-1),
              child: GestureDetector(
                onTap: () => setState(() => _bars = !_bars),
                // Vertical swipes close or open the details; paging is sideways, and the
                // first movement decides which a swipe is. A pinch never swipes.
                onVerticalDragUpdate: (d) {
                  if (swiping && _fingers <= 1) setState(() => _drag += d.delta.dy);
                },
                onVerticalDragEnd: (_) => _dragEnd(index),
                child: Transform.translate(
                  offset: Offset(0, _drag > 0 ? _drag : 0),
                  child: Transform.scale(
                    // Pulled down, the page shrinks by up to a fifth.
                    scale: 1 - 0.2 * pull,
                    child: NotificationListener<ScrollEndNotification>(
                      onNotification: (_) {
                        final page = _pages.page?.round();
                        if (page != null && page != _current) setState(() => _current = page);
                        return false;
                      },
                      child: PageView.builder(
                        controller: _pages,
                        itemCount: index.itemCount,
                        physics: swiping ? null : const NeverScrollableScrollPhysics(),
                        itemBuilder: (context, n) => _Page(
                          scope: widget.scope,
                          index: index,
                          number: n,
                          settled: n == _current,
                          onZoomed: (zoomed) => setState(() => _zoomed = zoomed),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
            if (_bars && _drag == 0) ...[
              Positioned(top: 0, left: 0, right: 0, child: _TopBar(item: item)),
              Positioned(left: 0, right: 0, bottom: 0, child: _BottomBar(item: item)),
            ],
          ],
        ),
      ),
    );
  }
}

/// One page: item [number] fitted to the screen, zoomable to 2.5×.
class _Page extends ConsumerStatefulWidget {
  const _Page({
    required this.scope,
    required this.index,
    required this.number,
    required this.settled,
    required this.onZoomed,
  });

  final Scope scope;
  final LibraryIndex index;
  final int number;

  /// The page the swipe rests on, the only one that opens its item.
  final bool settled;
  final ValueChanged<bool> onZoomed;

  static const double maxZoom = 2.5;

  @override
  ConsumerState<_Page> createState() => _PageState();
}

class _PageState extends ConsumerState<_Page> with SingleTickerProviderStateMixin {
  final _transform = TransformationController();
  late final _zoom = AnimationController(vsync: this, duration: Motion.normal);
  Animation<Matrix4>? _animation;
  Offset _tap = Offset.zero;

  @override
  void initState() {
    super.initState();
    _zoom
      ..addListener(() => _transform.value = _animation!.value)
      // Panning follows the zoom, so look again once the animation ends.
      ..addStatusListener((status) {
        if (status == AnimationStatus.completed) setState(() {});
      });
  }

  @override
  void dispose() {
    _zoom.dispose();
    _transform.dispose();
    super.dispose();
  }

  bool get _isZoomed => _transform.value.getMaxScaleOnAxis() > 1.01;

  /// Double-tap: to 2.5× at the tap, or back to fit.
  void _toggleZoom() {
    final Matrix4 target;
    if (_isZoomed) {
      target = Matrix4.identity();
    } else {
      const scale = _Page.maxZoom;
      target = Matrix4.identity()
        ..translateByDouble(-_tap.dx * (scale - 1), -_tap.dy * (scale - 1), 0, 1)
        ..scaleByDouble(scale, scale, 1, 1);
    }
    _animation = Matrix4Tween(
      begin: _transform.value,
      end: target,
    ).animate(CurvedAnimation(parent: _zoom, curve: Curves.easeOutCubic));
    _zoom.forward(from: 0);
    widget.onZoomed(!target.isIdentity());
  }

  @override
  Widget build(BuildContext context) {
    final item = _itemAt(ref, widget.scope, widget.index, widget.number);
    return GestureDetector(
      onDoubleTapDown: (d) => _tap = d.localPosition,
      onDoubleTap: _toggleZoom,
      child: InteractiveViewer(
        transformationController: _transform,
        minScale: 1,
        maxScale: _Page.maxZoom,
        // Panning only while zoomed: at fit, sideways swipes page.
        panEnabled: _isZoomed,
        onInteractionEnd: (_) {
          widget.onZoomed(_isZoomed);
          setState(() {});
        },
        child: Center(
          child: item == null
              ? Semantics(label: ViewerStrings.loading, child: const SizedBox.expand())
              : Semantics(
                  label: TimelineStrings.tile(
                    video: item.kind == MediaKind.video,
                    at: item.capturedAt,
                    thisYear: DateTime.now().year,
                  ),
                  image: true,
                  child: _Media(item: item, settled: widget.settled),
                ),
        ),
      ),
    );
  }
}

/// [item] as the viewer draws it: the timeline's thumbnail at once, under the preview the
/// engine opens for it, or under why it can't be shown. Only the [settled] page opens:
/// a fling builds every page it passes, and each open may download the item's preview.
class _Media extends ConsumerWidget {
  const _Media({required this.item, required this.settled});

  final MediaItem item;
  final bool settled;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final opened = settled ? ref.watch(openedProvider(item.id)) : null;
    // The preview knows its real shape; the catalog's is unknown (0) until details are read.
    final (width, height) = switch (opened?.value) {
      OpenedPhoto(:final width, :final height) => (width, height),
      _ => (item.width, item.height),
    };
    final thumbnail = item.thumbnailPath;
    return AspectRatio(
      aspectRatio: width > 0 && height > 0 ? width / height : 1,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (thumbnail != null) _file(thumbnail) else ColoredBox(color: palette.placeholder),
          ...switch (opened) {
            AsyncData(value: OpenedPhoto(:final path)) => [_file(path)],
            // Playback comes with a player (plan): the poster, and play to come.
            AsyncData(value: OpenedVideo(:final posterPath)) => [
              if (posterPath != null) _file(posterPath),
              Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
            ],
            AsyncData(value: NotOpened(:final reason)) => [
              _Notice(
                ViewerStrings.notOpened(reason),
                retry: reason == NotOpenedReason.unavailable ? () => ref.invalidate(openedProvider(item.id)) : null,
              ),
            ],
            // The bridge failed: a bug or an engine that didn't start; the user can only retry.
            AsyncError() => [
              _Notice(
                ViewerStrings.notOpened(NotOpenedReason.unavailable),
                retry: () => ref.invalidate(openedProvider(item.id)),
              ),
            ],
            _ => [
              if (item.kind == MediaKind.video)
                Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
            ],
          },
        ],
      ),
    );
  }

  // Drawn once decoded, so the layer below shows meanwhile; a file gone leaves it too.
  static Widget _file(String path) => Image.file(
    File(path),
    fit: BoxFit.contain,
    frameBuilder: (_, child, frame, sync) => sync || frame != null ? child : const SizedBox.shrink(),
    errorBuilder: (_, _, _) => const SizedBox.shrink(),
  );
}

/// Why an item isn't shown, on a band over its thumbnail, with Try again when trying can help.
class _Notice extends StatelessWidget {
  const _Notice(this.message, {this.retry});

  final String message;
  final VoidCallback? retry;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Align(
      alignment: Alignment.bottomCenter,
      child: ColoredBox(
        color: palette.scrim,
        child: Padding(
          padding: const EdgeInsets.all(Space.m),
          child: Row(
            children: [
              Expanded(
                child: Text(message, style: TextStyle(color: palette.onMedia)),
              ),
              if (retry != null) TextButton(onPressed: retry, child: const Text(CommonStrings.tryAgain)),
            ],
          ),
        ),
      ),
    );
  }
}

/// A round pill on the scrim, readable over any photo.
class _Pill extends StatelessWidget {
  const _Pill({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Material(
      color: palette.scrim,
      shape: const StadiumBorder(),
      clipBehavior: Clip.antiAlias,
      child: IconButtonTheme(
        // Off actions stay visible on the dark pill.
        data: IconButtonThemeData(
          style: IconButton.styleFrom(
            foregroundColor: palette.onMedia,
            disabledForegroundColor: palette.onMedia.withValues(alpha: 0.38),
          ),
        ),
        child: child,
      ),
    );
  }
}

/// Back, the date over the time, Favorite and More; over a gradient.
class _TopBar extends StatelessWidget {
  const _TopBar({required this.item});

  final MediaItem? item;

  @override
  Widget build(BuildContext context) {
    final item = this.item;
    final text = Theme.of(context).textTheme;
    final palette = context.palette;
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [palette.scrim, palette.scrim.withValues(alpha: 0)],
        ),
      ),
      child: SafeArea(
        bottom: false,
        child: Padding(
          padding: const EdgeInsets.all(Space.s),
          child: Row(
            children: [
              _Pill(
                child: IconButton(
                  icon: const Icon(Icons.arrow_back),
                  tooltip: ViewerStrings.back,
                  onPressed: () => Navigator.of(context).pop(),
                ),
              ),
              const SizedBox(width: Space.s),
              if (item != null)
                _Pill(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: Space.m, vertical: Space.xs),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          TimelineStrings.day(item.capturedAt, thisYear: DateTime.now().year),
                          style: text.titleSmall?.copyWith(color: palette.onMedia),
                        ),
                        Text(
                          ViewerStrings.time(item.capturedAt),
                          style: text.bodySmall?.copyWith(color: palette.onMedia.withValues(alpha: 0.7)),
                        ),
                      ],
                    ),
                  ),
                ),
              const Spacer(),
              // Off until the engine contract carries marks.
              const _Pill(
                child: IconButton(icon: Icon(Icons.favorite_border), tooltip: ViewerStrings.favorite, onPressed: null),
              ),
              const SizedBox(width: Space.s),
              _Pill(
                child: PopupMenuButton<void>(
                  icon: const Icon(Icons.more_vert),
                  tooltip: ViewerStrings.more,
                  enabled: item != null,
                  itemBuilder: (_) => [
                    // Info, Add to album and Save come with the engine contract.
                    PopupMenuItem(
                      child: const Text(ViewerStrings.repair),
                      onTap: () =>
                          showRepairSheet(context, target: ItemsTarget({item!.id}), title: RepairStrings.repair),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Share, Hide, Archive and, for photos, HD; off until the engine contract.
class _BottomBar extends StatelessWidget {
  const _BottomBar({required this.item});

  final MediaItem? item;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.bottomCenter,
          end: Alignment.topCenter,
          colors: [palette.scrim, palette.scrim.withValues(alpha: 0)],
        ),
      ),
      child: SafeArea(
        top: false,
        child: Row(
          mainAxisAlignment: MainAxisAlignment.spaceEvenly,
          children: [
            IconAction(icon: Icons.share_outlined, label: ViewerStrings.share, onPressed: null, color: palette.onMedia),
            IconAction(
              icon: Icons.visibility_off_outlined,
              label: ViewerStrings.hide,
              onPressed: null,
              color: palette.onMedia,
            ),
            IconAction(
              icon: Icons.archive_outlined,
              label: ViewerStrings.archive,
              onPressed: null,
              color: palette.onMedia,
            ),
            if (item?.kind == MediaKind.photo)
              IconAction(icon: Icons.hd_outlined, label: ViewerStrings.hd, onPressed: null, color: palette.onMedia),
          ],
        ),
      ),
    );
  }
}

/// The details sheet: what is known about the item.
class _Details extends StatelessWidget {
  const _Details({required this.item, required this.scroll});

  final MediaItem item;
  final ScrollController scroll;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    Widget row(String label, String value) => ListTile(
      title: Text(label, style: text.labelMedium),
      subtitle: Text(value, style: text.bodyLarge),
    );
    final at = item.capturedAt;
    return ListView(
      controller: scroll,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
          child: Text(ViewerStrings.details, style: text.titleLarge),
        ),
        row(
          ViewerStrings.taken,
          '${TimelineStrings.day(at, thisYear: DateTime.now().year)} · ${ViewerStrings.time(at)}',
        ),
        row(ViewerStrings.size, ViewerStrings.dimensions(item.width, item.height)),
        if (item.duration case final duration?) row(ViewerStrings.duration, ViewerStrings.length(duration)),
      ],
    );
  }
}
