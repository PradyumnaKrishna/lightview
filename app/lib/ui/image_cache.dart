// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';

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

/// Decoded, a preview takes about 11 MB on a tablet and an original 50 to 67 MB.
class ViewerImage extends FileImage {
  ViewerImage(String path) : super(File(path));
}

/// The viewer's photos get a small cache of their own, so they can't push out a screen of grid
/// thumbnails and swiping back finds the last few decoded.
class SplitImageCache extends ImageCache {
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
  }) => key is ViewerImage
      ? _viewer.putIfAbsent(key, loader, onError: onError)
      : super.putIfAbsent(key, loader, onError: onError);

  @override
  bool evict(Object key, {bool includeLive = true}) =>
      key is ViewerImage ? _viewer.evict(key, includeLive: includeLive) : super.evict(key, includeLive: includeLive);

  @override
  bool containsKey(Object key) => key is ViewerImage ? _viewer.containsKey(key) : super.containsKey(key);

  @override
  ImageCacheStatus statusForKey(Object key) => key is ViewerImage ? _viewer.statusForKey(key) : super.statusForKey(key);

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
