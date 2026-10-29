// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:video_player/video_player.dart';

import '../browse/item_details_sheet.dart';
import '../browse/item_tile.dart';
import '../browse/selection.dart';
import '../browse/thumb_hash.dart';
import '../browse/timeline_items.dart';
import '../engine/engine_api.g.dart';
import '../formatting.dart';

/// Full-screen viewer over [items], starting at [initialIndex]: swipe between items
/// (across months, which load as they are reached), pinch to zoom photos, play videos
/// and motion photos, swipe down to close and up for details, and tap to hide the bars.
///
/// Photos show their master preview (about 1440 px). Only the page the user settles
/// on is opened: opening one without a master downloads it once, counted but never
/// blocked by the daily budget, so pages swiped past are never fetched. Zoom stops a
/// little past the master's own resolution; full-resolution zoom is not built yet.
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

  @override
  void initState() {
    super.initState();
    widget.items.addListener(_onItems);
  }

  @override
  void dispose() {
    widget.items.removeListener(_onItems);
    _pages.dispose();
    unawaited(SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge));
    super.dispose();
  }

  void _onItems() => setState(() {});

  void _toggleChrome() {
    setState(() => _chrome = !_chrome);
    unawaited(SystemChrome.setEnabledSystemUIMode(_chrome ? SystemUiMode.edgeToEdge : SystemUiMode.immersiveSticky));
  }

  Future<void> _toggleFavorite(ItemMessage item) async {
    final messenger = ScaffoldMessenger.of(context);
    final on = !item.isFavorite;
    final result = await widget.api.setMark([item.id], MarkKind.favorite, on);
    if (result.notReady.isNotEmpty) {
      messenger.showSnackBar(const SnackBar(content: Text('This item is still being indexed; try again soon.')));
      return;
    }
    if (mounted) setState(() => item.isFavorite = on);
  }

  /// Archives, hides or brings back the item, which then leaves the list it was in,
  /// so the viewer closes.
  Future<void> _markAndClose(ItemMessage item, MarkKind kind, bool on, String done) async {
    final messenger = ScaffoldMessenger.of(context);
    final navigator = Navigator.of(context);
    final result = await widget.api.setMark([item.id], kind, on);
    if (result.notReady.isNotEmpty) {
      messenger.showSnackBar(const SnackBar(content: Text('This item is still being indexed; try again soon.')));
      return;
    }
    messenger.showSnackBar(SnackBar(content: Text(done)));
    navigator.pop();
  }

  Future<void> _addToAlbum(ItemMessage item) async {
    final messenger = ScaffoldMessenger.of(context);
    final album = await pickAlbum(context, widget.api);
    if (album == null) return;
    final result = await widget.api.addToAlbum(album.id, [item.id]);
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          result.notReady.isNotEmpty
              ? 'This item is still being indexed; try again soon.'
              : result.outcome == AlbumOutcome.done
              ? 'Added to ${album.name}'
              : 'That album no longer exists.',
        ),
      ),
    );
  }

  List<Widget> _actions(ItemMessage? item) {
    final scope = widget.scope;
    return [
      if (item != null && scope is! HiddenScope)
        IconButton(
          tooltip: item.isFavorite ? 'Unfavorite' : 'Favorite',
          icon: Icon(item.isFavorite ? Icons.favorite : Icons.favorite_border),
          onPressed: () => _toggleFavorite(item),
        ),
      IconButton(tooltip: 'Details', icon: const Icon(Icons.info_outline), onPressed: _showDetails),
      if (item != null)
        PopupMenuButton<VoidCallback>(
          tooltip: 'More',
          onSelected: (action) => action(),
          itemBuilder: (context) => [
            if (scope is! HiddenScope) PopupMenuItem(value: () => _addToAlbum(item), child: const Text('Add to album')),
            if (scope is ArchiveScope)
              PopupMenuItem(
                value: () => _markAndClose(item, MarkKind.archived, false, 'Back in the timeline'),
                child: const Text('Unarchive'),
              )
            else if (scope is! HiddenScope)
              PopupMenuItem(
                value: () => _markAndClose(item, MarkKind.archived, true, 'Archived'),
                child: const Text('Archive'),
              ),
            if (scope is HiddenScope)
              PopupMenuItem(
                value: () => _markAndClose(item, MarkKind.hidden, false, 'No longer hidden'),
                child: const Text('Unhide'),
              )
            else
              PopupMenuItem(
                value: () => _markAndClose(item, MarkKind.hidden, true, 'Hidden'),
                child: const Text('Hide'),
              ),
          ],
        ),
    ];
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

  void _onDragUpdate(DragUpdateDetails details) {
    final delta = details.primaryDelta ?? 0;
    if (_dragIntent == _DragIntent.undecided && delta != 0) {
      _dragIntent = delta > 0 ? _DragIntent.dismiss : _DragIntent.details;
    }
    setState(() {
      _dragging = true;
      _drag += Offset(0, delta);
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
    return Theme(
      data: ThemeData.dark(useMaterial3: true),
      child: Scaffold(
        backgroundColor: Colors.black.withValues(alpha: 1 - shrink / 0.2),
        body: Stack(
          fit: StackFit.expand,
          children: [
            GestureDetector(
              onTap: _toggleChrome,
              onVerticalDragUpdate: _zoomed ? null : _onDragUpdate,
              onVerticalDragEnd: _zoomed ? null : (_) => _onDragEnd(),
              onVerticalDragCancel: _zoomed ? null : _onDragEnd,
              child: AnimatedContainer(
                duration: _dragging ? Duration.zero : const Duration(milliseconds: 200),
                curve: Curves.easeOut,
                transformAlignment: Alignment.center,
                transform: Matrix4.translationValues(0, down, 0)..scaleByDouble(1 - shrink, 1 - shrink, 1, 1),
                child: NotificationListener<ScrollNotification>(
                  onNotification: _onPageScroll,
                  child: PageView.builder(
                    controller: _pages,
                    physics: _zoomed ? const NeverScrollableScrollPhysics() : const PageScrollPhysics(),
                    itemCount: widget.items.length,
                    onPageChanged: (index) => setState(() {
                      _index = index;
                      _zoomed = false;
                    }),
                    itemBuilder: (context, index) {
                      final item = widget.items[index];
                      if (item == null) return const Center(child: CircularProgressIndicator());
                      return _ViewerItem(
                        key: ValueKey(item.id),
                        api: widget.api,
                        item: item,
                        active: index == _settled,
                        onZoomChanged: (zoomed) {
                          if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
                        },
                      );
                    },
                  ),
                ),
              ),
            ),
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              child: IgnorePointer(
                ignoring: !_chrome,
                child: AnimatedOpacity(
                  opacity: _chrome && down == 0 ? 1 : 0,
                  duration: const Duration(milliseconds: 150),
                  child: AppBar(
                    backgroundColor: Colors.black38,
                    title: Text(item?.name ?? '', overflow: TextOverflow.ellipsis),
                    actions: _actions(item),
                  ),
                ),
              ),
            ),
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
    required this.onZoomChanged,
  });

  final EngineHostApi api;
  final ItemMessage item;

  /// Whether this is the page the viewer rests on. A page is opened the first time
  /// it becomes active and stays open after.
  final bool active;
  final ValueChanged<bool> onZoomChanged;

  @override
  State<_ViewerItem> createState() => _ViewerItemState();
}

/// What opening an item gave, checked once where it crosses the Pigeon bridge.
sealed class _Opened {
  const _Opened();

  factory _Opened.from(OpenItemMessage message) => switch (message.outcome) {
    OpenOutcome.photo => _Photo(message.masterPath!, message.width!, message.height!, message.motionClipUri),
    OpenOutcome.video => _Video(message.videoUri!, message.posterPath),
    OpenOutcome.undecodable => _Failed('This phone cannot display this file.\n${message.reason ?? ''}'),
    OpenOutcome.unavailable => _Failed(
      'The original cannot be read right now (${message.reason ?? 'unavailable'}).',
      canRetry: true,
    ),
    OpenOutcome.gone => const _Failed('This file is no longer in the library.'),
    OpenOutcome.waitingForWifi => const _Failed(
      'Mobile data is set to download nothing. Connect to Wi-Fi, or change it in Library › Downloads.',
      canRetry: true,
    ),
  };
}

class _Photo extends _Opened {
  const _Photo(this.masterPath, this.width, this.height, this.motionClipUri);

  final String masterPath;
  final int width;
  final int height;
  final String? motionClipUri;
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
  bool _playingMotion = false;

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

  Future<_Opened> _open() async => _Opened.from(await widget.api.openItem(widget.item.id));

  void _retry() => setState(() {
    _opened = _open();
  });

  @override
  Widget build(BuildContext context) {
    return itemHero(widget.item, _content());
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
              else if (_opened != null)
                const Center(child: CircularProgressIndicator()),
            ],
          );
        }
        return switch (opened) {
          _Photo(:final motionClipUri) => Stack(
            fit: StackFit.expand,
            children: [
              _ZoomablePhoto(
                path: opened.masterPath,
                width: opened.width,
                height: opened.height,
                onZoomChanged: widget.onZoomChanged,
              ),
              if (_playingMotion && motionClipUri != null)
                _VideoView(
                  uri: motionClipUri,
                  autoplay: true,
                  onFinished: () => setState(() => _playingMotion = false),
                ),
              if (motionClipUri != null && !_playingMotion)
                Positioned(
                  bottom: 32,
                  left: 0,
                  right: 0,
                  child: Center(
                    child: FilledButton.tonalIcon(
                      onPressed: () => setState(() => _playingMotion = true),
                      icon: const Icon(Icons.motion_photos_on_outlined),
                      label: const Text('Play motion'),
                    ),
                  ),
                ),
            ],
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

/// The grid thumbnail (or its ThumbHash), scaled to fit, while the master loads. It
/// uses the grid's image provider, so a thumbnail already on screen shows at once.
class _Placeholder extends StatelessWidget {
  const _Placeholder({required this.item});

  final ItemMessage item;

  @override
  Widget build(BuildContext context) {
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context));
    final hash = item.thumbHash;
    if (thumbnail != null) return Image(image: thumbnail, fit: BoxFit.contain, gaplessPlayback: true);
    if (hash != null) return Image(image: ThumbHashImage(hash), fit: BoxFit.contain);
    return const SizedBox.expand();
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

/// A master preview with pinch and double-tap zoom, up to a little past 1:1 pixels.
class _ZoomablePhoto extends StatefulWidget {
  const _ZoomablePhoto({required this.path, required this.width, required this.height, required this.onZoomChanged});

  final String path;
  final int width;
  final int height;
  final ValueChanged<bool> onZoomChanged;

  @override
  State<_ZoomablePhoto> createState() => _ZoomablePhotoState();
}

class _ZoomablePhotoState extends State<_ZoomablePhoto> {
  final _transform = TransformationController();
  TapDownDetails? _doubleTap;

  @override
  void dispose() {
    _transform.dispose();
    super.dispose();
  }

  bool get _zoomed => _transform.value.getMaxScaleOnAxis() > 1.01;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        // Scale at which one master pixel covers one screen pixel when fitted.
        final dpr = MediaQuery.devicePixelRatioOf(context);
        final fitted = math.min(constraints.maxWidth / widget.width, constraints.maxHeight / widget.height) * dpr;
        final maxScale = math.max(1.0, 1.5 / fitted);
        return GestureDetector(
          onDoubleTapDown: (details) => _doubleTap = details,
          onDoubleTap: () => _toggleZoom(maxScale),
          child: InteractiveViewer(
            transformationController: _transform,
            maxScale: maxScale,
            panEnabled: _zoomed,
            onInteractionEnd: (_) {
              setState(() {});
              widget.onZoomChanged(_zoomed);
            },
            child: SizedBox.expand(child: Image.file(File(widget.path), fit: BoxFit.contain, gaplessPlayback: true)),
          ),
        );
      },
    );
  }

  void _toggleZoom(double maxScale) {
    if (_zoomed) {
      _transform.value = Matrix4.identity();
    } else {
      final at = _doubleTap?.localPosition ?? Offset.zero;
      final scale = math.min(2.5, maxScale);
      _transform.value = Matrix4.identity()
        ..translateByDouble(-at.dx * (scale - 1), -at.dy * (scale - 1), 0, 1)
        ..scaleByDouble(scale, scale, 1, 1);
    }
    setState(() {});
    widget.onZoomChanged(_zoomed);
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
          Positioned(left: 0, right: 0, bottom: 24, child: _VideoControls(controller: _controller)),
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
