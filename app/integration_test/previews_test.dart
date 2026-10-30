// SPDX-License-Identifier: GPL-3.0-or-later
//
// Previews on a real device: thumbnails, master previews, the viewer (including
// swiping across months), video and motion-photo playback, and a seek that reads
// only near its target.
//
// Runs against the debug build's fixture document tree (FixtureDocumentsProvider),
// so no folder picker is involved. The fixtures must belong to the app, so the app's
// own user unpacks them. Push them once:
//
//   COPYFILE_DISABLE=1 tar -C .cache/fixtures -cf /tmp/fixtures.tar generated public && adb push /tmp/fixtures.tar /data/local/tmp/
//
// Then, for each run, with the debug app installed (the tests expect a fresh app):
//
//   adb shell pm clear in.onpy.lightview
//   adb shell pm grant in.onpy.lightview android.permission.POST_NOTIFICATIONS   # else its prompt covers the app
//   adb shell "run-as in.onpy.lightview sh -c 'mkdir -p files/fixtures && tar -xf /data/local/tmp/fixtures.tar -C files/fixtures'"
//   cd app/android && ./gradlew app:connectedDebugAndroidTest -Ptarget=`pwd`/../integration_test/previews_test.dart \
//     -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
//
// Leaving the APKs installed keeps `pm clear` usable for the next run. Keep the
// tablet awake and unlocked with Light View in front: Android does not draw an app
// behind the lock screen, and the tests stall.
//
// The large-video seek test needs `tools/fixtures/build.sh --large`; it is skipped
// when that fixture is absent.

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:light_view/browse/folders_page.dart';
import 'package:light_view/browse/item_tile.dart';
import 'package:light_view/browse/timeline_page.dart';
import 'package:light_view/common/nav_pill.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/engine/status_stream.dart';
import 'package:light_view/main.dart';
import 'package:video_player/video_player.dart';

const _debug = MethodChannel('lightview/debug');
final _api = EngineHostApi();

