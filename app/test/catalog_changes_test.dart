// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/catalog_changes.dart';
import 'package:light_view/engine/engine_api.g.dart';

StatusMessage _status(int pendingMetadata, {int choices = 0}) => StatusMessage(
  folders: [
    FolderMessage(
      id: 1,
      displayName: 'Photos',
      presentFiles: 100,
      missingFiles: 0,
      pendingMetadata: pendingMetadata,
      unreadableFiles: 0,
      pendingThumbnails: 0,
      pendingMasters: 0,
      tilesWaitingForPreview: 0,
      needsRepick: false,
      heldMissing: 0,
    ),
  ],
  indexing: true,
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
  appLock: false,
  choicesGeneration: choices,
  problemFiles: 0,
  unlistedFolders: 0,
  storagePaused: false,
);

void main() {
  // A long index pass changes status every few hundred milliseconds; pages must still
  // refresh during it, not only once it goes quiet.
  test('steady changes still reload within the quiet period', () async {
    final status = StreamController<StatusMessage>();
    var reloads = 0;
    final subscription = catalogChanges(
      status.stream,
      quietPeriod: const Duration(milliseconds: 100),
    ).listen((_) => reloads++);

    for (var i = 0; i < 20; i++) {
      status.add(_status(100 - i));
      await Future<void>.delayed(const Duration(milliseconds: 30));
    }

    expect(reloads, greaterThanOrEqualTo(2));
    await subscription.cancel();
  });

  // A heart tapped in the viewer must show on the grid behind it straight away.
  test("the user's own changes reload at once", () async {
    final status = StreamController<StatusMessage>();
    var reloads = 0;
    final subscription = catalogChanges(status.stream, quietPeriod: const Duration(hours: 1)).listen((_) => reloads++);

    status
      ..add(_status(0))
      ..add(_status(0, choices: 1));
    await Future<void>.delayed(Duration.zero);

    expect(reloads, 1);
    await subscription.cancel();
  });
}
