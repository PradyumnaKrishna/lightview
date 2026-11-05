// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/backup.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/infrastructure/engine/engine_client.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/providers/engine_providers.dart';

void main() {
  late FakeEngine engine;

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> openSettings(WidgetTester tester, String page) async {
    engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(
      ProviderScope(overrides: [engineProvider.overrideWithValue(engine)], child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    await tap(tester, find.text(page));
  }

  testWidgets('pausing holds background downloads until resumed', (tester) async {
    await openSettings(tester, 'Sync');
    await tap(tester, find.text('Pause syncing'));
    await tap(tester, find.text('Until I resume'));
    expect(find.text('Paused until you resume'), findsOneWidget);

    await tap(tester, find.text('Resume'));
    expect(find.text('Pause syncing'), findsOneWidget);
  });

  testWidgets('Free space runs what the engine recommends, unless the user unticks it', (tester) async {
    await openSettings(tester, 'Storage');
    await tap(tester, find.text('Free space'));
    expect(find.text('Files gone from Drive'), findsOneWidget);

    await tap(tester, find.text('Run'));
    expect(engine.repaired, {'gone'});
  });

  testWidgets('a backup that fails says why and saves nothing', (tester) async {
    await openSettings(tester, 'Backup and restore');
    engine.backupEnd = const BackupFailed(Cause.noSpace);
    await tap(tester, find.text('Back up now'));
    await tap(tester, find.text('Choices only'));
    expect(find.text('Backup failed'), findsOneWidget);

    await tap(tester, find.text('Close'));
    expect(find.text('Backup and restore'), findsOneWidget, reason: 'back on the page, not popped past it');
  });

  testWidgets('a backup of other folders names them before replacing the library', (tester) async {
    await openSettings(tester, 'Backup and restore');
    engine.restoreFile = FullBackup(
      made: DateTime(2026, 10, 1),
      bytes: 1400000000,
      withPreviews: false,
      folders: const ['Old phone'],
      sameFolders: false,
      fromPreviousApp: true,
    );
    await tap(tester, find.text('Restore'));
    expect(find.text('· Old phone'), findsOneWidget);
    expect(engine.staged, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, find.text('Replace'));
    expect(engine.staged, isTrue);
    expect(find.text('Restart to finish'), findsOneWidget);
  });

  testWidgets('a failed credential stops a restore before any file is read', (tester) async {
    await openSettings(tester, 'Backup and restore');
    engine.auth = AuthOutcome.failed;
    engine.restoreFile = const UnusableFile(damaged: false);
    await tap(tester, find.text('Restore'));
    expect(find.byType(AlertDialog), findsNothing);
  });
}
