// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:video_player/video_player.dart';

import '../../domain/library_index.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/icon_action.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../choices/choice_strings.dart';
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

  /// The [Hero] tag that flies item [id] between its grid tile and the viewer.
  static Object heroTag(String id) => 'item:$id';

  @override
  ConsumerState<ViewerPage> createState() => _ViewerPageState();
}

class _ViewerPageState extends ConsumerState<ViewerPage> {
  /// Marks set here, applied when the viewer closes (features 3.12): applied at once, an
  /// item hidden, archived or unfavorited in Favorites would leave the scope and the
  /// viewer would jump to the next one. The buttons show them at once, with Undo.
  final Map<(String, Mark), bool> _pending = {};

  /// Read in [initState]: the marks are applied in [dispose], where providers can't be read.
  late final ChoicesClient _choices;

  @override
  void initState() {
    super.initState();
    _choices = ref.read(choicesClientProvider);
  }

  /// Whether [item] is [mark]ed, counting the marks set here.
  bool _marked(MediaItem item, Mark mark) =>
      _pending[(item.id, mark)] ??
      switch (mark) {
        Mark.favorite => item.isFavorite,
        Mark.hidden => widget.scope.kind == ScopeKind.hidden,
        Mark.archived => widget.scope.kind == ScopeKind.archived,
      };

  void _mark(MediaItem item, Mark mark, {required bool on}) {
    setState(() => _pending[(item.id, mark)] = on);
    showToast(
      context,
      ChoiceStrings.marked(mark, on: on, count: 1),
      action: (
        CommonStrings.undo,
        () {
          if (mounted) {
            setState(() => _pending[(item.id, mark)] = !on);
          } else {
            unawaited(_choices.setMark({item.id}, mark, on: !on));
          }
        },
      ),
    );
  }

  late final _pages = PageController(initialPage: widget.at);

  late int _current = widget.at;
  bool _bars = true;
  bool _zoomed = false;

  /// A vertical swipe in progress: the page follows the finger, and springs back otherwise.
  bool _dragging = false;

  /// Fingers down: paging and the vertical swipe stop while two pinch.
  int _fingers = 0;

  /// How far a vertical swipe has come: down is positive.
  double _drag = 0;

