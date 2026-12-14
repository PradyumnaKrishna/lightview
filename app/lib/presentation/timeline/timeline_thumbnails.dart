// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math';

import 'package:flutter/material.dart';

import '../../domain/models/media_item.dart';
import '../../ui/image_cache.dart';
import 'phone_thumbnail.dart';

/// Hands out decode turns, [parallel] at a time, in the order the eye meets tiles: on screen
/// from the leading edge, then ahead, then behind. Otherwise every built tile (two screens
/// either side) decodes at once and those in view wait.
class ThumbnailQueue {
  ThumbnailQueue({this.parallel = 4, this.onScreenReady});

  final int parallel;

  final VoidCallback? onScreenReady;

  ({int first, int end}) get visible => _visible;
  set visible(({int first, int end}) visible) {
    _visible = visible;
    _checkScreen();
  }

  ({int first, int end}) _visible = (first: 0, end: 0);

  Set<int>? _shown = {};

  bool forward = true;

  final _waiting = <ThumbnailTurn>[];
  var _running = 0;
  var _choosing = false;

  ThumbnailTurn request(int order, VoidCallback start) {
    final turn = ThumbnailTurn._(this, order, start);
    _waiting.add(turn);
    // Chosen once the frame's tiles have all asked, so the order holds across them.
    if (!_choosing) {
      _choosing = true;
      scheduleMicrotask(_next);
    }
    return turn;
  }

  int _rank(int order) {
    final (:first, :end) = visible;
    if (order >= first && order < end) return forward ? order - first : end - 1 - order;
    final ahead = forward ? order >= end : order < first;
    final distance = order < first ? first - order : order - end;
    return (ahead ? 1 << 30 : 1 << 40) + distance;
  }

  void shown(int order) {
    if (onScreenReady == null || !(_shown?.add(order) ?? false)) return;
    _checkScreen();
  }

  void _checkScreen() {
    final shown = _shown;
    final (:first, :end) = _visible;
    if (onScreenReady == null || shown == null || end <= first) return;
    for (var order = first; order < end; order++) {
      if (!shown.contains(order)) return;
    }
    _shown = null;
    onScreenReady!();
  }

  void _next() {
    _choosing = false;
    // Twice as many until the first screen is ready: the app's start waits for them.
    final limit = onScreenReady != null && _shown != null ? 2 * parallel : parallel;
    while (_running < limit && _waiting.isNotEmpty) {
      final turn = _waiting.reduce((a, b) => _rank(a.order) <= _rank(b.order) ? a : b);
      _waiting.remove(turn);
      _running++;
      turn._running = true;
      turn._start();
    }
  }
}

class ThumbnailTurn {
  ThumbnailTurn._(this._queue, this.order, this._start);

  final ThumbnailQueue _queue;
  final int order;
  final VoidCallback _start;
  var _running = false;
  var _ended = false;

  void end() {
    if (_ended) return;
    _ended = true;
    if (_running) {
      _queue._running--;
      _queue._next();
    } else {
      _queue._waiting.remove(this);
    }
  }
}

/// Shows at once, with no fade, when the image cache already holds the image.
class QueuedThumbnail extends StatefulWidget {
  const QueuedThumbnail({
    super.key,
    required this.queue,
    required this.order,
    required this.image,
    required this.builder,
  });

  final ThumbnailQueue queue;

  final int order;

  final ImageProvider? image;
  final Widget Function(BuildContext context, ImageProvider? image, bool waiting) builder;

  @override
  State<QueuedThumbnail> createState() => _QueuedThumbnailState();
}

class _QueuedThumbnailState extends State<QueuedThumbnail> {
  ThumbnailTurn? _turn;
  ImageStream? _stream;
  ImageStreamListener? _listener;
  bool _ready = false;

  @override
  void initState() {
    super.initState();
    thumbnailsShown.addListener(_shownChanged);
    _ask();
  }

  @override
  void didUpdateWidget(QueuedThumbnail oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.image != oldWidget.image) {
      _release();
      _ask();
    }
  }

  @override
  void dispose() {
    thumbnailsShown.removeListener(_shownChanged);
    _release();
    super.dispose();
  }

  void _shownChanged() => setState(() {
    _release();
    _ask();
  });

  void _ask() {
    final image = widget.image;
    if (!thumbnailsShown.value) {
      _ready = false;
      return;
    }
    _ready = image == null || _isCached(image);
    if (_ready) {
      widget.queue.shown(widget.order);
    } else {
      _turn = widget.queue.request(widget.order, () => _decode(image!));
    }
  }

  void _decode(ImageProvider image) {
    if (!mounted) return _turn?.end();
    final stream = _stream = image.resolve(createLocalImageConfiguration(context));
    final listener = _listener = ImageStreamListener((_, _) => _done(), onError: (_, _) => _done());
    stream.addListener(listener);
  }

  void _done() {
    _turn?.end();
    _turn = null;
    widget.queue.shown(widget.order);
    if (mounted && !_ready) setState(() => _ready = true);
  }

  void _release() {
    _turn?.end();
    _turn = null;
    if (_listener case final listener?) _stream?.removeListener(listener);
    _stream = null;
    _listener = null;
  }

  @override
  Widget build(BuildContext context) => widget.builder(context, _ready ? widget.image : null, !_ready);
}

/// File images find their cache key synchronously, so this costs only a lookup.
bool _isCached(ImageProvider image) {
  Object? key;
  unawaited(image.obtainKey(ImageConfiguration.empty).then((k) => key = k));
  return key != null && PaintingBinding.instance.imageCache.containsKey(key!);
}

/// The short side of the thumbnails the engine makes (`Previews.THUMB_SHORT_EDGE`).
const thumbnailShortSide = 320;

/// Decode sizes round up to 64 px steps (at most the thumbnail's own), so pinching
/// between column counts reuses decodes. A phone item's comes from Android through [phone].
ImageProvider? tileThumbnail(MediaItem item, double extent, double pixelRatio, PhoneThumbnailLoader phone) {
  final side = min(thumbnailShortSide, (extent * pixelRatio / 64).ceil() * 64);
  final path = item.thumbnailPath;
  if (path == null) return item.onPhone ? PhoneThumbnail(item.id, side, phone) : null;
  final landscape = item.width >= item.height;
  return ResizeImage.resizeIfNeeded(landscape ? null : side, landscape ? side : null, FileImage(File(path)));
}