/// The app's status stream, shared with the test so it can wait on engine state.
final _status = sharedStatus(status());
StatusMessage? _latest;

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  _status.listen((s) => _latest = s);

  testWidgets('embedded previews give thumbnails before any master is downloaded', (tester) async {
    // Paused first, so no master can download while the library is indexed.
    await _api.setDownloadsPaused(true);
    await _start(tester);
    expect(await _debug.invokeMethod<String>('addFixtureFolder'), anyOf('added', 'alreadyAdded'));
    await _until(tester, () => _folder()?.pendingMetadata == 0 && _folder()?.lastScan?.status == ScanState.complete);
    await _until(tester, () => _folder()?.pendingThumbnails == 0);

    await _openFolder(tester, 'generated/2025/trip');

    expect(_thumbnailOf(tester, 'PXL_20250714_130210123.jpg'), contains('-embedded-'));
    // HEIF thumbnail items are bare coded images; the device must decode them once wrapped.
    await tester.pageBack();
    await _openFolder(tester, 'public/heic');
    final heif = {
      for (final name in ['IMG_1034.heic', 'Issue 487.heic', 'cheers_1440x960.heic'])
        name: _tile(name).evaluate().isEmpty
            ? 'no tile'
            : (tester.widget<ItemTile>(_tile(name)).item!.thumbnailPath ?? 'none'),
    };
    expect(heif.values.where((path) => path.contains('-embedded-')).length, 3, reason: '$heif');
    expect(_latest!.keptMasterBytes, 0);
  });

  testWidgets('resumed previews download every master', (tester) async {
    await _start(tester);
    await _api.setMastersWhileChargingOnly(false);
    await _api.setDownloadsPaused(false);

    await _until(tester, () => _folder()?.pendingMasters == 0, timeout: const Duration(minutes: 5));

    expect(_latest!.keptMasterBytes, greaterThan(0));
    debugPrint(
      'masters: ${_latest!.keptMasterBytes ~/ 1024} KiB kept, '
      '${_latest!.downloadedTodayBytes ~/ 1024} KiB read today',
    );
  });

  testWidgets('the viewer opens a photo and its details', (tester) async {
    await _start(tester);
    await _openFolder(tester, 'generated/2025/trip');

    await _tapTile(tester, 'PXL_20250714_130210123.jpg');
    await _until(tester, () => find.byTooltip('Details').evaluate().isNotEmpty);
    await tester.tap(find.byTooltip('Details'));

    await _until(tester, () => find.textContaining('Pixel 9a').evaluate().isNotEmpty);
  });

  testWidgets('a motion photo plays its embedded clip', (tester) async {
    await _start(tester);
    await _openFolder(tester, 'generated/2025/trip');
    await _tapTile(tester, 'PXL_20250815_021500000.MP.jpg');
    await _until(tester, () => find.text('Play motion').evaluate().isNotEmpty);

    await tester.tap(find.text('Play motion'));
    await _until(tester, () => _playing() != null && _playing()!.value.isPlaying);

    // The clip closes itself when it ends, bringing the button back.
    await _until(tester, () => find.text('Play motion').evaluate().isNotEmpty, timeout: const Duration(seconds: 20));
  });

  testWidgets('a video plays', (tester) async {
    await _start(tester);
    await _openFolder(tester, 'generated/videos');
    await _tapTile(tester, 'faststart.mp4');
    await _until(tester, () => find.byTooltip('Play').evaluate().isNotEmpty);

    await tester.tap(find.byTooltip('Play'));

    await _until(tester, () => (_playing()?.value.position ?? Duration.zero) > const Duration(seconds: 1));
  });

  testWidgets('the viewer swipes from one month into the next', (tester) async {
    await _start(tester);
    final days = await _api.timelineDays(null);
    final all = await _api.timelineItems(days.last.epochDay, days.first.epochDay + 1, null);
    DateTime month(ItemMessage i) {
      final at = DateTime.fromMillisecondsSinceEpoch(i.localDateTimeMillis, isUtc: true);
      return DateTime.utc(at.year, at.month);
    }

    final first = all.takeWhile((i) => month(i) == month(all.first)).toList();
    expect(first.length, lessThan(all.length), reason: 'fixtures span several months');
    final next = all[first.length];
    // Earlier tests leave a folder open over the Library tab; the timeline stays built behind.
    await _home(tester);
    await tester.tap(find.descendant(of: find.byType(NavPill), matching: find.text('Photos')));
    // The newest item is the timeline's first tile, on screen without scrolling.
    final tile = find.descendant(
      of: find.byType(TimelinePage),
      matching: find.byWidgetPredicate((w) => w is ItemTile && w.item?.id == first.first.id),
    );
    await _until(tester, () => tile.evaluate().isNotEmpty);
    await tester.tap(tile);
    await _until(tester, () => find.widgetWithText(AppBar, first.first.name).evaluate().isNotEmpty);

    // Swipe through the rest of the newest month and one page further.
    for (final expected in [...first.skip(1), next]) {
      await tester.fling(find.byType(PageView), const Offset(-400, 0), 1000);
      await _until(tester, () => find.widgetWithText(AppBar, expected.name).evaluate().isNotEmpty);
      await tester.pump(const Duration(milliseconds: 600));
    }
    await tester.pageBack();
  });

  testWidgets('seeking a large video reads only near the target', (tester) async {
    await _start(tester);
    await _openFolder(tester, 'generated/videos');
    final large = _tile('large-1080p.mp4');
    if (large.evaluate().isEmpty) {
      markTestSkipped('large fixture not pushed (tools/fixtures/build.sh --large)');
      return;
    }
    final size = (await _api.itemDetails(tester.widget<ItemTile>(large).item!.id))!.sizeBytes;
    await _closeOpenOriginals(tester);
    final before = _latest!.downloadedTodayBytes;

    await _tapTile(tester, 'large-1080p.mp4');
    await _until(tester, () => find.byTooltip('Play').evaluate().isNotEmpty, timeout: const Duration(seconds: 30));
    await tester.tap(find.byTooltip('Play'));
    await _until(tester, () => _playing()!.value.isPlaying);
    final bar = tester.getRect(find.byType(VideoProgressIndicator));
    await tester.tapAt(Offset(bar.left + bar.width * 0.9, bar.center.dy));
    final target = _playing()!.value.duration * 0.85;
    await _until(tester, () => _playing()!.value.isPlaying && _playing()!.value.position > target);
    await tester.tap(find.byTooltip('Pause'));
    await tester.pageBack();
    await _closeOpenOriginals(tester);

    final read = _latest!.downloadedTodayBytes - before;
    debugPrint('seek: read ${read ~/ (1 << 20)} MiB of ${size ~/ (1 << 20)} MiB to play from the start and at 90%');
    // Reading everything up to the seek point would cost at least 90% of the file.
    expect(read, lessThan(size * 0.9));
  });
}

