// SPDX-License-Identifier: GPL-3.0-or-later
//
// On a real device: the user's choices survive a rescan, a moved
// file, an app restart, a catalog rebuild, and export → reinstall → import. Restarts
// and reinstalls cross processes, so it runs as three test files with shell steps
// between them. With the fixtures pushed once (see ../previews_test.dart):
//
//   T=`pwd`/../integration_test/choices; G="./gradlew app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true"
//   fresh() { adb shell pm clear in.onpy.lightview && adb shell pm grant in.onpy.lightview android.permission.POST_NOTIFICATIONS && adb shell "run-as in.onpy.lightview sh -c 'mkdir -p files/fixtures && tar -xf /data/local/tmp/fixtures.tar -C files/fixtures'"; }
//   cd app/android && fresh && $G -Ptarget=$T/organize_test.dart
//   adb shell am force-stop in.onpy.lightview && adb shell "run-as in.onpy.lightview sh -c 'rm -f no_backup/catalog.db*'"
//   $G -Ptarget=$T/after_rebuild_test.dart
//   adb pull "$(adb shell ls -t /sdcard/Download/Light View/*.json | head -1 | tr -d '\r')" /tmp/choices.json
//   fresh && adb push /tmp/choices.json /data/local/tmp/ && adb shell "run-as in.onpy.lightview cp /data/local/tmp/choices.json files/"
//   $G -Ptarget=$T/after_reinstall_test.dart
//
// The second run starts on a deleted catalog, the third on a cleared app with only the
// export; both must find every choice again.

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/engine/status_stream.dart';
import 'package:light_view/main.dart';

const debug = MethodChannel('lightview/debug');
final api = EngineHostApi();
final statusStream = sharedStatus(status());
StatusMessage? latest;

/// The folder the choices are made in, and the items they are made on. The three
/// burst frames share size and time, so they also check that their choices stay apart.
const folder = 'generated/2025/trip';
const favorite = 'PXL_20250714_130210123.jpg';
const archived = 'burst_01.jpg';
const hidden = 'burst_02.jpg';
const inAlbum = 'burst_03.jpg';
const albumName = 'Trip';

void listenToStatus() => statusStream.listen((s) => latest = s);

Future<void> start(WidgetTester tester) async {
  await tester.pumpWidget(LightViewApp(api: api, statusStream: statusStream));
  // The app lock shows the home page once it has the status, a frame or two later.
  await until(tester, () => latest != null && find.byType(HomePage, skipOffstage: false).evaluate().isNotEmpty);
}

/// Pumps until [done] holds; fails after [timeout].
Future<void> until(WidgetTester tester, bool Function() done, {Duration timeout = const Duration(seconds: 90)}) async {
  final end = DateTime.now().add(timeout);
  while (!done()) {
    if (DateTime.now().isAfter(end)) {
      fail('timed out after $timeout; status: ${latest?.folders.firstOrNull?.lastScan?.status}');
    }
    await tester.pump(const Duration(milliseconds: 250));
  }
}

/// Adds the fixture folder and waits until every file has metadata, and so a fingerprint.
Future<void> indexFixtures(WidgetTester tester) async {
  await debug.invokeMethod<String>('addFixtureFolder');
  await indexed(tester);
}

/// Waits for a complete scan with no metadata pending, started after [since].
Future<void> indexed(WidgetTester tester, {int since = 0}) => until(tester, () {
  final f = latest?.folders.firstOrNull;
  final scan = f?.lastScan;
  return f != null &&
      scan != null &&
      scan.startedAtMillis > since &&
      scan.status == ScanState.complete &&
      f.pendingMetadata == 0 &&
      !latest!.indexing;
});

/// Indexes again and waits for that pass to finish.
Future<void> rescan(WidgetTester tester) async {
  final since = latest!.folders.first.lastScan!.startedAtMillis;
  await api.indexNow();
  await indexed(tester, since: since);
}

/// Checks every choice by file name: they must outlive whatever happened before.
Future<void> expectChoices() async {
  List<String> names(List<ItemMessage> items) => [for (final i in items) i.name];
  expect(names(await api.markedItems(MarkKind.favorite)), [favorite]);
  expect(names(await api.markedItems(MarkKind.archived)), [archived]);
  expect(names(await api.markedItems(MarkKind.hidden)), [hidden]);
  final albums = await api.albums();
  expect([for (final a in albums) a.name], [albumName]);
  expect(names(await api.albumItems(albums.single.id)).toSet(), {favorite, inAlbum});
  // Archived and hidden items are out of the timeline.
  final timeline = <String>[];
  for (final m in await api.timelineMonths(null)) {
    timeline.addAll(names(await api.timelineMonth(m.year, m.month, null)));
  }
  expect(timeline, containsAll([favorite, inAlbum]));
  expect(timeline, isNot(contains(archived)));
  expect(timeline, isNot(contains(hidden)));
}