  @override
  void dispose() {
    // One call per mark and direction; a mark set back to how it was changes nothing.
    final byChange = <(Mark, bool), Set<String>>{};
    for (final MapEntry(key: (id, mark), value: on) in _pending.entries) {
      byChange.putIfAbsent((mark, on), () => {}).add(id);
    }
    for (final MapEntry(key: (mark, on), value: ids) in byChange.entries) {
      unawaited(_choices.setMark(ids, mark, on: on));
    }
    _pages.dispose();
    unawaited(SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge));
    super.dispose();
  }

  /// A tap shows or hides the bars, and the system's with them (immersive while hidden).
  void _toggleBars() {
    setState(() => _bars = !_bars);
    unawaited(SystemChrome.setEnabledSystemUIMode(_bars ? SystemUiMode.edgeToEdge : SystemUiMode.immersiveSticky));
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
    _dragging = false;
    if (drag > ViewerPage.swipe) {
      // Left where the finger let go, so the hero flies back to the grid from there.
      Navigator.of(context).pop();
      return;
    }
    setState(() => _drag = 0);
    if (drag < -ViewerPage.swipe) {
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
    // Released short, the page and the black behind it spring back; following the finger, they don't lag.
    final settle = _dragging ? Duration.zero : const Duration(milliseconds: 200);
    final bars = _bars && _drag == 0;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: Scaffold(
        backgroundColor: Colors.transparent,
        body: Stack(
          children: [
            // The grid shows through as the page is pulled: clear by a quarter of the screen.
            Positioned.fill(
              child: AnimatedContainer(
                duration: settle,
                curve: Curves.easeOut,
                color: Colors.black.withValues(alpha: 1 - (pull * 4).clamp(0.0, 1.0)),
              ),
            ),
            Listener(
              onPointerDown: (_) => _finger(1),
              onPointerUp: (_) => _finger(-1),
              onPointerCancel: (_) => _finger(-1),
              child: GestureDetector(
                onTap: _toggleBars,
                // Vertical swipes close or open the details; paging is sideways, and the
                // first movement decides which a swipe is. A pinch never swipes.
                onVerticalDragUpdate: (d) {
                  if (swiping && _fingers <= 1) {
                    setState(() {
                      _dragging = true;
                      _drag += d.delta.dy;
                    });
                  }
                },
                onVerticalDragEnd: (_) => _dragEnd(index),
                child: AnimatedContainer(
                  duration: settle,
                  curve: Curves.easeOut,
                  transformAlignment: Alignment.center,
                  // Pulled down, the page follows the finger and shrinks by up to a fifth.
                  transform: Matrix4.translationValues(0, _drag > 0 ? _drag : 0, 0)
                    ..scaleByDouble(1 - 0.2 * pull, 1 - 0.2 * pull, 1, 1),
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
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              child: _Fade(
                visible: bars,
                child: _TopBar(item: item, scope: widget.scope, marked: _marked, onMark: _mark),
              ),
            ),
            Positioned(
              left: 0,
              right: 0,
              bottom: 0,
              child: _Fade(
                visible: bars,
                child: _BottomBar(item: item, scope: widget.scope, marked: _marked, onMark: _mark),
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

/// Items whose original the user asked to see (HD) while the viewer is open.
final _hdProvider = NotifierProvider.autoDispose<_Hd, Set<String>>(_Hd.new);

class _Hd extends Notifier<Set<String>> {
  @override
  Set<String> build() => const {};

  void show(String id) => state = {...state, id};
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

  /// The page the swipe rests on, the only one that opens its item and flies back to the grid.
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
                  // Only the page the viewer rests on flies back to the grid; HeroMode keeps
                  // the others' state, where leaving the hero out would rebuild them.
                  child: HeroMode(
                    enabled: widget.settled,
                    child: Hero(
                      tag: ViewerPage.heroTag(item.id),
                      // The thumbnail flies, cropped to its box: square at the tile, the
                      // photo's own shape here, so the crop melts away on the way.
                      flightShuttleBuilder: (_, _, _, _, _) => switch (item.thumbnailPath) {
                        final path? => Image.file(File(path), fit: BoxFit.cover, gaplessPlayback: true),
                        null => ColoredBox(color: context.palette.placeholder),
                      },
                      child: _Media(item: item, settled: widget.settled),
                    ),
                  ),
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
    final hd = settled && ref.watch(_hdProvider.select((ids) => ids.contains(item.id)));
    final original = hd ? ref.watch(originalProvider(item.id)).value : null;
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
          if (thumbnail != null) _file(thumbnail, fade: false) else ColoredBox(color: palette.placeholder),
          ...switch (opened) {
            AsyncData(value: OpenedPhoto(:final path)) => [
              _file(path),
              // HD: the original over the preview once it arrives, or why it can't come.
              if (original case OpenedPhoto(path: final hdPath)) _file(hdPath),
              if (original case NotOpened(:final reason)) _Notice(ViewerStrings.notOpened(reason)),
            ],
            // Playback comes with a player (plan): the poster, and play to come.
            AsyncData(value: OpenedVideo(:final uri, :final posterPath)) => [
              if (posterPath != null) _file(posterPath),
              // Keyed by its stream, so a page reused for another item never keeps this player.
              _Video(key: ValueKey(uri), uri: uri),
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
  // A sharper layer fades in over it, unless it was decoded already (and so is no news).
  static Widget _file(String path, {bool fade = true}) => Image.file(
    File(path),
    fit: BoxFit.contain,
    frameBuilder: (_, child, frame, sync) => sync
        ? child
        : !fade
        ? (frame != null ? child : const SizedBox.shrink())
        : AnimatedOpacity(
            opacity: frame == null ? 0 : 1,
            duration: const Duration(milliseconds: 250),
            curve: Curves.easeOut,
            child: child,
          ),
    errorBuilder: (_, _, _) => const SizedBox.shrink(),
  );
}

/// A video streamed from Drive through the engine's media provider, on the user's tap:
/// the poster stays until the first frame shows (Immich's way). Tap pauses and resumes.
class _Video extends StatefulWidget {
  const _Video({super.key, required this.uri});

  final String uri;

  @override
  State<_Video> createState() => _VideoState();
}

class _VideoState extends State<_Video> {
  VideoPlayerController? _controller;
  var _failed = false;

  Future<void> _play() async {
    final controller = VideoPlayerController.contentUri(Uri.parse(widget.uri));
    setState(() => _controller = controller);
    try {
      await controller.initialize();
      await controller.play();
    } on Exception {
      if (mounted) setState(() => _failed = true);
    }
  }

  /// Starts again from scratch: the stream may have failed for a reason that passed.
  void _retry() {
    unawaited(_controller?.dispose());
    setState(() {
      _controller = null;
      _failed = false;
    });
  }

  @override
  void dispose() {
    unawaited(_controller?.dispose());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final controller = _controller;
    if (_failed) return _Notice(ViewerStrings.cantPlay, retry: _retry);
    if (controller == null) {
      return Center(
        child: IconButton(
          icon: Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
          tooltip: ViewerStrings.play,
          onPressed: _play,
        ),
      );
    }
    return ValueListenableBuilder(
      valueListenable: controller,
      builder: (context, value, _) {
        if (value.hasError) return _Notice(ViewerStrings.cantPlay, retry: _retry);
        if (!value.isInitialized) return const Center(child: CircularProgressIndicator());
        return GestureDetector(
          onTap: () => value.isPlaying ? controller.pause() : controller.play(),
          child: Stack(
            fit: StackFit.expand,
            children: [
              Center(
                child: AspectRatio(aspectRatio: value.aspectRatio, child: VideoPlayer(controller)),
              ),
              if (!value.isPlaying)
                Center(
                  child: Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
                ),
              Align(
                alignment: Alignment.bottomCenter,
                child: _VideoControls(controller: controller, value: value),
              ),
            ],
          ),
        );
      },
    );
  }
}

/// Play or pause, where the video is with a slider to seek, how long it is, and mute.
class _VideoControls extends StatelessWidget {
  const _VideoControls({required this.controller, required this.value});

  final VideoPlayerController controller;
  final VideoPlayerValue value;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final style = TextStyle(color: palette.onMedia);
    final length = value.duration.inMilliseconds;
    return ColoredBox(
      color: palette.scrim,
      child: Row(
        children: [
          IconButton(
            icon: Icon(value.isPlaying ? Icons.pause : Icons.play_arrow, color: palette.onMedia),
            tooltip: value.isPlaying ? ViewerStrings.pause : ViewerStrings.play,
            onPressed: value.isPlaying ? controller.pause : controller.play,
          ),
          Text(ViewerStrings.length(value.position), style: style),
          Expanded(
            child: Semantics(
              label: ViewerStrings.seek,
              child: Slider(
                value: value.position.inMilliseconds.clamp(0, length).toDouble(),
                max: length > 0 ? length.toDouble() : 1,
                semanticFormatterCallback: (_) => ViewerStrings.length(value.position),
                onChanged: length > 0 ? (ms) => controller.seekTo(Duration(milliseconds: ms.round())) : null,
              ),
            ),
          ),
          Text(ViewerStrings.length(value.duration), style: style),
          IconButton(
            icon: Icon(value.volume == 0 ? Icons.volume_off : Icons.volume_up, color: palette.onMedia),
            tooltip: ViewerStrings.mute,
            onPressed: () => controller.setVolume(value.volume == 0 ? 1 : 0),
          ),
        ],
      ),
    );
  }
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

/// Back, the date over the time, Favorite (not on Hidden) and More; over a gradient.
class _TopBar extends ConsumerWidget {
  const _TopBar({required this.item, required this.scope, required this.marked, required this.onMark});

  final MediaItem? item;
  final Scope scope;
  final bool Function(MediaItem item, Mark mark) marked;
  final void Function(MediaItem item, Mark mark, {required bool on}) onMark;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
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
              if (item != null && scope.kind != ScopeKind.hidden) ...[
                _Pill(
                  child: IconButton(
                    icon: Icon(marked(item, Mark.favorite) ? Icons.favorite : Icons.favorite_border),
                    tooltip: ViewerStrings.favorite,
                    onPressed: () => onMark(item, Mark.favorite, on: !marked(item, Mark.favorite)),
                  ),
                ),
                const SizedBox(width: Space.s),
              ],
              _Pill(
                child: PopupMenuButton<void>(
                  icon: const Icon(Icons.more_vert),
                  tooltip: ViewerStrings.more,
                  enabled: item != null,
                  itemBuilder: (_) => [
                    if (scope.kind != ScopeKind.hidden)
                      PopupMenuItem(
                        child: const Text(ViewerStrings.addToAlbum),
                        onTap: () => addToAlbum(context, ref, {item!.id}),
                      ),
                    if (scope.kind != ScopeKind.hidden)
                      PopupMenuItem(
                        child: const Text(ViewerStrings.save),
                        onTap: () => saveItems(context, ref, {item!.id}),
                      ),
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

/// Share (not on Hidden), Hide or Unhide, Archive or Unarchive (not on Hidden) and, for
/// photos, HD.
class _BottomBar extends ConsumerWidget {
  const _BottomBar({required this.item, required this.scope, required this.marked, required this.onMark});

  final MediaItem? item;
  final Scope scope;
  final bool Function(MediaItem item, Mark mark) marked;
  final void Function(MediaItem item, Mark mark, {required bool on}) onMark;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = this.item;
    // Share and Archive are never offered for a hidden item, marked here or in Hidden.
    final hidden = item != null && marked(item, Mark.hidden);
    final archived = item != null && marked(item, Mark.archived);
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
            if (!hidden)
              IconAction(
                icon: Icons.share_outlined,
                label: ViewerStrings.share,
                // A video has no preview to share: its original goes, without asking.
                onPressed: item == null
                    ? null
                    : () => shareItems(context, ref, {item.id}, originals: item.kind == MediaKind.video ? true : null),
                color: palette.onMedia,
              ),
            IconAction(
              icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
              label: hidden ? ViewerStrings.unhide : ViewerStrings.hide,
              onPressed: item == null ? null : () => onMark(item, Mark.hidden, on: !hidden),
              color: palette.onMedia,
            ),
            if (!hidden)
              IconAction(
                icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
                label: archived ? ViewerStrings.unarchive : ViewerStrings.archive,
                onPressed: item == null ? null : () => onMark(item, Mark.archived, on: !archived),
                color: palette.onMedia,
              ),
            if (item?.kind == MediaKind.photo)
              IconAction(
                // Solid once the original shows.
                // Read only once asked for: watching it otherwise would download originals.
                icon:
                    item != null &&
                        ref.watch(_hdProvider.select((ids) => ids.contains(item.id))) &&
                        ref.watch(originalProvider(item.id)).value is OpenedPhoto
                    ? Icons.hd
                    : Icons.hd_outlined,
                label: ViewerStrings.hd,
                onPressed: item == null ? null : () => ref.read(_hdProvider.notifier).show(item.id),
                color: palette.onMedia,
              ),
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
