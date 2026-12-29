// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math';
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';

/// Gives decoded images back once the app has been out of sight for a minute: behind other
/// apps the activity, and every GPU texture it decoded, stays alive while background work runs.
class ImageBinding extends WidgetsFlutterBinding {
  Timer? _hiding;

  @override
  ImageCache createImageCache() => SplitImageCache();

  @override
  void handleAppLifecycleStateChanged(AppLifecycleState state) {
    super.handleAppLifecycleStateChanged(state);
    _hiding?.cancel();
    _hiding = null;
    if (state != AppLifecycleState.paused) {
      _thumbnailsShown.value = true;
      return;
    }
    // Not at once, so a quick trip to another app comes back to tiles already drawn.
    _hiding = Timer(const Duration(minutes: 1), () {
      _thumbnailsShown.value = false;
      imageCache.clear();
      scheduleForcedFrame();
    });
  }
}

/// False while [ImageBinding] has the grid's tiles let go of their thumbnails; they decode
/// them again from their files once it is true.
ValueListenable<bool> get thumbnailsShown => _thumbnailsShown;
final _thumbnailsShown = ValueNotifier(true);

/// Kept in the viewer's side of [SplitImageCache].
abstract interface class ViewerKey {}

/// Decoded, a preview takes about 11 MB on a tablet and an original 50 to 67 MB.
/// [maxSide] bounds the decode: a phone's original, shown where it is, can be 50 MP.
class ViewerImage extends FileImage implements ViewerKey {
  ViewerImage(String path, {this.maxSide}) : super(File(path));

  final int? maxSide;

  @override
  ImageStreamCompleter loadImage(FileImage key, ImageDecoderCallback decode) => super.loadImage(key, switch (maxSide) {
    final most? => (buffer, {getTargetSize}) => _decodeWithin(most, buffer, decode),
    null => decode,
  });

  @override
  bool operator ==(Object other) =>
      other is ViewerImage && other.file.path == file.path && other.scale == scale && other.maxSide == maxSide;

  @override
  int get hashCode => Object.hash(file.path, scale, maxSide);
}

Future<ui.Codec> _decodeWithin(int most, ui.ImmutableBuffer buffer, ImageDecoderCallback decode) => decode(
  buffer,
  getTargetSize: (width, height) {
    final long = max(width, height);
    if (long <= most) return ui.TargetImageSize(width: width, height: height);
    return ui.TargetImageSize(width: width * most ~/ long, height: height * most ~/ long);
  },
);

/// A photo only [_load] can read, as other apps' files in Android's trash are.
@immutable
class LoadedViewerImage extends ImageProvider<LoadedViewerImage> implements ViewerKey {
  const LoadedViewerImage(this.itemId, this._load, {required this.maxSide});

  final String itemId;
  final Future<Uint8List?> Function(String itemId) _load;
  final int maxSide;

  @override
  Future<LoadedViewerImage> obtainKey(ImageConfiguration configuration) => SynchronousFuture(this);

  @override
  ImageStreamCompleter loadImage(LoadedViewerImage key, ImageDecoderCallback decode) =>
      MultiFrameImageStreamCompleter(codec: _codec(decode), scale: 1);

  Future<ui.Codec> _codec(ImageDecoderCallback decode) async {
    final bytes = await _load(itemId);
    if (bytes == null) throw StateError('No file for $itemId');
    return _decodeWithin(maxSide, await ui.ImmutableBuffer.fromUint8List(bytes), decode);
  }

  @override
  bool operator ==(Object other) => other is LoadedViewerImage && other.itemId == itemId && other.maxSide == maxSide;

  @override
  int get hashCode => Object.hash(itemId, maxSide);
}

/// The viewer's photos get a small cache of their own, so they can't push out a screen of grid
/// thumbnails and swiping back finds the last few decoded.
class SplitImageCache extends ImageCache {
  /// About five screens of grid tiles; Flutter's 100 MB default stays on the GPU as memory the grid needn't hold.
  SplitImageCache() {
    maximumSizeBytes = gridBytes;
  }

  static const gridBytes = 48 << 20;

  /// The photo shown, both its neighbours and two behind, within [viewerBytes].
  static const viewerImages = 5;
  static const viewerBytes = 120 << 20;

  final _viewer = ImageCache()
    ..maximumSize = viewerImages
    ..maximumSizeBytes = viewerBytes;

  @override
  ImageStreamCompleter? putIfAbsent(
    Object key,
    ImageStreamCompleter Function() loader, {
    ImageErrorListener? onError,
  }) => key is ViewerKey
      ? _viewer.putIfAbsent(key, loader, onError: onError)
      : super.putIfAbsent(key, loader, onError: onError);

  @override
  bool evict(Object key, {bool includeLive = true}) =>
      key is ViewerKey ? _viewer.evict(key, includeLive: includeLive) : super.evict(key, includeLive: includeLive);

  @override
  bool containsKey(Object key) => key is ViewerKey ? _viewer.containsKey(key) : super.containsKey(key);

  @override
  ImageCacheStatus statusForKey(Object key) => key is ViewerKey ? _viewer.statusForKey(key) : super.statusForKey(key);

  void clearViewer() => _viewer.clear();

  @override
  void clear() {
    _viewer.clear();
    super.clear();
  }

  @override
  void clearLiveImages() {
    _viewer.clearLiveImages();
    super.clearLiveImages();
  }
}
