// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/backup.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/settings.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';

void main() {
  late FakeEngine engine;

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> open(WidgetTester tester, String title) async {
    final row = find.widgetWithText(ListTile, title);
    await tester.scrollUntilVisible(row, 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, row);
  }

  Future<void> openSettings(WidgetTester tester, List<String> pages, {SyncStatus sync = SyncStatus.off}) async {
    engine = FakeEngine(itemCount: 2000)..choiceSync = sync;
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    for (final page in pages) {
      await open(tester, page);
    }
  }

  const backupPages = ['Library', 'Backup'];
  const sameChoices = 'Same choices on all your devices';

  testWidgets('pausing holds background downloads until resumed', (tester) async {
    await openSettings(tester, ['Library']);
    await tap(tester, find.text('Pause'));
    await tap(tester, find.text('Until I resume'));
    expect(find.text('Paused until you resume'), findsOneWidget);

    await tap(tester, find.text('Resume'));
    expect(find.text('Pause'), findsOneWidget);
  });

  testWidgets('Share diagnostics shares the engine\'s diagnostics report', (tester) async {
    await openSettings(tester, ['Background']);
    await tester.scrollUntilVisible(find.text('Share diagnostics'), 200);
    await tap(tester, find.text('Share diagnostics'));
    expect(engine.sharedTexts, [await engine.diagnostics()]);
  });

  testWidgets('a custom daily limit may be part of a GB, but not 0', (tester) async {
    await openSettings(tester, ['Library']);
    await tap(tester, find.text('Daily download limit'));
    await tap(tester, find.text('Custom…'));
    await tester.enterText(find.byType(TextField), '0');
    await tester.pump();
    expect(tester.widget<FilledButton>(find.widgetWithText(FilledButton, 'Save')).onPressed, isNull);

    await tester.enterText(find.byType(TextField), '0.5');
    await tap(tester, find.text('Save'));
    expect((await engine.settings().first).dailyBudgetBytes, AppSettings.gb ~/ 2);
  });

  testWidgets('Free space runs what the engine recommends, unless the user unticks it', (tester) async {
    await openSettings(tester, ['Storage']);
    await tap(tester, find.text('Free space'));
    expect(find.text('Removed from Drive'), findsOneWidget);

    await tap(tester, find.text('Run'));
    expect(engine.repaired, {'gone'});
  });

  testWidgets('a backup that fails says why and saves nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..backupEnd = const BackupFailed(Cause.noSpace);
    await tap(tester, find.text('Back up now'));
    await tap(tester, find.text('Choices only'));
    expect(find.text('Backup failed'), findsOneWidget);

    await tap(tester, find.text('Close'));
    expect(find.text('To a file'), findsOneWidget, reason: 'back on the page, not popped past it');
  });

  testWidgets('the first encrypted backup keeps the new passphrase only once it is typed back', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Back up now'));
    await tap(tester, find.text('Choices only'));
    await tap(tester, find.text('I wrote it down'));
    await tester.enterText(find.byType(TextField), '12345');
    await tester.pump();
    expect(tester.widget<FilledButton>(find.widgetWithText(FilledButton, 'Done')).onPressed, isNull);

    await tester.enterText(find.byType(TextField), '123456789012345678901234567890');
    await tap(tester, find.text('Done'));
    expect(engine.keptPassphrase, isNotNull);
    expect(engine.encrypted, isTrue, reason: 'then on to the backup itself');
  });

  testWidgets('an unencrypted backup needs no passphrase', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Back up now'));
    await tap(tester, find.text('Encrypt with your passphrase'));
    await tap(tester, find.text('Choices only'));
    expect(engine.keptPassphrase, isNull);
    expect(engine.encrypted, isFalse);
  });

  testWidgets('a restore merges only once the user agrees, then says what it added', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Restore'));
    expect(find.text('Restore this backup?'), findsOneWidget);
    expect(engine.restored, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, find.widgetWithText(FilledButton, 'Restore'));
    expect(engine.restored, isTrue);
    expect(find.text('Restored'), findsOneWidget);
  });

  testWidgets('an unusable file says the engine\'s reason and changes nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine.restoreFile = const UnusableFile(reason: 'Made by a newer version of Light View; update the app first');
    await tap(tester, find.text('Restore'));
    expect(find.text('Made by a newer version of Light View; update the app first'), findsOneWidget);
    expect(engine.restored, isFalse);
  });

  testWidgets('a failed credential stops a restore before any file is read', (tester) async {
    await openSettings(tester, backupPages);
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.text('Restore'));
    expect(find.byType(AlertDialog), findsNothing);
  });

  testWidgets('the first switch-on with no passphrase makes and confirms a new one, then is on', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tap(tester, find.text('I wrote it down'));
    await tester.enterText(find.byType(TextField), '123456789012345678901234567890');
    await tap(tester, find.text('Done'));
    expect(engine.choiceSync.on, isTrue);
    expect(tester.widget<SwitchListTile>(find.byType(SwitchListTile)).value, isTrue);
  });

  testWidgets('joining asks for the library\'s passphrase, again after a wrong one', (tester) async {
    await openSettings(tester, backupPages);
    engine.libraryPassphrase = '111112222233333444445555566666';
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tester.enterText(find.byType(TextField), '999999999999999999999999999999');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isFalse);

    await tester.enterText(find.byType(TextField), '111112222233333444445555566666');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('turning sharing off asks first', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tap(tester, find.text(sameChoices));
    expect(engine.choiceSync.on, isTrue, reason: 'nothing changes before the user agrees');

    await tap(tester, find.text('Turn off'));
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('Show passphrase asks for the credential first', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '111112222233333444445555566666'
      ..auth = AuthOutcome.failed;
    await open(tester, 'Backup passphrase');
    await tap(tester, find.text('Show passphrase'));
    expect(find.text('11111 22222 33333 44444 55555 66666'), findsNothing);

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Show passphrase'));
    expect(find.text('11111 22222 33333 44444 55555 66666'), findsOneWidget);
  });

  testWidgets('Devices says to turn sharing on while this phone has no access', (tester) async {
    await openSettings(tester, ['Devices']);
    expect(find.text('Turn on Same choices on all your devices to see your devices here.'), findsOneWidget);
  });
}
