// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/backup_settings.dart';

/// Answers the credential prompt with [outcome] and records the calls that matter.
class _FakeApi extends EngineHostApi {
  _FakeApi(this.outcome);

  AuthOutcome outcome;
  final calls = <String>[];

  @override
  Future<AuthOutcome> authenticate(String title) async {
    calls.add('authenticate');
    return outcome;
  }

  @override
  Future<StorageMessage> storage() async => StorageMessage(
    previewBytes: 1000,
    thumbnailBytes: 0,
    detailBytes: 0,
    catalogBytes: 0,
    otherBytes: 0,
    originalCacheBytes: 0,
  );

  @override
  Future<BackupMessage> exportFullBackup(bool includePreviews) async {
    calls.add('export');
    return BackupMessage(outcome: ExportOutcome.saved, path: 'Downloads/Light View/b.zip', reason: null);
  }

  @override
  Future<BackupProgressMessage?> backupProgress() async => null;
}

void main() {
  testWidgets('a full backup is written only after the screen lock is given', (tester) async {
    final api = _FakeApi(AuthOutcome.failed);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(body: BackupSettings(api: api)),
      ),
    );

    await tester.tap(find.text('Export full backup'));
    await tester.pumpAndSettle();
    expect(api.calls, ['authenticate']);

    api.outcome = AuthOutcome.passed;
    await tester.tap(find.text('Export full backup'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Export'));
    await tester.pumpAndSettle();
    expect(api.calls, ['authenticate', 'authenticate', 'export']);
  });
}
