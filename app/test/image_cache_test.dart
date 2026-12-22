// SPDX-License-Identifier: GPL-3.0-or-later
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
}
