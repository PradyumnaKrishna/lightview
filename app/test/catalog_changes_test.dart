// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/catalog_changes.dart';
import 'package:light_view/engine/engine_api.g.dart';

StatusMessage _status(int pendingMetadata) => StatusMessage(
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
      needsRepick: false,
    ),
  ],
  indexing: true,
  dailyBudgetBytes: 1,
  wifiOnly: true,
  downloadedTodayBytes: 0,
  mastersWhileChargingOnly: true,
  previewsPaused: false,
  downloadingPreviews: false,
  keptMasterBytes: 0,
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
}
