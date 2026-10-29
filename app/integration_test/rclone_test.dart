// SPDX-License-Identifier: GPL-3.0-or-later
//
// The built-in rclone on a real device, with no RSAF: import the mock cloud's rclone
// config, add its crypt folder, index it, and open a photo and a video through it.
//
// Needs the mock cloud serving and forwarded to the device, and its config in the app:
//
//   tools/mockcloud/mockcloud.sh serve        # in another terminal
//   adb reverse tcp:8099 tcp:8099
//   adb shell pm clear in.onpy.lightview && adb shell pm grant in.onpy.lightview android.permission.POST_NOTIFICATIONS
//   adb push .cache/mockcloud/rsaf-device.conf /data/local/tmp/ && \
//     adb shell "run-as in.onpy.lightview cp /data/local/tmp/rsaf-device.conf files/rclone.conf"
//   cd app/android && ./gradlew app:connectedDebugAndroidTest -Ptarget=`pwd`/../integration_test/rclone_test.dart \
//     -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/engine/status_stream.dart';

const _debug = MethodChannel('lightview/debug');
final _api = EngineHostApi();
final _status = sharedStatus(status());
StatusMessage? _latest;

Future<void> _until(WidgetTester tester, bool Function() done, {Duration timeout = const Duration(minutes: 3)}) async {
  final end = DateTime.now().add(timeout);
  while (!done()) {
    if (DateTime.now().isAfter(end)) {
      fail(
        'timed out; last scan: ${_latest?.folders.firstOrNull?.lastScan?.status} ${_latest?.folders.firstOrNull?.lastScan?.error}',
      );
    }
    await tester.pump(const Duration(milliseconds: 250));
  }
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  _status.listen((s) => _latest = s);

  testWidgets('a crypt folder read through the built-in rclone indexes and opens', (tester) async {
    expect(await _debug.invokeMethod<String>('importRcloneConfig', {'path': 'rclone.conf'}), 'gcrypt');
    expect(await _api.addRcloneFolder('gcrypt', 'Photos'), AddFolderOutcome.added);

    await _until(tester, () {
      final f = _latest?.folders.firstOrNull;
      return f != null && f.lastScan?.status == ScanState.complete && f.pendingMetadata == 0 && f.presentFiles > 0;
    });

    final months = await _api.timelineMonths(null);
    final items = [for (final m in months) ...await _api.timelineMonth(m.year, m.month, null)];
    final photo = items.firstWhere((i) => i.name == 'PXL_20250714_130210123.jpg');
    final video = items.firstWhere((i) => i.name == 'faststart.mp4');
    expect((await _api.openItem(photo.id)).outcome, OpenOutcome.photo);
    expect((await _api.openItem(video.id)).outcome, OpenOutcome.video);
    debugPrint(
      'rclone: ${_latest!.folders.first.presentFiles} files, ${_latest!.downloadedTodayBytes ~/ 1024} KiB read',
    );
  });

  // Folder paths that do not exist are reported when added, not as an empty library.
  testWidgets('a folder that does not exist is refused', (tester) async {
    expect(await _api.addRcloneFolder('gcrypt', 'No such folder'), AddFolderOutcome.folderUnreadable);
  });
}
