// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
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
/// little past the master's own resolution; **View original** (in the top bar, or
/// offered at full zoom) downloads the original and zooms on up to 4096 px. Motion
/// photos and Live Photos play from the motion icon in the top bar.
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

/// What the top bar asks of the page showing [itemId].
class _Command {
  const _Command(this.itemId, this.kind);

  final String itemId;
  final _CommandKind kind;
}

enum _CommandKind { playMotion, viewOriginal }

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

  /// Top-bar actions for the page they concern; each page listens for its own.
  final _commands = ValueNotifier<_Command?>(null);

  @override
  void initState() {
    super.initState();
    widget.items.addListener(_onItems);
  }

  @override
  void dispose() {
    widget.items.removeListener(_onItems);
    _pages.dispose();
    _commands.dispose();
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

  Future<void> _save(ItemMessage item) async {
    final messenger = ScaffoldMessenger.of(context);
    messenger.showSnackBar(const SnackBar(content: Text('Saving the original…')));
    final result = await widget.api.saveOriginal(item.id);
    messenger
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          content: Text(switch (result.outcome) {
            SaveOutcome.saved => 'Saved to ${result.where}',
            SaveOutcome.unavailable => 'The original cannot be read right now (${result.reason}).',
            SaveOutcome.failed => 'Could not save: ${result.reason}',
          }),
        ),
      );
  }

  List<Widget> _actions(ItemMessage? item) {
    final scope = widget.scope;
    final moves = item != null && !item.isVideo && (item.isMotionPhoto || item.isLivePhoto);
    return [
      if (moves)
        IconButton(
          tooltip: 'Play motion',
          icon: Icon(item.isLivePhoto ? Icons.motion_photos_auto_outlined : Icons.motion_photos_on_outlined),
          onPressed: () => _commands.value = _Command(item.id, _CommandKind.playMotion),
        ),
      if (item != null && !item.isVideo)
        IconButton(
          tooltip: 'View original',
          icon: const Icon(Icons.hd_outlined),
          onPressed: () => _commands.value = _Command(item.id, _CommandKind.viewOriginal),
        ),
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
            // Hidden items stay out of Downloads, which every app with storage access can read.
            if (scope is! HiddenScope)
              PopupMenuItem(value: () => _save(item), child: const Text('Save original to phone')),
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
                        commands: _commands,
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
    required this.commands,
    required this.onZoomChanged,
  });

  final EngineHostApi api;
  final ItemMessage item;

  /// Top-bar actions; the page acts on those for its item.
  final ValueListenable<_Command?> commands;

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
      'Mobile data is set to download nothing. Connect to Wi-Fi, or change it in Library › Downloads.',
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
  bool _playingMotion = false;

  /// Null until the user asks for the original.
  Future<OriginalMessage>? _original;

  /// The master is zoomed as far as it goes, so the original is offered.
  bool _atMasterLimit = false;

  @override
  void initState() {
    super.initState();
    if (widget.active) _opened = _open();
    widget.commands.addListener(_onCommand);
  }

  @override
  void didUpdateWidget(_ViewerItem oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && _opened == null) _opened = _open();
    if (oldWidget.commands != widget.commands) {
      oldWidget.commands.removeListener(_onCommand);
      widget.commands.addListener(_onCommand);
    }
  }

  @override
  void dispose() {
    widget.commands.removeListener(_onCommand);
    super.dispose();
  }

  void _onCommand() {
    final command = widget.commands.value;
    if (command == null || command.itemId != widget.item.id) return;
    switch (command.kind) {
      case _CommandKind.playMotion:
        setState(() => _playingMotion = true);
      case _CommandKind.viewOriginal:
        _viewOriginal();
    }
  }

  void _viewOriginal() {
    if (_original != null) return;
    setState(() {
      _original = widget.api.viewOriginal(widget.item.id);
    });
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
              // A photo without a master downloads now; a kept one opens before this shows.
              else if (_opened != null)
                Positioned(
                  bottom: 32,
                  left: 0,
                  right: 0,
                  child: Center(
                    child: _DownloadProgress(
                      api: widget.api,
                      itemId: widget.item.id,
                      label: 'Downloading',
                      waiting: 'Opening…',
                    ),
                  ),
                ),
            ],
          );
        }
        return switch (opened) {
          _Photo(:final motionClipUri) => FutureBuilder<OriginalMessage>(
            future: _original,
            builder: (context, original) => Stack(
              fit: StackFit.expand,
              children: [
                // One widget for the master and then the original, so the zoom and position
                // carry over: both fit the same box, so the same transform frames the same part.
                switch (original.data) {
                  OriginalMessage(outcome: OriginalOutcome.ready, :final path?, :final width?, :final height?) =>
                    _ZoomablePhoto(path: path, width: width, height: height, onZoomChanged: widget.onZoomChanged),
                  _ => _ZoomablePhoto(
                    path: opened.masterPath,
                    width: opened.width,
                    height: opened.height,
                    onZoomChanged: widget.onZoomChanged,
                    onAtLimit: (atLimit) {
                      if (atLimit != _atMasterLimit) setState(() => _atMasterLimit = atLimit);
                    },
                  ),
                },
                if (_playingMotion && motionClipUri != null)
                  _VideoView(
                    uri: motionClipUri,
                    autoplay: true,
                    onFinished: () => setState(() => _playingMotion = false),
                  ),
                if (_original != null && original.connectionState != ConnectionState.done)
                  Positioned(
                    bottom: 32,
                    left: 0,
                    right: 0,
                    child: Center(
                      child: _DownloadProgress(
                        api: widget.api,
                        itemId: widget.item.id,
                        label: 'Downloading original',
                        waiting: 'Preparing the original…',
                      ),
                    ),
                  )
                else if (original.data case OriginalMessage(:final outcome) when outcome != OriginalOutcome.ready)
                  Positioned(
                    bottom: 32,
                    left: 0,
                    right: 0,
                    child: Center(child: _Chip(_originalFailure(original.data!))),
                  )
                else if (_original == null && _atMasterLimit)
                  Positioned(
                    bottom: 32,
                    left: 0,
                    right: 0,
                    child: Center(
                      child: FilledButton.tonalIcon(
                        onPressed: _viewOriginal,
                        icon: const Icon(Icons.hd_outlined),
                        label: Text(
                          'View original for more detail'
                          '${opened.originalBytes == null ? '' : ' · ${formatBytes(opened.originalBytes!)}'}',
                        ),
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

/// A short message over the photo.
class _Chip extends StatelessWidget {
  const _Chip(this.text);

  final String text;

  @override
  Widget build(BuildContext context) => Container(
    padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
    decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(20)),
    child: Text(text),
  );
}

/// What the engine is downloading for [itemId] as the user opens it: "[label] ·
/// 1.2 MB of 6.2 MB" over a progress bar, from the engine's activity, asked three times
/// a second. Until the download starts (or when nothing needs downloading), [waiting].
class _DownloadProgress extends StatefulWidget {
  const _DownloadProgress({required this.api, required this.itemId, required this.label, required this.waiting});

  final EngineHostApi api;
  final String itemId;
  final String label;
  final String waiting;

  @override
  State<_DownloadProgress> createState() => _DownloadProgressState();
}

class _DownloadProgressState extends State<_DownloadProgress> {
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
    final text = switch (work) {
      null => widget.waiting,
      _ when total != null && total > 0 => '${widget.label} · ${formatBytes(work.bytesRead)} of ${formatBytes(total)}',
      _ => '${widget.label} · ${formatBytes(work.bytesRead)}',
    };
    return Container(
      width: 280,
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
      decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(16)),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(text, textAlign: TextAlign.center),
          const SizedBox(height: 8),
          LinearProgressIndicator(
            value: work != null && total != null && total > 0 ? (work.bytesRead / total).clamp(0.0, 1.0) : null,
          ),
        ],
      ),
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

/// A photo with pinch and double-tap zoom, up to a little past 1:1 pixels.
class _ZoomablePhoto extends StatefulWidget {
  const _ZoomablePhoto({
    required this.path,
    required this.width,
    required this.height,
    required this.onZoomChanged,
    this.onAtLimit,
  });

  final String path;
  final int width;
  final int height;
  final ValueChanged<bool> onZoomChanged;

  /// Told whether the photo is zoomed as far as it goes, after each gesture.
  final ValueChanged<bool>? onAtLimit;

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
              widget.onAtLimit?.call(_transform.value.getMaxScaleOnAxis() >= maxScale * 0.95);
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
