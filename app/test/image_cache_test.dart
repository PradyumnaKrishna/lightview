// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:ui' show ImageByteFormat;

import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/ui/image_cache.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('photos the viewer shows never push a thumbnail out', () async {
    final image = await createTestImage();
    ImageStreamCompleter loaded() => OneFrameImageStreamCompleter(SynchronousFuture(ImageInfo(image: image.clone())));
    final cache = SplitImageCache()..maximumSize = 1;
    final thumbnail = Object();
    cache.putIfAbsent(thumbnail, loaded);
    for (var i = 0; i <= SplitImageCache.viewerImages; i++) {
      cache.putIfAbsent(ViewerImage('$i.webp'), loaded);
    }
    expect(cache.containsKey(thumbnail), isTrue);
  });

  test('ViewerImage keys distinguish the decode size', () {
    expect(ViewerImage('a.jpg', maxSide: 1024), isNot(ViewerImage('a.jpg')));
    expect(ViewerImage('a.jpg', maxSide: 1024), ViewerImage('a.jpg', maxSide: 1024));
    expect(ViewerImage('a.jpg', maxSide: 1024).hashCode, ViewerImage('a.jpg', maxSide: 1024).hashCode);
  });

  test('a photo read by the engine is decoded no larger than asked', () async {
    final photo = await createTestImage(width: 40, height: 20);
    final bytes = (await photo.toByteData(format: ImageByteFormat.png))!.buffer.asUint8List();
    final shown = Completer<ImageInfo>();
    LoadedViewerImage(
      'a',
      (_) async => bytes,
      maxSide: 10,
    ).resolve(ImageConfiguration.empty).addListener(ImageStreamListener((image, _) => shown.complete(image)));
    final image = (await shown.future).image;
    expect((image.width, image.height), (10, 5));
  });
}
