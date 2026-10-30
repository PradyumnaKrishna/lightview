// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/engine/status_stream.dart';

StatusMessage _status({required bool appLock}) => StatusMessage(
  folders: [],
  indexing: false,
  dailyBudgetBytes: 1,
  mobileData: MobileDataChoice.openedOnly,
  previewScope: PreviewScopeChoice.all,
  pausedUntilMillis: null,
  workInForeground: true,
  groupByDate: true,
  originalCacheBytes: 1000000000,
  downloadedTodayBytes: 0,
  mastersWhileChargingOnly: true,
  downloadsPaused: false,
  downloadingPreviews: false,
  keptMasterBytes: 0,
  appLock: appLock,
  choicesGeneration: 0,
  problemFiles: 0,
  unlistedFolders: 0,
  storagePaused: false,
);

void main() {
  // The engine sends a status only on changes; the app lock, built later, must not stay blank.
  test('a listener that arrives later gets the latest status at once', () async {
    final engine = StreamController<StatusMessage>();
    final shared = sharedStatus(engine.stream);
    shared.listen((_) {});
    engine.add(_status(appLock: true));
    await Future<void>.delayed(Duration.zero);

    final late = await shared.first.timeout(const Duration(seconds: 1));

    expect(late.appLock, isTrue);
  });
}
