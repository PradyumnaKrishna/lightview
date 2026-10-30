// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/engine/status_stream.dart';
import 'package:light_view/lock/secure_screen.dart';
import 'package:light_view/main.dart';

/// Every call answers with nothing, so each tab builds its empty state.
class _EmptyApi extends EngineHostApi {
  @override
  Future<List<DayMessage>> timelineDays(int? folderId) async => [];

  @override
  Future<List<AlbumMessage>> albums() async => [];

  @override
  Future<List<String>> cameras() async => [];

  @override
  Future<void> requestVisible(List<String> ids) async {}

  @override
  Future<ReliabilityMessage> reliability() async => ReliabilityMessage(checks: [], runs: []);
}

StatusMessage get _withAFolder => StatusMessage(
  folders: [
    FolderMessage(
      id: 1,
      displayName: 'Photos',
      presentFiles: 1,
      missingFiles: 0,
      pendingMetadata: 0,
      unreadableFiles: 0,
      pendingThumbnails: 0,
      pendingMasters: 0,
      tilesWaitingForPreview: 0,
      needsRepick: false,
      heldMissing: 0,
    ),
  ],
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
  appLock: false,
  choicesGeneration: 0,
  problemFiles: 0,
  unlistedFolders: 0,
  storagePaused: false,
);

void main() {
  // The tabs stay built side by side; two floating buttons sharing the default hero
  // tag once broke every page opened from them.
  testWidgets('a page opens over the home tabs without a hero clash', (tester) async {
    final api = _EmptyApi();
    await tester.pumpWidget(
      MaterialApp(
        home: HomePage(
          api: api,
          statusStream: sharedStatus(Stream.value(_withAFolder)),
          secureScreen: SecureScreen(api),
        ),
      ),
    );
    await tester.pumpAndSettle();

    Navigator.of(tester.element(find.byType(HomePage)))
        .push(MaterialPageRoute<void>(builder: (_) => const Scaffold(body: Text('page'))));
    await tester.pumpAndSettle();

    expect(tester.takeException(), isNull);
    expect(find.text('page'), findsOneWidget);
  });
}