/// Starts the app as it runs on the phone, sharing its status stream with the test.
Future<void> _start(WidgetTester tester) async {
  await tester.pumpWidget(LightViewApp(api: _api, statusStream: _status));
  // The app lock shows the home page once it has the status, a frame or two later.
  await _until(tester, () => _latest != null && find.byType(HomePage, skipOffstage: false).evaluate().isNotEmpty);
}

FolderMessage? _folder() => _latest?.folders.firstOrNull;

String _describe() {
  final f = _folder();
  if (f == null) return 'no folder';
  return 'scan ${f.lastScan?.status} (${f.lastScan?.seen} seen), ${f.presentFiles} files, '
      '${f.pendingMetadata} awaiting metadata, ${f.pendingThumbnails} thumbnails and ${f.pendingMasters} masters pending, '
      'indexing ${_latest!.indexing}';
}

/// Pumps until [done] holds; fails after [timeout].
Future<void> _until(WidgetTester tester, bool Function() done, {Duration timeout = const Duration(seconds: 60)}) async {
  final end = DateTime.now().add(timeout);
  var pumps = 0;
  while (!done()) {
    if (DateTime.now().isAfter(end)) {
      final texts = find.byType(Text).hitTestable().evaluate().map((e) => (e.widget as Text).data).whereType<String>();
      fail('timed out after $timeout ($pumps frames); on screen: ${texts.join(' | ')}; last status: ${_describe()}');
    }
    await tester.pump(const Duration(milliseconds: 250));
    pumps++;
  }
}

/// Back to the home page's tabs, closing any pages opened over them.
Future<void> _home(WidgetTester tester) async {
  // A page pushed over the home page leaves it offstage, where finders do not look by default.
  Navigator.of(tester.element(find.byType(HomePage, skipOffstage: false))).popUntil((route) => route.isFirst);
  await tester.pump(const Duration(milliseconds: 600));
}

Future<void> _openFolder(WidgetTester tester, String path) async {
  // Taps are ignored while a page is still animating closed.
  await _until(tester, () => find.byType(FolderItemsPage).evaluate().isEmpty);
  // Folders live under the Library tab.
  if (find.byType(FoldersPage).evaluate().isEmpty) {
    await _home(tester);
    await tester.tap(find.descendant(of: find.byType(NavPill), matching: find.text('Library')));
    await _until(tester, () => find.text('Folders').evaluate().isNotEmpty);
    await tester.tap(find.text('Folders'));
  }
  final folders = find.descendant(of: find.byType(FoldersPage), matching: find.byType(Scrollable));
  await _until(
    tester,
    () => find.descendant(of: find.byType(FoldersPage), matching: find.byType(ListTile)).evaluate().isNotEmpty,
  );
  // The list builds only rows near the screen; scroll the folder into view first.
  await tester.scrollUntilVisible(find.text(path), 200, scrollable: folders.first);
  await tester.tap(find.text(path));
  // Wait for this folder's page; a page being popped can still be in the tree.
  await _until(
    tester,
    () =>
        find.widgetWithText(AppBar, path).evaluate().isNotEmpty &&
        _inFolder(find.byType(ItemTile)).evaluate().isNotEmpty &&
        find.byType(FolderItemsPage).evaluate().length == 1,
  );
  // Let the page finish sliding in: until then the page below is on screen too, Back button and all.
  await tester.pump(const Duration(milliseconds: 600));
}

/// Within the open folder's page; the timeline stays built offstage with tiles of its own.
Finder _inFolder(Finder finder) => find.descendant(of: find.byType(FolderItemsPage), matching: finder);

Finder _tile(String name) => _inFolder(find.byWidgetPredicate((w) => w is ItemTile && w.item?.name == name));

/// The tile's thumbnail file, once it has one.
String? _thumbnailOf(WidgetTester tester, String name) => tester.widget<ItemTile>(_tile(name)).item!.thumbnailPath;

Future<void> _tapTile(WidgetTester tester, String name) async {
  await tester.scrollUntilVisible(_tile(name), 300, scrollable: _inFolder(find.byType(Scrollable)).first);
  await tester.tap(_tile(name));
}

VideoPlayerController? _playing() {
  final players = find.byType(VideoPlayer).evaluate();
  return players.isEmpty ? null : (players.first.widget as VideoPlayer).controller;
}

/// The engine closes an original 15 s after its last reader, flushing its byte count.
Future<void> _closeOpenOriginals(WidgetTester tester) async {
  final end = DateTime.now().add(const Duration(seconds: 17));
  while (DateTime.now().isBefore(end)) {
    await tester.pump(const Duration(milliseconds: 500));
  }
}
