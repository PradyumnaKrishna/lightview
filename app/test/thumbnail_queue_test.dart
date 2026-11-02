// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/thumbnail_queue.dart';

void main() {
  test('thumbnails on screen decode first, top to bottom, then the nearest off screen', () async {
    final queue = ThumbnailQueue(parallel: 2)..visible = (first: 10, end: 20);
    final started = <int>[];
    final turns = {
      for (final order in [25, 12, 4, 10, 11, 21]) order: queue.request(order, () => started.add(order)),
    };
    await Future<void>.delayed(Duration.zero);
    expect(started, [10, 11]);

    turns[10]!.end();
    turns[11]!.end();
    turns[12]!.end();
    turns[21]!.end();

    expect(started, [10, 11, 12, 21, 25, 4]);
  });
}
