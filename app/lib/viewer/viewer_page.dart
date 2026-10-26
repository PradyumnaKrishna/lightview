// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:video_player/video_player.dart';

import '../browse/item_details_sheet.dart';
import '../browse/item_tile.dart';
import '../browse/thumb_hash.dart';
import '../engine/engine_api.g.dart';

/// Full-screen viewer over [items], starting at [initialIndex]: swipe between items,
/// pinch to zoom photos, play videos and motion photos, and show details.
///
/// Photos show their master preview (about 1440 px); opening one without a master
/// downloads it once, counted but never blocked by the daily budget. Zoom stops a
/// little past the master's own resolution; full-resolution zoom is not built yet.
class ViewerPage extends StatefulWidget {
  const ViewerPage({super.key, required this.api, required this.items, required this.initialIndex});

  final EngineHostApi api;
  final List<ItemMessage> items;
  final int initialIndex;

  @override
  State<ViewerPage> createState() => _ViewerPageState();
}

class _ViewerPageState extends State<ViewerPage> {
  late final _pages = PageController(initialPage: widget.initialIndex);
  late int _index = widget.initialIndex;

  /// While a photo is zoomed in, drags pan it instead of changing page.
  bool _zoomed = false;

  @override
  void dispose() {
    _pages.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final item = widget.items[_index];
    return Theme(
      data: ThemeData.dark(useMaterial3: true),
      child: Scaffold(
        backgroundColor: Colors.black,
        extendBodyBehindAppBar: true,
        appBar: AppBar(
          backgroundColor: Colors.black38,
          title: Text(item.name, overflow: TextOverflow.ellipsis),
          actions: [
            IconButton(
              tooltip: 'Details',
              icon: const Icon(Icons.info_outline),
              onPressed: () => showItemDetails(context, widget.api, item.id),
            ),
          ],
        ),
        body: PageView.builder(
          controller: _pages,
          physics: _zoomed ? const NeverScrollableScrollPhysics() : const PageScrollPhysics(),
          itemCount: widget.items.length,
          onPageChanged: (index) => setState(() {
            _index = index;
            _zoomed = false;
          }),
          itemBuilder: (context, index) => _ViewerItem(
            key: ValueKey(widget.items[index].id),
            api: widget.api,
            item: widget.items[index],
            onZoomChanged: (zoomed) {
              if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
            },
          ),
        ),
      ),
    );
  }
}

/// One page: the item's thumbnail at once, then what [EngineHostApi.openItem] gives.
class _ViewerItem extends StatefulWidget {
  const _ViewerItem({super.key, required this.api, required this.item, required this.onZoomChanged});

  final EngineHostApi api;
  final ItemMessage item;
  final ValueChanged<bool> onZoomChanged;

  @override
  State<_ViewerItem> createState() => _ViewerItemState();
}

class _ViewerItemState extends State<_ViewerItem> {
  late final Future<OpenItemMessage> _opened = widget.api.openItem(widget.item.id);
  bool _playingMotion = false;

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<OpenItemMessage>(
      future: _opened,
      builder: (context, snapshot) {
        final opened = snapshot.data;
        if (opened == null) {
          return Stack(
            fit: StackFit.expand,
            children: [
              _Placeholder(item: widget.item),
              if (snapshot.hasError)
                _Notice('Could not open this item: ${snapshot.error}')
              else
                const Center(child: CircularProgressIndicator()),
            ],
          );
        }
        return switch (opened.outcome) {
          OpenOutcome.photo => Stack(
            fit: StackFit.expand,
            children: [
              _ZoomablePhoto(
                path: opened.masterPath!,
                width: opened.width!,
                height: opened.height!,
                onZoomChanged: widget.onZoomChanged,
              ),
              if (_playingMotion)
                _VideoView(
                  uri: opened.motionClipUri!,
                  autoplay: true,
                  onFinished: () => setState(() => _playingMotion = false),
                ),
              if (opened.motionClipUri != null && !_playingMotion)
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
          OpenOutcome.video => _VideoView(uri: opened.videoUri!, posterPath: opened.posterPath),
          OpenOutcome.undecodable => _withPlaceholder('This phone cannot display this file.\n${opened.reason ?? ''}'),
          OpenOutcome.unavailable => _withPlaceholder(
            'The original cannot be read right now (${opened.reason ?? 'unavailable'}). Check the connection and try again.',
          ),
          OpenOutcome.gone => _withPlaceholder('This file is no longer in the library.'),
        };
      },
    );
  }

  Widget _withPlaceholder(String message) => Stack(
    fit: StackFit.expand,
    children: [
      _Placeholder(item: widget.item),
      _Notice(message),
    ],
  );
}

/// The grid thumbnail (or its ThumbHash), scaled to fit, while the master loads.
class _Placeholder extends StatelessWidget {
  const _Placeholder({required this.item});

  final ItemMessage item;

  @override
  Widget build(BuildContext context) {
    final path = item.thumbnailPath;
    final hash = item.thumbHash;
    if (path != null) return Image.file(File(path), fit: BoxFit.contain, gaplessPlayback: true);
    if (hash != null) return Image(image: ThumbHashImage(hash), fit: BoxFit.contain);
    return const SizedBox.expand();
  }
}

class _Notice extends StatelessWidget {
  const _Notice(this.message);

  final String message;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Container(
        margin: const EdgeInsets.all(24),
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(8)),
        child: Text(message, textAlign: TextAlign.center),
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
