// SPDX-License-Identifier: GPL-3.0-or-later
//
// Frame timings for the timeline at full library size on a real device: flings
// down and back, then a scrub to a distant year.
//
// A fake engine serves 15,600 items (ten a day, 120 months) with generated
// thumbnails and a reply latency like the real engine's, so the run needs no
// fixtures and measures only the Flutter side. Run it in profile mode through
// `flutter drive` (its VM service connection is what `watchPerformance` needs;
// `flutter test` cannot reach it over wireless adb).
//
// `flutter drive` UNINSTALLS the app when it finishes, deleting its catalog, kept
// previews, albums and settings. Run it only on the emulator or a device without a
// real library, never on a phone or tablet in use:
//
//   cd app && flutter drive --no-dds --profile --driver=test_driver/integration_test.dart \
//     --target=integration_test/timeline_scroll_test.dart -d <device>
//
// The summary goes to build/integration_response_data.json, and to logcat
// (`adb logcat -s flutter`) as "timeline frames: …". The test turns on the semantics
// tree, which the app builds only under an accessibility service, so build times
// read high; compare runs with each other.

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:light_view/browse/timeline_page.dart';
import 'package:light_view/engine/engine_api.g.dart';

/// Distinct thumbnail files; tiles cycle through them, so the image cache keeps
/// decoding as the grid scrolls rather than serving every tile from memory.
const _thumbnails = 600;

class _FakeApi extends EngineHostApi {
  _FakeApi(this.thumbnails);

  final List<String> thumbnails;

  static final _days = [
    for (var i = 0; i < 120; i++)
      for (var day = 28; day >= 1; day -= 3) DateTime.utc(2026 - i ~/ 12, 12 - i % 12, day),
  ];

  static int _epochDay(DateTime date) => date.difference(DateTime.utc(1970)).inDays;

  @override
  Future<void> requestVisible(List<String> ids) async {}

  @override
  Future<List<DayMessage>> timelineDays(int? folderId) async => [
    for (final day in _days) DayMessage(epochDay: _epochDay(day), count: 10),
  ];

  @override
  Future<List<ItemMessage>> timelineItems(int fromEpochDay, int untilEpochDay, int? folderId) async {
    // About what a query and the channel take for a few hundred items.
    await Future<void>.delayed(const Duration(milliseconds: 30));
    return [
      for (final day in _days.where((d) => _epochDay(d) >= fromEpochDay && _epochDay(d) < untilEpochDay))
        for (var i = 0; i < 10; i++)
          ItemMessage(
            id: '${_epochDay(day)}-$i',
            isVideo: false,
            localDateTimeMillis: day.millisecondsSinceEpoch,
            name: 'IMG_$i.jpg',
            width: 320,
            height: 320,
            thumbnailPath: thumbnails[(_epochDay(day) * 10 + i) % thumbnails.length],
            thumbHash: _thumbHash(_epochDay(day) * 10 + i),
            isMotionPhoto: false,
            isLivePhoto: false,
            isFavorite: false,
            markable: true,
          ),
    ];
  }
}

/// A real ThumbHash with its last colour factor varied by [n], so every item has its
/// own, as real items do, and placeholders are not served from the image cache.
Uint8List _thumbHash(int n) => Uint8List.fromList(base64.decode('3OcRJYB4d3h/iIeHeEh3eIhw+j3A'))..last = n % 256;

/// Writes [count] distinct 320 px PNG thumbnails and returns their paths.
Future<List<String>> _makeThumbnails(int count) async {
  final dir = await Directory.systemTemp.createTemp('thumbs');
  return [
    for (var i = 0; i < count; i++)
      await () async {
        final recorder = ui.PictureRecorder();
        final canvas = Canvas(recorder);
        final hue = i * 360 / count;
        canvas.drawRect(
          const Rect.fromLTWH(0, 0, 320, 320),
          Paint()
            ..shader = ui.Gradient.linear(Offset.zero, const Offset(320, 320), [
              HSLColor.fromAHSL(1, hue, 0.6, 0.4).toColor(),
              HSLColor.fromAHSL(1, (hue + 90) % 360, 0.6, 0.7).toColor(),
            ]),
        );
        final image = await recorder.endRecording().toImage(320, 320);
        final png = await image.toByteData(format: ui.ImageByteFormat.png);
        final file = File('${dir.path}/$i.png');
        await file.writeAsBytes(png!.buffer.asUint8List());
        return file.path;
      }(),
  ];
}

void main() {
  final binding = IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('timeline frame timings while flinging and scrubbing', (tester) async {
    final api = _FakeApi(await tester.runAsync(() => _makeThumbnails(_thumbnails)) ?? const []);
    await tester.pumpWidget(
      MaterialApp(
        home: TimelinePage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();
    final grid = find.byType(CustomScrollView);

    await binding.watchPerformance(() async {
      for (var i = 0; i < 8; i++) {
        await tester.fling(grid, const Offset(0, -600), 4000);
        await tester.pumpAndSettle();
      }
      for (var i = 0; i < 4; i++) {
        await tester.fling(grid, const Offset(0, 600), 4000);
        await tester.pumpAndSettle();
      }
      // A short scroll shows the scrubber's thumb; then drag it most of the way down.
      await tester.drag(grid, const Offset(0, -50));
      await tester.pump();
      final thumb = tester.getRect(find.bySemanticsLabel('Scrub timeline')).centerRight - const Offset(10, 0);
      final drag = await tester.startGesture(thumb);
      for (var i = 0; i < 30; i++) {
        await drag.moveBy(const Offset(0, 15));
        await tester.pump(const Duration(milliseconds: 16));
      }
      await drag.up();
      await tester.pumpAndSettle();
    }, reportKey: 'timeline');

    final summary = binding.reportData!['timeline'] as Map<String, dynamic>;
    debugPrint('timeline frames: $summary');
    expect(summary['frame_count'], greaterThan(0));
  });
}
