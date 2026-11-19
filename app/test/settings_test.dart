// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/backup.dart';
import 'package:light_view/domain/models/library_status.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/settings.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/settings/backup_page.dart';
import 'package:light_view/presentation/settings/backup_strings.dart';
import 'package:light_view/ui/components/state_view.dart';
import 'package:light_view/ui/format.dart';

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

  /// Answers the Includes dialog that turning on asks with: the default level.
  Future<void> keepAlsoBackUp(WidgetTester tester) => tap(
    tester,
    find.descendant(of: find.byType(AlertDialog), matching: find.byType(RadioListTile<BackupLevel>)).first,
  );
  const sameChoices = 'Back up to Drive';

  testWidgets('pausing holds background downloads until resumed', (tester) async {
    await openSettings(tester, ['Library']);
    await tap(tester, find.text('Pause'));
    await tap(tester, find.text('Until I resume'));
    expect((await engine.settings().first).pause, isA<PausedIndefinitely>());

    await tap(tester, find.text('Resume'));
    expect((await engine.settings().first).pause, isA<Running>());
  });

  testWidgets('Share diagnostics shares the engine\'s diagnostics report', (tester) async {
    await openSettings(tester, ['Background']);
    await tap(tester, find.byTooltip('Share diagnostics'));
    expect(engine.sharedTexts, [await engine.diagnostics()]);
  });

  testWidgets('the picked daily limit is kept', (tester) async {
    await openSettings(tester, ['Library']);
    await tap(tester, find.text('Daily data limit'));
    await tap(tester, find.text('Not set'));
    expect((await engine.settings().first).dailyLimit, DailyLimit.notSet);
  });

  testWidgets('Free space runs what the user ticks', (tester) async {
    await openSettings(tester, ['Storage']);
    await engine.updateSettings(const SetPreviewScope(PreviewScope.lastYear));
    await tap(tester, find.text('Free space'));
    await tap(tester, find.text('Previews outside your setting'));

    await tap(tester, find.text('Run'));
    expect(engine.repaired, {'extra'});
  });

  testWidgets('a backup that fails leaves the user on Backup', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..backupEnd = const BackupFailed(Cause.noSpace);
    await tap(tester, find.text('Save to a file…'));
    await tap(tester, find.text('Albums and favorites'));
    await tap(tester, find.text('Close'));
    expect(find.byType(BackupPage), findsOneWidget, reason: 'back on the page, not popped past it');
  });

  testWidgets('an encrypted backup asks for its passphrase, kept only on Got it', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Save to a file…'));
    await tap(tester, find.text('Albums and favorites'));
    await tap(tester, find.text('Cancel'));
    expect(engine.keptPassphrase, isNull);

    await tap(tester, find.text('Save to a file…'));
    await tap(tester, find.text('Albums and favorites'));
    await tap(tester, find.text('Got it'));
    expect(engine.keptPassphrase, isNotNull);
    expect(engine.encrypted, isTrue, reason: 'then on to the backup itself');
  });

  testWidgets('an unencrypted backup needs no passphrase', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Save to a file…'));
    await tap(tester, find.text('Encrypt with your recovery key'));
    await tap(tester, find.text('Albums and favorites'));
    expect(engine.keptPassphrase, isNull);
    expect(engine.encrypted, isFalse);
  });

  testWidgets('a restore merges only once the user agrees', (tester) async {
    await openSettings(tester, backupPages);
    await open(tester, 'Restore');
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Restore')));
    expect(engine.restored, isTrue);
  });

  testWidgets('a file refused on inspection is explained and changes nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine.restoreFile = const RefusedFile(BackupRefusal.madeByNewer);
    await open(tester, 'Restore');
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse);
  });

  testWidgets('a backup refused while restoring is explained and changes nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine.restoreRefusal = BackupRefusal.incomplete;
    await open(tester, 'Restore');
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Restore')));
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse);
  });

  testWidgets('a failed credential stops a restore before any file is read', (tester) async {
    await openSettings(tester, backupPages);
    engine.auth = AuthOutcome.failed;
    await open(tester, 'Restore');
    expect(find.byType(AlertDialog), findsNothing);
  });

  testWidgets('the first switch-on with no passphrase makes and shows a new one, then is on', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tap(tester, find.text('Got it'));
    expect(engine.choiceSync.on, isTrue);
  });

  // The phone keeps a key's text only within two minutes of an unlock; the turn-on
  // credential came before minutes on the key dialog.
  testWidgets('a recovery key kept long after the credential asks again, so this phone can show it', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.pump(const Duration(minutes: 3));
    await tap(tester, find.text('Got it'));

    expect(await engine.passphraseKnown(), isTrue);
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('data on Drive this app can\'t join leaves sync off and says why', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..driveDataRefusal = TurnOnRefusal.newerApp;
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);

    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('the level picked when turning sync on is the one kept', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tap(tester, find.widgetWithText(RadioListTile<BackupLevel>, BackupStrings.level(BackupLevel.details)));
    await tap(tester, find.text('Got it'));

    expect(engine.choiceSync.on, isTrue);
    expect((await engine.settings().first).syncBackup, BackupLevel.details);
  });

  testWidgets('joining asks for the library\'s passphrase, again after a wrong one', (tester) async {
    await openSettings(tester, backupPages);
    engine.libraryPassphrase = '111112222233333444445555566666';
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.enterText(find.byType(TextField), '999999999999999999999999999999');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isFalse);

    await tester.enterText(find.byType(TextField), '111112222233333444445555566666');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('joining accepts a recovery key typed in lower case with dashes', (tester) async {
    await openSettings(tester, backupPages);
    engine.libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.enterText(find.byType(TextField), 'k7m2-9qxa-h4tb-0wz1-r8cd-np3e');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('turning sync off asks first', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tap(tester, find.text(sameChoices));
    expect(engine.choiceSync.on, isTrue, reason: 'nothing changes before the user agrees');

    await tap(tester, find.text('Turn off'));
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('Show passphrase asks for the credential first', (tester) async {
    // Set before Backup opens, which reads whether one is kept.
    await openSettings(tester, ['Library']);
    engine
      ..keptPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E'
      ..auth = AuthOutcome.failed;
    await open(tester, 'Backup');
    await open(tester, 'Show recovery key');
    expect(find.text('K7M2 9QXA H4TB 0WZ1 R8CD NP3E'), findsNothing);

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Show recovery key'));
    expect(find.text('K7M2 9QXA H4TB 0WZ1 R8CD NP3E'), findsOneWidget);
  });

  testWidgets('tapping a shown passphrase copies it', (tester) async {
    // Set before Backup opens, which reads whether one is kept.
    await openSettings(tester, ['Library']);
    engine.keptPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    await open(tester, 'Backup');
    await open(tester, 'Show recovery key');
    await tap(tester, find.text('Tap to copy'));
    expect(engine.copied, 'K7M29QXAH4TB0WZ1R8CDNP3E');
  });

  testWidgets('deleting Light View\'s data in Drive asks first, turns sync off and shows it going on', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    // Rows below the screen aren't built until scrolled to.
    await tester.scrollUntilVisible(
      find.text('Delete Light View data in Drive'),
      300,
      scrollable: find.byType(Scrollable).last,
    );
    await tap(tester, find.text('Delete Light View data in Drive'));
    expect(engine.driveDataDeleted, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Delete')));
    expect(engine.driveDataDeleted, isTrue);
    expect(engine.choiceSync.on, isFalse);
    expect(find.text('Deleting Light View data in Drive'), findsOneWidget);

    await tester.pumpAndSettle(engine.deleteTakes);
    expect(find.text('Deleting Light View data in Drive'), findsNothing);
  });

  testWidgets('a deletion refused for an old device goes ahead once the user chooses to', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    engine.deleteRefusedBy = 'Galaxy Tab';
    await tester.scrollUntilVisible(
      find.text('Delete Light View data in Drive'),
      300,
      scrollable: find.byType(Scrollable).last,
    );
    await tap(tester, find.text('Delete Light View data in Drive'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Delete')));
    expect(engine.driveDataDeleted, isFalse, reason: 'refused until the user deletes anyway');

    await tap(tester, find.text('Delete anyway'));
    expect(engine.driveDataDeleted, isTrue);
    await tester.pumpAndSettle(engine.deleteTakes);
  });

  testWidgets('a deletion under way can be cancelled, and backup stays off', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tester.scrollUntilVisible(
      find.text('Delete Light View data in Drive'),
      300,
      scrollable: find.byType(Scrollable).last,
    );
    await tap(tester, find.text('Delete Light View data in Drive'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Delete')));

    await tap(tester, find.text('Cancel'));
    await tap(tester, find.text('Stop deleting'));

    expect(find.text('Deleting Light View data in Drive'), findsNothing);
    expect(engine.choiceSync.on, isFalse);
  });

  /// Scrolls to the end of the page, where Delete Light View data in Drive is when offered.
  Future<void> scrollToEnd(WidgetTester tester) async {
    await tester.drag(find.byType(Scrollable).last, const Offset(0, -3000));
    await tester.pumpAndSettle();
  }

  testWidgets('Delete Light View data in Drive hides only once Drive is known to hold none', (tester) async {
    await openSettings(tester, backupPages);
    await scrollToEnd(tester);
    expect(
      find.text('Delete Light View data in Drive'),
      findsOneWidget,
      reason: 'without access to Drive it can\'t be known',
    );

    engine.driveAccess = true;
    await tap(tester, find.byTooltip('Back'));
    await open(tester, 'Backup');
    await scrollToEnd(tester);
    expect(find.text('Delete Light View data in Drive'), findsNothing);
  });

  testWidgets('Space in Drive shows what Light View takes there, and its parts when tapped', (tester) async {
    await openSettings(tester, backupPages);
    final space = engine.driveSpaceGives;
    final row = find.widgetWithText(ListTile, 'Space in Drive');
    await tester.scrollUntilVisible(row, 300, scrollable: find.byType(Scrollable).last);
    expect(find.descendant(of: row, matching: find.textContaining(formatBytes(space.total))), findsOneWidget);

    await tap(tester, row);
    expect(
      find.descendant(of: find.byType(AlertDialog), matching: find.text(formatBytes(space.details))),
      findsOneWidget,
    );
  });

  testWidgets('Includes keeps the level picked in its dialog', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tap(tester, find.text('Includes'));
    await tap(tester, find.text('With photo details'));

    expect((await engine.settings().first).syncBackup, BackupLevel.details);
  });

  testWidgets('while a sync runs, Cancel stops it', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    engine.setStatus(const LibraryStatus(state: SyncState.upToDate, running: Stage.fetch));
    // Pumped, not settled: the running sync's bar has no end.
    await tester.pump();
    await tester.pump();
    await tester.tap(find.text('Cancel'));

    expect(engine.syncCancelled, isTrue);
  });

  testWidgets('Devices asks for the recovery key while sync is off here, and leads to Backup', (tester) async {
    await openSettings(tester, ['Devices']);
    expect(find.byType(StateView), findsOneWidget);
    await tap(tester, find.text('Open Backup'));
    expect(find.byType(BackupPage), findsOneWidget);
  });

  testWidgets('removing a device asks for the credential, then shows the new recovery key this phone keeps', (
    tester,
  ) async {
    await openSettings(tester, ['Devices'], sync: const SyncStatus(on: true));
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.text('Remove'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove')));
    expect(engine.removedDevices, isEmpty, reason: 'nothing changes without the credential');

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Remove'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove')));
    expect(find.text(BackupStrings.grouped(FakeEngine.removalPassphrase)), findsOneWidget);
    expect(await engine.passphraseKnown(), isTrue);
  });

  // Reverting can unhide items, which Hidden guards with the credential on every visit.
  testWidgets('reverting to a backup in Drive asks for the credential first', (tester) async {
    await openSettings(tester, [...backupPages, 'Backups in Drive'], sync: const SyncStatus(on: true));
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.text(formatWhen(FakeEngine.syncedAt)));
    await tap(tester, find.text('Revert'));
    expect(engine.revertedCopies, isEmpty);

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text(formatWhen(FakeEngine.syncedAt)));
    await tap(tester, find.text('Revert'));
    expect(engine.revertedCopies, isNotEmpty);
  });

  testWidgets('a restore that failed for good shows on Backups in Drive until cancelled', (tester) async {
    await openSettings(
      tester,
      [...backupPages, 'Backups in Drive'],
      sync: const SyncStatus(
        on: true,
        intents: [
          (
            id: 1,
            kind: SyncIntentKind.restore,
            target: 'copy/pixel/12',
            problem: SyncProblem.damaged,
            failed: true,
            left: null,
          ),
        ],
      ),
    );

    await tap(tester, find.text('Cancel'));

    expect(find.text('Cancel'), findsNothing);
  });

  testWidgets('a second notification tap to the same page opens it again', (tester) async {
    await openSettings(tester, []);
    engine.tapNotification(Destination.backup);
    await tester.pumpAndSettle();
    await tap(tester, find.byTooltip('Back'));
    expect(find.byType(BackupPage), findsNothing);

    engine.tapNotification(Destination.backup);
    await tester.pumpAndSettle();
    expect(find.byType(BackupPage), findsOneWidget);
  });
}
