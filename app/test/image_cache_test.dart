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
}
