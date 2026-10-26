// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/thumb_hash.dart';

void main() {
  test('a ThumbHash from the engine decodes to the image colour and shape', () {
    // Encoded by the engine's ThumbHash.encode from a solid 40×20 image of RGB (230, 120, 30).
    final hash = Uint8List.fromList([
      95,
      220,
      2,
      4,
      128,
      136,
      120,
      136,
      112,
      136,
      135,
      114,
      120,
      131,
      137,
      128,
      5,
      167,
      104,
    ]);

    final (width, height, rgba) = thumbHashToRgba(hash);

    expect(width / height, closeTo(2, 0.35));
    final centre = ((height ~/ 2) * width + width ~/ 2) * 4;
    expect(rgba.sublist(centre, centre + 4), [
      within(distance: 12, from: 230),
      within(distance: 12, from: 120),
      within(distance: 12, from: 30),
      255,
    ]);
  });
}
