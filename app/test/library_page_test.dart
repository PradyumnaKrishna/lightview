// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/library_page.dart';
import 'package:light_view/lock/secure_screen.dart';

StatusMessage statusWith(ScanMessage scan) => StatusMessage(
  folders: [
    FolderMessage(
      id: 1,
      displayName: 'Photos',
      presentFiles: 120,
      missingFiles: 0,
      pendingMetadata: 0,
      unreadableFiles: 0,
      pendingThumbnails: 0,
      pendingMasters: 0,
      tilesWaitingForPreview: 0,
      needsRepick: false,
      lastScan: scan,
    ),
  ],
  indexing: false,
  nextDailyRunAtMillis: null,
  dailyBudgetBytes: 10000000000,
  mobileData: MobileDataChoice.openedOnly,
  previewScope: PreviewScopeChoice.all,
  pausedUntilMillis: null,
  workInForeground: true,
  originalCacheBytes: 1000000000,
  downloadedTodayBytes: 0,
  mastersWhileChargingOnly: true,
  downloadsPaused: false,
  downloadingPreviews: false,
  keptMasterBytes: 0,
  appLock: false,
  choicesGeneration: 0,
  problemFiles: 0,
);

ScanMessage scan(ScanState status, {String? error}) => ScanMessage(
  status: status,
  startedAtMillis: 1761300000000,
  finishedAtMillis: 1761300060000,
  seen: 120,
  added: 0,
  changed: 0,
  moved: 0,
  missing: 0,
  reappeared: 0,
  ignored: 0,
  error: error,
  waitingForSource: false,
);

/// Records pause changes; battery management allows background work.
class _PauseApi extends EngineHostApi {
  final pausedChanges = <bool>[];

  @override
  Future<void> setDownloadsPaused(bool paused) async => pausedChanges.add(paused);

  @override
  Future<ReliabilityMessage> reliability() async => ReliabilityMessage(checks: [], runs: []);
}

void main() {
  testWidgets('paused downloads can be resumed from the library', (tester) async {
    final api = _PauseApi();
    final paused = statusWith(scan(ScanState.complete))..downloadsPaused = true;
    await tester.pumpWidget(
      MaterialApp(
        home: LibraryPage(api: api, secureScreen: SecureScreen(api), statusStream: Stream.value(paused)),
      ),
    );
    await tester.pump();

    await tester.tap(find.text('Resume'));

    expect(api.pausedChanges, [false]);
  });

  testWidgets('a partial scan says nothing was marked missing', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: LibraryPage(
          api: EngineHostApi(),
          secureScreen: SecureScreen(EngineHostApi()),
          statusStream: Stream.value(statusWith(scan(ScanState.incomplete, error: 'Offline: 1 folder(s) unreadable'))),
        ),
      ),
    );
    await tester.pump();

    expect(find.textContaining('Nothing was marked missing'), findsOneWidget);
  });
}
